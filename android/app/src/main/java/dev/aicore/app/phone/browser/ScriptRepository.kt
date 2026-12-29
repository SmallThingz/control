package dev.aicore.app.phone.browser

import android.content.Context
import android.util.AtomicFile
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Base64

/** A synced package stays separate from local scripts and per-device overrides. */
internal class ScriptRepository(private val context: Context) {
    private val file = AtomicFile(File(context.filesDir, "script-sync.json"))
    val preferences = context.getSharedPreferences("script-repository", Context.MODE_PRIVATE)
    private val storage = context.getSharedPreferences("browser-userscript-data", Context.MODE_PRIVATE)

    private val centeral = CenteralScriptSyncStore(context)
    private data class SourceStamp(val path: String, val inode: Long, val size: Long, val modified: Long)
    private fun selectedSource(): Pair<AtomicFile, Boolean> =
        if (centeral.selected && centeral.file.baseFile.exists()) centeral.file to true else file to false

    private fun readCatalog(source: AtomicFile, central: Boolean): JSONObject {
        val raw = JSONObject(String(source.readFully(), Charsets.UTF_8))
        return if (central) raw.getJSONObject("catalog") else raw
    }

    fun entries(): Map<String, JSONObject> = synchronized(lock) {
        val (source, central) = selectedSource()
        val stat = try { android.system.Os.stat(source.baseFile.absolutePath) } catch (_: android.system.ErrnoException) {
            return emptyMap()
        }
        val stamp = SourceStamp(source.baseFile.absolutePath, stat.st_ino, stat.st_size, stat.st_mtime)
        if (cache?.first != stamp) {
            val raw=JSONObject(String(source.readFully(),Charsets.UTF_8))
            val catalog=if (central) raw.getJSONObject("catalog") else raw
            val decoded=decode(catalog)
            if (central) {
                val refs=raw.getJSONObject("refs")
                val resolved=catalog.optJSONObject("data")?.optJSONObject("centeralResolvedSettings")
                for ((id,script) in decoded) {
                    val digest=refs.optJSONObject("script/$id/package")?.getString("sha256")
                    script.put("centeralDefinitionDigest", digest ?: "")
                    resolved?.optJSONObject(id)?.let { script.put("centeralResolvedSettings",it) }
                }
            }
            cache=stamp to decoded
        }
        cache!!.second
    }

    /** Source packages for the bundled editor must come from the same
     * selected catalog as the current runtime, never the stale GitHub file. */
    fun selectedCatalog(): JSONObject? = synchronized(lock) {
        val (source, central) = selectedSource()
        if (source.baseFile.exists()) readCatalog(source, central) else null
    }

    /** Migration-only local fallback. These old settings never enter a new
     * writer projection; only explicitly edited portable keys are published. */
    fun legacyLocalSettings(): JSONObject? = synchronized(lock) {
        if(!file.baseFile.exists()) null else readCatalog(file,false).optJSONObject("data")?.optJSONObject("settings")
    }

    fun isCurrent(id: String, script: JSONObject): Boolean = runCatching {
        entries()[id] === script
    }.getOrDefault(false)

    fun sync(repo: String, dataRepo: String?, token: String): Int =
        checkNotNull(importRemote(repo, dataRepo, token, false))

    fun refresh(repo: String, dataRepo: String?, token: String): Boolean =
        importRemote(repo, dataRepo, token, true) != null

