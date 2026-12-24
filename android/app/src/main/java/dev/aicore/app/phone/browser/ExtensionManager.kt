package dev.aicore.app.phone.browser

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/** Called only from the bundled manager's main frame on BrowserUserscripts.worker. */
internal class ExtensionManager(context: Context) {
    private val repository = ScriptRepository(context)
    private val prefs = repository.preferences
    private val local = context.getSharedPreferences("browser-userscripts", Context.MODE_PRIVATE)
    private val storage = context.getSharedPreferences("browser-userscript-data", Context.MODE_PRIVATE)
    private val sitePrefs = context.getSharedPreferences("browser-userscript-sites", Context.MODE_PRIVATE)
    private val catalog = AtomicFile(File(context.filesDir, "script-sync.json"))

    fun request(method: String, params: JSONObject): Any = when (method) {
        "list" -> list()
        "setAutoRun" -> {
            if (params.has("expected")) check(params.getBoolean("expected") == prefs.getBoolean("autoRun", true)) {
                "Auto-run changed. Refresh and try again."
            }
            check(prefs.edit().putBoolean("autoRun", params.getBoolean("enabled")).commit())
            JSONObject()
        }
        "setEnabled" -> {
            val id = params.getString("id")
            val script = current(params)
            val enabled = params.getBoolean("enabled")
            if (script.has("factory")) {
                check(prefs.edit().putBoolean(id, enabled).commit())
            } else {
                check(local.edit().putString(id, script.put("enabled", enabled).toString()).commit())
            }
            JSONObject()
        }
        "save" -> save(params)
        "delete" -> {
            val id = params.getString("id")
            current(params, localOnly = true)
            check(local.edit().remove(id).commit())
            check(storage.edit().remove(id).commit())
            check(sitePrefs.edit().remove(id).commit())
            JSONObject()
        }
        "storage" -> inspect(params)
        "sync" -> {
            val repo = params.getString("repo").trim()
            val data = if (params.isNull("dataRepo")) null else {
                require(params.opt("ack") == true) { "Confirm importing private data." }
                params.getString("dataRepo").trim().ifEmpty { repo }
            }
            val count = repository.sync(repo, data, params.optString("token", ""))
            JSONObject().put("count", count)
        }
        else -> error("Unsupported extension manager operation.")
    }

    private fun list(): JSONObject {
        val items = JSONArray()
        fun add(id: String, script: JSONObject, pkg: JSONObject, synced: Boolean) {
            val sites = JSONArray()
            val ids = script.optJSONObject("storageIds")
            val origins = script.optJSONArray("origins") ?: JSONArray().put(script.getString("origin"))
            repeat(origins.length()) { i ->
                val origin = origins.getString(i)
                sites.put(JSONObject().put("origin", origin).put("id", ids?.getString(origin) ?: id))
            }
            items.put(JSONObject().put("id", id).put("package", pkg).put("synced", synced)
                .put("sha256", revision(script)).put("storageSites", sites)
                .put("enabled", prefs.getBoolean(id, script.getBoolean("enabled"))))
        }
        forEachPackage(::add)
        return JSONObject().put("items", items).put("globalEnabled", prefs.getBoolean("autoRun", true))
            .put("repo", prefs.getString("repo", "")).put("dataRepo", prefs.getString("dataRepo", ""))
    }

    private fun forEachPackage(add: (String, JSONObject, JSONObject, Boolean) -> Unit) {
        // Read source files only for the editor and custom UI. The WebView runtime
        // retains the compiled factory and assets without a second copy of source.
        val synced = repository.entries()
        if (synced.isNotEmpty()) {
            val records = JSONObject(String(catalog.readFully(), Charsets.UTF_8)).getJSONArray("scripts")
            repeat(records.length()) { i ->
                val record = records.getJSONObject(i)
                val id = record.getString("id")
                val script = synced.getValue(id)
                val pkg = record.getJSONObject("package")
                val settings = script.getJSONObject("assets").optString("ui/settings.json", "{}")
                val files = pkg.getJSONArray("files")
                repeat(files.length()) { j ->
                    val file = files.getJSONObject(j)
                    if (file.getString("path") == "ui/settings.json") file.put("source", settings)
                }
                add(id, script, pkg, true)
            }
        }
        for ((id, raw) in local.all) {
            val script = JSONObject(raw as String)
            add(id, script, localPackage(script), false)
        }
    }

