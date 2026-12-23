package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.util.UUID

internal data class LocalMiuiRecoveryRecord(
    val before: String,
    val after: String,
    val state: String,
    val approval: String,
    val oldPin: GithubReleasePin,
    val provenance: LocalPackageProvenance,
    val failures: List<LocalMiuiRecoveryReceipt>,
) {
    init {
        listOf(before, after, state, approval).forEach { require(UUID.fromString(it).toString() == it) }
        require(before != after && before == provenance.predecessorGeneration)
        require(oldPin.sha256.matches(Regex("[0-9a-f]{64}")) &&
            oldPin.commit.matches(Regex("[0-9a-f]{40}")))
        require(oldPin.sha256 == provenance.predecessorSha256)
        require(failures.isNotEmpty() && failures.map { it.key }.distinct().size == failures.size &&
            failures.map { it.revision }.distinct().size == failures.size)
        failures.forEach {
            require(it.key.isNotBlank() && it.key.length <= 256 && it.key.none(Char::isISOControl))
            require(it.revision > 0 && it.event.isNotBlank() && it.status.isNotBlank())
        }
    }

    fun toJson(): JSONObject = JSONObject().put("before", before).put("after", after)
        .put("state", state).put("approval", approval).put("oldPin", oldPin.toJson())
        .put("provenance", provenance.toJson()).put("failures", JSONArray().also { rows ->
            failures.forEach { receipt ->
                rows.put(JSONObject().put("key", receipt.key).put("revision", receipt.revision)
                    .put("event", receipt.event).put("status", receipt.status).put("message", receipt.message))
            }
        })

    companion object {
        fun parse(json: JSONObject): LocalMiuiRecoveryRecord {
            require(json.keys().asSequence().toSet() == setOf("before", "after", "state", "approval",
                "oldPin", "provenance", "failures"))
            val pin = json.getJSONObject("oldPin")
            require(pin.keys().asSequence().toSet() ==
                setOf("repository", "commit", "tag", "asset", "sha256", "manifestPath"))
            val rows = json.getJSONArray("failures")
            val failures = List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                require(row.keys().asSequence().toSet() == setOf("key", "revision", "event", "status", "message"))
                val revision = row.get("revision")
                require(revision is Number)
                val exactRevision = BigDecimal(revision.toString()).longValueExact()
                LocalMiuiRecoveryReceipt(row.get("key") as String, exactRevision, row.get("event") as String,
                    row.get("status") as String, row.get("message") as String)
            }
            return LocalMiuiRecoveryRecord(json.get("before") as String, json.get("after") as String,
                json.get("state") as String, json.get("approval") as String, GithubReleasePin.parse(pin),
                LocalPackageProvenance.parse(json.getJSONObject("provenance")), failures)
        }
    }
}
