package dev.aicore.app.phone.browser

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/** Called only from the bundled manager's main frame on BrowserUserscripts.worker. */
internal class ExtensionManager(context: Context) {
    private val repository = ScriptRepository(context)
    private val prefs = repository.preferences
    private val local = context.getSharedPreferences("browser-userscripts", Context.MODE_PRIVATE)
    private val storage = context.getSharedPreferences("browser-userscript-data", Context.MODE_PRIVATE)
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
        // Read source files only when opening the editor. The WebView runtime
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
        return JSONObject().put("items", items).put("globalEnabled", prefs.getBoolean("autoRun", true))
            .put("repo", prefs.getString("repo", "")).put("dataRepo", prefs.getString("dataRepo", ""))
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
            return MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }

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
                require(!path.endsWith(".ts") && !path.endsWith(".mjs")) { "Pull TypeScript packages from Git." }
            }
            val entry = pkg.getString("entry")
            require(entry.endsWith(".js") && entry in paths) { "Choose a JavaScript entry file." }
            return parseScript(origin, name, pkg.toString()).put("enabled", previous?.getBoolean("enabled") ?: true)
        }
    }
}