    fun overrides(id: String) = JSONObject(sitePrefs.getString(id, "{}")!!)

    fun siteRequest(method: String, params: JSONObject, origin: String, running: Set<String>): Any {
        require(ScriptRepository.matches("all-websites", origin)) { "Choose a website." }
        val items = JSONArray()
        val target = if (method == "siteList") null else params.getString("id")
        var selected: SiteScript? = null
        forEachPackage { id, script, pkg, _ ->
            if ((target == null || id == target) && SiteScript.matches(script, origin)) {
                val site = SiteScript(id, origin, script, pkg, overrides(id), prefs.getBoolean(id, script.getBoolean("enabled")))
                if (target == null) items.put(site.summary(id in running)) else selected = site
            }
        }
        if (target == null) return JSONObject().put("origin", origin).put("items", items)
            .put("globalEnabled", prefs.getBoolean("autoRun", true))
        return checkNotNull(selected) { "Script unavailable for this site." }.request(method, params) { changes ->
            check(sitePrefs.edit().putString(target, changes.toString()).commit()) { "Could not save site settings." }
        }
    }

    private fun current(params: JSONObject, localOnly: Boolean = false): JSONObject {
        val id = params.getString("id")
        val synced = repository.entries()[id]
        require(!localOnly || synced == null) { "Edit this synced package in its source repository." }
        val script = synced ?: local.getString(id, null)?.let { JSONObject(it) }
        check(script != null && revision(script) == params.getString("sha256")) {
            "This script changed. Refresh before editing."
        }
        return script
    }

    private fun save(params: JSONObject): JSONObject {
        val previous = if (params.isNull("id")) null else current(params, localOnly = true)
        val id = if (previous == null) UUID.randomUUID().toString() else params.getString("id")
        val pkg = params.getJSONObject("package")
        val script = localScript(pkg, previous)
        check(local.edit().putString(id, script.toString()).commit()) { "Could not save this script." }
        return JSONObject().put("id", id).put("sha256", revision(script))
    }

    private fun inspect(params: JSONObject): JSONObject {
        val id = params.getString("id")
        require(params.getString("op") in setOf("usage", "list", "get")) { "Storage inspection is read-only." }
        require(local.contains(id) || repository.entries().values.any { script ->
            val ids = script.getJSONObject("storageIds")
            ids.keys().asSequence().any { ids.getString(it) == id }
        }) { "Unknown storage owner." }
        val rows = JSONObject(storage.getString(id, "{}")!!)
        val result = ScriptRows(rows) { false }.request(params)
        if (params.optString("area") != "files" && result.optBoolean("found")) {
            val item = result.getJSONObject("item")
            item.put("value", JSONArray("[${item.getString("value")}]").get(0))
        }
        return result
    }

