package app.smallthingz.injector

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONObject

/** Durable results, including negative/incomplete scans, tied to this exact APK revision. */
internal class ApplicationInventoryCache(private val file: File) {
    data class Entry(val key: String, val label: String, val evidence: SensorEvidence?, val observed: Boolean = false)
    private val entries = linkedMapOf<String, Entry>()
    init {
        runCatching {
            require(file.length() <= 4 * 1024 * 1024)
            val json = JSONObject(file.readText())
            require(json.getInt("schema") == 2)
            val data = json.getJSONObject("apps")
            for (name in data.keys()) {
                val value = data.getJSONObject(name)
                entries[name] = Entry(value.getString("key"), value.getString("label"),
                    value.optString("evidence").takeIf(String::isNotEmpty)?.let(SensorEvidence::valueOf),
                    value.optBoolean("observed"))
            }
        }.onFailure { entries.clear() }
    }
    fun get(name: String, key: String): Entry? = entries[name]?.takeIf { it.key == key }
    fun put(name: String, entry: Entry) { entries[name] = entry }
    fun retain(names: Set<String>) { entries.keys.retainAll(names) }
    fun save() {
        val apps = JSONObject()
        entries.forEach { (name, entry) ->
            apps.put(name, JSONObject().put("key", entry.key).put("label", entry.label)
                .put("evidence", entry.evidence?.name.orEmpty()).put("observed", entry.observed))
        }
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val temp = File(file.parentFile, file.name + ".pending")
        try {
            FileOutputStream(temp).use {
                it.write(JSONObject().put("schema", 2).put("apps", apps).toString().toByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }

    /** An unchanged UNKNOWN is cached too; only an APK/scanner revision invalidates it. */
    fun resolve(name: String, key: String, label: String, declared: Boolean, observed: Boolean,
                scan: () -> SensorEvidence): Entry {
        val old = get(name, key)
        val seen = observed || old?.observed == true
        val evidence = when {
            declared -> SensorEvidence.DECLARED
            old?.evidence != null -> old.evidence
            seen -> null // Observation already establishes eligibility; no reason to open the APK.
            else -> scan()
        }
        return Entry(key, label, evidence, seen).also { put(name, it) }
    }
}
