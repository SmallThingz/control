package dev.aicore.app.phone.browser

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Base64

/** A synced package stays separate from local scripts and per-device overrides. */
internal class ScriptRepository(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "script-sync.json"))
    val preferences = context.getSharedPreferences("script-repository", Context.MODE_PRIVATE)
    private val storage = context.getSharedPreferences("browser-userscript-data", Context.MODE_PRIVATE)

    fun entries(): Map<String, JSONObject> = synchronized(lock) {
        if (!file.baseFile.exists()) return emptyMap()
        val stamp = file.baseFile.lastModified()
        if (cache?.first != stamp) cache = stamp to decode(JSONObject(String(file.readFully(), Charsets.UTF_8)))
        cache!!.second
    }

    fun isCurrent(id: String, script: JSONObject): Boolean = runCatching {
        entries()[id] === script
    }.getOrDefault(false)

    fun sync(repo: String, dataRepo: String?, token: String): Int {
        fun download(name: String, path: String): JSONObject {
            require(name.matches(Regex("[-a-zA-Z0-9]+/[a-zA-Z0-9_.-]+")) && name.substringAfter('/') !in setOf(".", ".."))
            val conn = URL("https://api.github.com/repos/$name/contents/$path").openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("Accept", "application/vnd.github.raw+json")
                if (token.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $token")
                check(conn.responseCode == 200) { "GitHub returned ${conn.responseCode} for $path" }
                val stream = java.io.ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        require(stream.size() + n <= 24 * 1024 * 1024)
                        stream.write(buffer, 0, n)
                    }
                }
                return JSONObject(stream.toString("UTF-8"))
            } finally { conn.disconnect() }
        }
        val catalog = download(repo, "userscripts.json")
        val data = dataRepo?.let { download(it, "data.json") }
        val previous = synchronized(lock) {
            if (data == null && preferences.getString("repo", repo) == repo && file.baseFile.exists()) {
                JSONObject(String(file.readFully(), Charsets.UTF_8)).optJSONObject("data")?.optJSONObject("settings")
            } else null
        }
        mergeSettings(catalog, data, previous)
        val scripts = decode(catalog)
        val owners = scripts.values.flatMap { script ->
            val ids = script.getJSONObject("storageIds")
            ids.keys().asSequence().map { ids.getString(it) }.toList()
        }.toSet()
        val updates = mutableMapOf<String, JSONObject>()
        val rows = data?.getJSONObject("storage")?.getJSONArray("entries") ?: JSONArray()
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
            preferences.edit().putString("repo",repo).apply {
                if (dataRepo != null) putString("dataRepo", dataRepo)
            }.apply()
        }
        return scripts.size
    }

    companion object {
        private val lock = Any()
        private var cache: Pair<Long, Map<String, JSONObject>>? = null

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
        private fun siteId(origin: String, namespace: String, name: String): String {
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