    companion object {
        internal fun revision(script: JSONObject): String {
            val source = if (script.has("factory")) script.toString() else script.getString("input")
            return digest(source)
        }

        internal fun digest(source: String): String =
            MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
                .joinToString("") { "%02x".format(it) }

        internal fun localPackage(script: JSONObject): JSONObject {
            val input = script.getString("input")
            val pkg = runCatching { JSONObject(input) }.getOrNull()?.takeIf { it.has("files") } ?: JSONObject()
                .put("files", JSONArray().put(JSONObject().put("path", "main.js").put("source", script.getString("source"))))
            val files = pkg.getJSONArray("files")
            if (!pkg.has("entry")) pkg.put("entry", (0 until files.length())
                .map { files.getJSONObject(it).getString("path") }.first { it.endsWith(".js") })
            if (!pkg.has("namespace")) pkg.put("namespace", "codex-local")
            return pkg.put("name", script.getString("name")).put("origin", script.getString("origin"))
                .put("world", "isolated").put("allFrames", false).put("runAt", script.getString("runAt"))
        }

        internal fun supportedLocalFile(path: String) =
            !path.endsWith(".ts") && (!path.endsWith(".mjs") ||
                path in setOf("ui/settings.mjs", "ui/popup.mjs", "ui/page.mjs"))

        internal fun localScript(pkg: JSONObject, previous: JSONObject?): JSONObject {
            val origin = pkg.getString("origin")
            val site = runCatching { URI(origin) }.getOrNull()
            require(site != null && site.scheme == "https" && site.host != null && site.port <= 65535 &&
                ScriptRepository.matches(origin, origin) && !pkg.has("origins") && !pkg.optBoolean("allFrames") &&
                pkg.optString("world") == "isolated") { "Choose one exact HTTPS origin and isolated execution." }
            require(previous == null || previous.getString("origin") == origin) {
                "Create a new script for another site to keep stored data separate."
            }
            val name = pkg.getString("name").trim()
            require(name.isNotEmpty() && pkg.getString("namespace").isNotBlank())
            val files = pkg.getJSONArray("files")
            val paths = mutableSetOf<String>()
            repeat(files.length()) { i ->
                val file = files.getJSONObject(i)
                val path = file.getString("path")
                require(path.split('/').none { it.isBlank() || it == "." || it == ".." } &&
                    paths.add(path) && file.get("source") is String) { "Invalid or duplicate script file." }
                require(supportedLocalFile(path)) { "Pull TypeScript packages from Git." }
            }
            val entry = pkg.getString("entry")
            require(entry.endsWith(".js") && entry in paths) { "Choose a JavaScript entry file." }
            return parseScript(origin, name, pkg.toString()).put("enabled", previous?.getBoolean("enabled") ?: true)
        }
    }
}

