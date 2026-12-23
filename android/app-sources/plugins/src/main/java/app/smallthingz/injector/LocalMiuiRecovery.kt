package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.util.UUID

internal data class LocalMiuiRecoveryReceipt(
    val key: String, val revision: Long, val event: String, val status: String, val message: String,
)

internal data class LocalMiuiPendingRecovery(
    val failedReceiptRevision: Long,
    val unknownEnableReceiptRevision: Long,
) {
    init {
        require(failedReceiptRevision == 1600L && unknownEnableReceiptRevision == 1651L)
    }

    fun reviewedKeys(rows: List<LocalMiuiRecoveryReceipt>, generation: String): List<String>? {
        if (runCatching { UUID.fromString(generation).toString() == generation }.getOrDefault(false).not()) return null
        if (rows.size != 2 || rows.map { it.revision }.toSet() !=
            setOf(failedReceiptRevision, unknownEnableReceiptRevision) || rows.map { it.key }.distinct().size != 2) return null
        val failed = rows.single { it.revision == failedReceiptRevision }
        val unknown = rows.single { it.revision == unknownEnableReceiptRevision }
        if (failed.event != "interval" || failed.status != "fail" || !isPackageRefresh(failed.key, generation)) return null
        if (unknown.event != "enable" || unknown.status != "unknown" ||
            unknown.message != "MIUI Enable exited with code 1. Recovery remains unconfirmed.") return null
        return listOf(failed.key, unknown.key)
    }

    fun fingerprint(): String = "$failedReceiptRevision\u0000$unknownEnableReceiptRevision"

    fun toJson(): JSONObject = JSONObject().put(FAILED, failedReceiptRevision).put(UNKNOWN, unknownEnableReceiptRevision)

    companion object {
        private const val FAILED = "failed_receipt_revision"
        private const val UNKNOWN = "unknown_enable_receipt_revision"

        fun parse(json: JSONObject): LocalMiuiPendingRecovery {
            require(json.keys().asSequence().toSet() == setOf(FAILED, UNKNOWN))
            fun revision(field: String): Long = when (val value = json.get(field)) {
                is BigDecimal -> value.longValueExact()
                is Byte, is Short, is Int, is Long -> (value as Number).toLong()
                else -> throw IllegalArgumentException("Receipt revision must be an integer")
            }
            return LocalMiuiPendingRecovery(revision(FAILED), revision(UNKNOWN))
        }

        fun schema(): JSONObject = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("required", JSONArray(listOf(FAILED, UNKNOWN)))
            .put("properties", JSONObject()
                .put(FAILED, JSONObject().put("type", "integer").put("const", 1600))
                .put(UNKNOWN, JSONObject().put("type", "integer").put("const", 1651)))
    }
}