    private fun importRemote(repo: String, dataRepo: String?, token: String, background: Boolean): Int? {
        centeral.prepareMigration(ScriptAutoSync(context).active)
        check(!centeral.selected) { "Centeral is selected. Legacy repository sync is paused." }
        val source = ScriptRemote.parse(repo)
        val destination = dataRepo?.let { ScriptRemote.parse(it) }
        val (catalog, data) = source.pull(destination, token)
        val sameProfile = preferences.getString("repo", null) == repo &&
            preferences.getString("lastDataRepo", null) == dataRepo
        val incremental = background && sameProfile && file.baseFile.exists()
        val previous = synchronized(lock) {
            val previousRepo = preferences.getString("repo", null)
            if (data == null && file.baseFile.exists() && previousRepo != null &&
                runCatching { ScriptRemote.parse(previousRepo) == source }.getOrDefault(false)) {
                JSONObject(String(file.readFully(), Charsets.UTF_8)).optJSONObject("data")?.optJSONObject("settings")
            } else null
        }
        mergeSettings(catalog, data, previous)
        val catalogHash = fingerprint(catalog)
        val dataHash = data?.getJSONObject("storage")?.let { fingerprint(it) }
        // Local storage may have changed since the last pull. Never replay unchanged remote data.
        val importData = data != null && (!incremental || preferences.getString("dataHash", null) != dataHash)
        if (incremental && !importData && preferences.getString("catalogHash", null) == catalogHash) return null
        val scripts = decode(catalog)
        val owners = scripts.values.flatMap { script ->
            val ids = script.getJSONObject("storageIds")
            ids.keys().asSequence().map { ids.getString(it) }.toList()
        }.toSet()
        val updates = mutableMapOf<String, JSONObject>()
        val rows = if (importData) checkNotNull(data).getJSONObject("storage").getJSONArray("entries") else JSONArray()
        repeat(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val id = row.getString("id")
            require(row.getString("kind") == "userscript" && id in owners)
            val entries = updates.getOrPut(id) { JSONObject(storage.getString(id,"{}")!!) }
            val value = when {
                row.getString("area") != "files" -> JSONArray().put(row.get("value")).toString().drop(1).dropLast(1)
                row.getString("encoding") == "utf8" -> String(Base64.getDecoder().decode(row.getString("value")), Charsets.UTF_8)
                else -> row.getString("value")
            }
            ScriptRows(entries) { true }.request(row.put("op","put").put("value",value))
        }
        synchronized(lock) {
            val stream = file.startWrite()
            try {
                stream.write(catalog.toString().toByteArray())
                file.finishWrite(stream)
            } catch (failure: Throwable) {
                file.failWrite(stream)
                throw failure
            }
            cache = null
            if (updates.isNotEmpty()) check(storage.edit().apply {
                updates.forEach { (id, rows) -> putString(id, rows.toString()) }
            }.commit())
            if (!sameProfile && !background) {
                val auto = ScriptAutoSync(context)
                if (auto.active) auto.disable()
            }
            preferences.edit().putString("repo",repo)
                .putString("lastDataRepo", dataRepo)
                .putString("catalogHash", catalogHash)
                .putString("dataHash", dataHash)
                .apply { if (dataRepo != null) putString("dataRepo", dataRepo) }
                .apply()
        }
        return scripts.size
    }

    companion object {
        private fun fingerprint(value: JSONObject): String = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(value.toString().toByteArray()))

        private val lock = Any()
        private var cache: Pair<SourceStamp, Map<String, JSONObject>>? = null

        fun mergeSettings(catalog: JSONObject, data: JSONObject?, previous: JSONObject?) {
            // A scripts-only pull must neither trust embedded data nor erase imported preferences.
            catalog.remove("data")
            if (data != null) require(data.getInt("version") == 1)
            val settings = data?.getJSONObject("settings") ?: previous ?: return
            val kept = JSONObject()
            val rows = catalog.getJSONArray("scripts")
            repeat(rows.length()) { index ->
                val id = rows.getJSONObject(index).getString("id")
                if (settings.has(id)) kept.put(id, settings.getString(id))
            }
            catalog.put("data", JSONObject().put("settings", kept))
        }