/** A wildcard determines eligibility only. Overrides and edit revisions belong to the exact origin. */
internal class SiteScript(
    private val id: String,
    private val origin: String,
    private val script: JSONObject,
    pkg: JSONObject,
    private val overrides: JSONObject,
    private val defaultEnabled: Boolean
) {
    private val files = pkg.getJSONArray("files").let { rows ->
        (0 until rows.length()).map { rows.getJSONObject(it) }.associate { it.getString("path") to it.getString("source") }
    }
    private val ui = JSONObject().put("popup", "ui/popup.html" in files)
        .put("page", "ui/page.html" in files).put("settings", SETTINGS in files)
    private val site = overrides.optJSONObject(origin) ?: JSONObject()
    private val defaults = script.getJSONObject("assets").optString(SETTINGS, files[SETTINGS] ?: "{}")
    // Packages with a sites map own the Global / This site choice themselves.
    // Other custom panels edit an exact-origin override.
    private val settings get() = site.optString("settings", overrides.optString("sharedSettings", defaults))
    private val packageRevision = ExtensionManager.digest(JSONArray().put(ExtensionManager.revision(script)).put(pkg).toString())
    private val sha get() = ExtensionManager.digest(JSONArray().put(id).put(origin).put(packageRevision).put(settings).toString())

    fun summary(running: Boolean) = JSONObject().put("id", id).put("name", script.getString("name"))
        .put("sha256", sha).put("ui", ui).put("enabled", site.optBoolean("enabled", defaultEnabled))
        .put("running", running).put("icon", icon()).put("files", JSONArray(files.keys.map { JSONObject().put("path", it) }))

    // Match managedUIIcon. A package may supply a small embedded PNG, never a remote URL.
    private fun icon(): String? {
        val value = files["ui/icon.txt"]?.trim() ?: return null
        if (value.length > 32768 || !value.startsWith("data:image/png;base64,iVBORw0KGgo")) return null
        val bytes = runCatching { Base64.getDecoder().decode(value.substringAfter(',')) }.getOrNull() ?: return null
        if (bytes.size < 45) return null
        val header = ByteBuffer.wrap(bytes)
        return value.takeIf {
            header.getInt(8) == 13 && header.getInt(12) == 0x49484452 &&
                header.getInt(16) in 1..256 && header.getInt(20) in 1..256
        }
    }

    fun request(method: String, params: JSONObject, persist: (JSONObject) -> Unit): JSONObject {
        if (method == "siteUI" && params.optString("op") == "read") {
            require(params.isNull("site") || params.getString("site") == origin) { "The current site changed." }
            return JSONObject().put("value", read(params.optString("surface", "popup")))
        }
        check(params.getString("sha256") == sha) { "Script or settings changed. Refresh before editing." }
        when (method) {
            "siteEnable" -> {
                val enabled = params.get("enabled")
                require(enabled is Boolean)
                if (enabled == defaultEnabled) site.remove("enabled") else site.put("enabled", enabled)
                save(persist)
            }
            "siteReload" -> Unit
            "siteUI" -> {
                require(params.getJSONObject("binding").getString("origin") == origin) { "The current site changed." }
                require(ui.getBoolean("popup") || ui.getBoolean("page")) { "No custom settings UI." }
                when (params.getString("op")) {
                    "message", "reload" -> Unit
                    "save" -> {
                        require(ui.getBoolean("settings")) { "Settings are read-only." }
                        val source = params.getJSONObject("settings").toString(2) + "\n"
                        checkSize(source)
                        val changed = source != settings
                        if (changed) {
                            if (params.getJSONObject("settings").optJSONObject("sites") != null ||
                                overrides.has("sharedSettings")) {
                                site.remove("settings")
                                overrides.put("sharedSettings", source)
                            } else if (source == defaults) site.remove("settings") else site.put("settings", source)
                            save(persist)
                        }
                        return JSONObject().put("value", JSONObject().put("sha256", sha).put("changed", changed)
                            .put("applied", false).put("reloadRequired", changed))
                    }
                    else -> error("Unsupported custom UI operation.")
                }
            }
            else -> error("Unsupported site operation.")
        }
        return JSONObject()
    }

    private fun save(persist: (JSONObject) -> Unit) {
        if (site.length() == 0) overrides.remove(origin) else overrides.put(origin, site)
        persist(overrides)
    }

    private fun read(surface: String): JSONObject {
        require(surface == "popup" || surface == "page")
        val view = when {
            ui.getBoolean(surface) -> surface
            ui.getBoolean("page") -> "page"
            ui.getBoolean("popup") -> "popup"
            else -> error("No custom settings UI.")
        }
        val layout = JSONObject(files["ui/layout.json"] ?: "{}").optJSONObject(surface) ?: JSONObject()
        checkSize(settings)
        return JSONObject().put("id", id).put("name", script.getString("name")).put("sha256", sha)
            .put("site", origin).put("binding", JSONObject().put("origin", origin)).put("ui", ui).put("layout", layout)
            .put("html", files.getValue("ui/$view.html"))
            .put("css", files["ui/style.css"].orEmpty() + "\n" + files["ui/$view.css"].orEmpty())
            .put("js", files["ui/settings.mjs"].orEmpty() + "\n" + files["ui/$view.mjs"].orEmpty())
            .put("settings", JSONObject(settings))
    }

    companion object {
        private const val SETTINGS = "ui/settings.json"

        private fun checkSize(source: String) {
            require(source.toByteArray().size <= 131072) { "Settings exceed 128 KiB." }
        }

        fun matches(script: JSONObject, origin: String): Boolean {
            val scopes = script.optJSONArray("origins") ?: JSONArray().put(script.getString("origin"))
            return (0 until scopes.length()).any { ScriptRepository.matches(scopes.getString(it), origin) }
        }
    }
}
