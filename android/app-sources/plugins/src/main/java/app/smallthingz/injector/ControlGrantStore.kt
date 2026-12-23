package app.smallthingz.injector

import org.json.JSONObject
import java.security.MessageDigest

/** One installation per actual durable write unit; never a shared mutable preferences map. */
internal class ControlGrantStore(
    private val open: (String) -> UnitStore,
    private val names: () -> List<String>,
) {
    interface UnitStore {
        fun readRecord(): String?
        fun commitRecord(value: String): Boolean
    }

    fun read(key: String): ControlGrantLedger.State? {
        val value = open(unitName(key)).readRecord() ?: return null
        val data = JSONObject(value)
        require(data.get("identity") == key)
        require(data.get("version") == 2 && data.get("scope") == "MANAGE")
        fun revision(name: String) = ControlGrantLedger.parseRevision(data.get(name) as String)
        return ControlGrantLedger.State(revision("issued"), revision("approved"), revision("revoked_through"))
    }

    fun write(key: String, state: ControlGrantLedger.State): Boolean {
        val value = JSONObject().put("identity", key).put("version", 2).put("scope", "MANAGE")
            .put("issued", state.revision.toString()).put("approved", state.approved.toString())
            .put("revoked_through", state.revokedThrough.toString()).toString()
        return open(unitName(key)).commitRecord(value)
    }

    fun identities(): List<String> = names().distinct().filter { namePattern.matches(it) }.mapNotNull { name ->
        // Listing is not authorization. Unreadable rows are omitted and direct access still
        // fails unavailable; callers are subsequently revalidated against PackageManager.
        runCatching {
            val data = JSONObject(open(name).readRecord() ?: return@mapNotNull null)
            val identity = data.get("identity") as String
            require(unitName(identity) == name)
            identity
        }.getOrNull()
    }

    companion object {
        private const val prefix = "integration_client_v2_"
        private val namePattern = Regex("${prefix}[0-9a-f]{64}")
        fun unitName(key: String): String = prefix + MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