        // Match JSON.stringify([origin, namespace, name]) in userscriptSiteID.
        internal fun siteId(origin: String, namespace: String, name: String): String {
            val key = listOf(origin, namespace, name).joinToString(",", "[", "]") { field ->
                require(field.isNotBlank() && field.none { it < ' ' || it == '\u007f' })
                "\"" + field.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            return "codex-" + digest.take(20).joinToString("") { "%02x".format(it) }
        }

        // Mirrors webViewSiteMatches in the isolated WebView runtime.
        fun matches(site: String, origin: String): Boolean {
            val actual = runCatching { URI(origin) }.getOrNull() ?: return false
            val host = actual.host ?: return false
            if (actual.scheme !in setOf("http", "https") || actual.userInfo != null ||
                !actual.path.isNullOrEmpty() || actual.query != null || actual.fragment != null) return false
            if (site == "all-websites" || site == origin) return true
            if ('*' !in site || actual.port != -1 || !site.startsWith("${actual.scheme}://")) return false
            val pattern = site.substringAfter("://")
            val leading = pattern.startsWith('*')
            val trailing = pattern.endsWith('*')
            val boundary = leading && pattern.startsWith("*.")
            val body = pattern.removePrefix("*").removeSuffix("*").removePrefix(".")
            if (trailing && body.endsWith('.') && host.endsWith('.')) return false
            return when {
                boundary && trailing -> host.startsWith(body) || host.contains(".$body")
                boundary -> host == body || host.endsWith(".$body")
                leading && trailing -> host.contains(body)
                leading -> host.endsWith(body)
                else -> trailing && host.startsWith(body)
            }
        }

        fun decode(catalog: JSONObject): Map<String, JSONObject> {
            require(catalog.getInt("version") == 1)
            val settings = catalog.optJSONObject("data")?.getJSONObject("settings")
            val rows = catalog.getJSONArray("scripts")
            val result = linkedMapOf<String, JSONObject>()
            val owners = mutableSetOf<String>()
            repeat(rows.length()) { i ->
                val record = rows.getJSONObject(i)
                val pkg = record.getJSONObject("package")
                val id = record.getString("id")
                val origin = pkg.getString("origin")
                val name = pkg.getString("name")
                val namespace = pkg.getString("namespace")
                val sites = pkg.optJSONArray("origins") ?: JSONArray().put(origin)
                require(sites.getString(0) == origin)
                val storageIds = JSONObject()
                repeat(sites.length()) { n ->
                    val site = sites.getString(n)
                    require(site == "all-websites" && sites.length() == 1 ||
                        if ('*' in site) site.matches(Regex("""https?://(?:\*\.?)?[a-z0-9-]+(?:\.[a-z0-9-]+)*(?:\.?\*)?"""))
                        else matches(site, site) && URI(site).port <= 65535)
                    val owner = siteId(site, namespace, name)
                    require(owners.add(owner))
                    storageIds.put(site, owner)
                }
                require(id == storageIds.getString(origin))
                require(pkg.getString("runAt") in setOf("document_start", "document_end", "document_idle"))
                val assets = JSONObject(record.getJSONObject("assets").toString())
                if (settings?.has(id) == true) assets.put("ui/settings.json",settings.getString(id))
                result[id] = JSONObject().put("name",name).put("origin",origin).put("storageIds",storageIds)
                    .put("origins",sites).put("allFrames",pkg.getBoolean("allFrames"))
                    .put("runAt",pkg.getString("runAt")).put("assets",assets)
                    .put("enabled",catalog.getBoolean("autoRun") && record.getBoolean("enabled"))
                    .put("factory",record.getString("factory"))
            }
            return result
        }
    }
}

/** Resolve one immutable revision per repository. No credentials in URLs, preferences or errors. */
@ConsistentCopyVisibility
internal data class ScriptRemote private constructor(private val host: String, private val project: String) {
    private val base = when (host) {
        "github.com" -> "https://api.github.com/repos/$project"
        "gitlab.com" -> "https://gitlab.com/api/v4/projects/${project.replace("/", "%2F")}/repository"
        else -> "https://codeberg.org/api/v1/repos/$project"
    }

    fun pull(data: ScriptRemote?, token: String,
        open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }): Pair<JSONObject, JSONObject?> {
        require(token.all { it in '!'..'~' }) { "Invalid access token." }
        require(token.isEmpty() || data == null || host == data.host) {
            "Use the same Git host for both repositories when supplying a token."
        }
        fun ScriptRemote.read(path: String, raw: Boolean): String {
            val conn = open(URL(base + path))
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                if (raw && host == "github.com") conn.setRequestProperty("Accept", "application/vnd.github.raw+json")
                if (token.isNotEmpty()) when (host) {
                    "gitlab.com" -> conn.setRequestProperty("PRIVATE-TOKEN", token)
                    "codeberg.org" -> conn.setRequestProperty("Authorization", "token $token")
                    else -> conn.setRequestProperty("Authorization", "Bearer $token")
                }
                val status = conn.responseCode
                check(status == 200) { "$host returned $status. Check the repository and read access." }
                val limit = if (raw) 24 * 1024 * 1024 else 1024 * 1024
                val bytes = java.io.ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(bytes.size() + n <= limit) { "Repository response is too large." }
                        bytes.write(buffer, 0, n)
                    }
                }
                return bytes.toString("UTF-8")
            } finally { conn.disconnect() }
        }
        fun ScriptRemote.head(): String {
            val query = if (host == "codeberg.org") "limit=1&stat=false&verification=false&files=false" else "per_page=1"
            val response = read("/commits?$query", raw = false)
            val key = if (host == "gitlab.com") "id" else "sha"
            val id = runCatching { JSONArray(response).getJSONObject(0).getString(key) }.getOrNull()
            return requireNotNull(id?.takeIf { revision.matches(it) }) { "Cannot resolve the default branch on $host." }
        }
        fun ScriptRemote.file(name: String, commit: String): JSONObject {
            val route = when (host) {
                "github.com" -> "/contents/$name"
                "gitlab.com" -> "/files/$name/raw"
                else -> "/raw/$name"
            }
            val text = read("$route?ref=$commit", raw = true)
            return runCatching { JSONObject(text) }.getOrElse { error("Invalid $name on $host.") }
        }
        val commit = head()
        val scripts = file("userscripts.json", commit)
        val settings = data?.file("data.json", if (data == this) commit else data.head())
        return scripts to settings
    }

    companion object {
        private val remote = Regex("""https://(github\.com|gitlab\.com|codeberg\.org)(?::443)?/([a-z0-9_.-]+(?:/[a-z0-9_.-]+)+)/?""",
            RegexOption.IGNORE_CASE)
        private val revision = Regex("[a-fA-F0-9]{40}(?:[a-fA-F0-9]{24})?")

        fun parse(value: String): ScriptRemote {
            val address = if ("://" in value) value else "https://github.com/$value"
            val match = requireNotNull(remote.matchEntire(address)) {
                "Use an HTTPS repository URL on GitHub, GitLab or Codeberg."
            }
            val host = match.groupValues[1].lowercase()
            val project = match.groupValues[2].removeSuffix(".git")
            val parts = project.split('/')
            require(parts.none { it.isEmpty() || it == "." || it == ".." } &&
                (host == "gitlab.com" || parts.size == 2)) { "Invalid repository path." }
            return ScriptRemote(host, if (host == "github.com") project.lowercase() else project)
        }
    }
}

/** Run on BrowserUserscripts' serial worker. Only an explicit configure creates the profile. */
internal class ScriptAutoSync(private val context: Context) {
    private val profile = AtomicFile(File(context.noBackupFilesDir, "userscript-pull"))
    val active: Boolean get() = profile.baseFile.exists()

    fun configure(repo: String, dataRepo: String?, token: String): Int {
        val name = repo.trim()
        val data = dataRepo?.trim()?.ifEmpty { name }
        val credentials = JSONObject().put("repo", name).put("dataRepo", data).put("token", token)
        val count = ScriptRepository(context).sync(name, data, token)
        val bytes = seal(credentials, key(create = true))
        val stream = profile.startWrite()
        try {
            stream.write(bytes)
            profile.finishWrite(stream)
        } catch (failure: Throwable) {
            profile.failWrite(stream)
            throw failure
        }
        return count
    }

    fun disable() {
        profile.delete()
        keyStore().deleteEntry(ALIAS)
        check(!active) { "Could not remove automatic sync profile." }
    }

    fun refresh(): Boolean {
        val centeral=CenteralScriptSyncStore(context)
        centeral.prepareMigration(active)
        if (!active || centeral.selected) return false
        val now = System.currentTimeMillis()
        if (!due(profile.baseFile.lastModified(), now)) return false
        // Throttle failed network attempts as well as successful ones across app launches.
        profile.baseFile.setLastModified(now)
        val settings = open(profile.readFully(), key(create = false))
        return ScriptRepository(context).refresh(settings.getString("repo"),
            if (settings.isNull("dataRepo")) null else settings.getString("dataRepo"),
            settings.getString("token"))
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(create: Boolean): SecretKey {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create) { "Automatic sync key unavailable. Reconfigure sync." }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "control.userscripts.pull.v1"
        private const val TRANSFORM = "AES/GCM/NoPadding"

        fun due(last: Long, now: Long) = now < last || now - last >= 15 * 60_000L

        fun seal(settings: JSONObject, key: SecretKey): ByteArray {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            check(cipher.iv.size == 12)
            return cipher.iv + cipher.doFinal(settings.toString().toByteArray())
        }

        fun open(bytes: ByteArray, key: SecretKey): JSONObject {
            require(bytes.size >= 28) { "Invalid automatic sync profile." }
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            return JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        }
    }
}
