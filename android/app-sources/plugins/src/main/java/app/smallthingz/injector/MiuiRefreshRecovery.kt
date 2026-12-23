package app.smallthingz.injector

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.util.UUID

internal const val MIUI_RETENTION_ID = "miui-activity-retention"
internal const val MIUI_REFRESH_VERIFIED = "MIUI package refresh recovered and verified active."
internal const val MIUI_REFRESH_NOT_DISPATCHED = "MIUI recovery rejected before dispatch."
private const val MIUI_UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
private const val MIUI_HASH = "[0-9a-f]{64}"

internal data class MiuiRefreshRecovery(
    val installationId: String,
    val packageSha256: String,
    val failedReceiptRevision: Long,
    val bootId: String,
    val journalSha256: String,
    val additionalPeriodicReceiptRevisions: List<Long> = emptyList(),
    val settledActive: Boolean = false,
) {
    init {
        require(installationId.matches(Regex(MIUI_UUID)) && bootId.matches(Regex(MIUI_UUID)))
        require(packageSha256.matches(Regex(MIUI_HASH)) && journalSha256.matches(Regex(MIUI_HASH)))
        require(failedReceiptRevision > 0)
        require(additionalPeriodicReceiptRevisions.all { it > failedReceiptRevision } &&
            additionalPeriodicReceiptRevisions.distinct().size == additionalPeriodicReceiptRevisions.size)
    }

    fun fingerprint() = (listOf(installationId, packageSha256, failedReceiptRevision, bootId, journalSha256) +
        additionalPeriodicReceiptRevisions.sorted()).joinToString("\u0000", prefix = "miui-recovery\u0000") +
        if (settledActive) "\u0000settled-active" else ""

    fun matches(plugin: InstalledPlugin): Boolean {
        val manifest = plugin.manifest
        val pin = plugin.sourcePin
        return plugin.installationId == installationId && plugin.requestedOn && manifest.id == MIUI_RETENTION_ID &&
            manifest.backend == "root" && manifest.runtime == "shell" && manifest.session == null &&
            manifest.triggers.packageChanges && manifest.hooks.enable == "hook.sh" &&
            manifest.liveUpdate?.inspect == manifest.hooks.enable &&
            (plugin.isReviewedLocalMiui() && packageSha256 == plugin.localProvenance?.sha256 ||
            pin != null && pin.repository.equals(PluginCatalog.DEFAULT_CATALOG.url, ignoreCase = true) &&
            pin.manifestPath == "plugins/$MIUI_RETENTION_ID/plugin.json" &&
            pin.sha256.equals(packageSha256, ignoreCase = true))
    }

    fun reviewedFailureKeys(rows: List<MiuiRefreshFailure>): List<String>? {
        val expected = additionalPeriodicReceiptRevisions.toSet() + failedReceiptRevision
        if (rows.size != expected.size || rows.map { it.revision }.toSet() != expected) return null
        return rows.sortedBy { it.revision }.map { row ->
            if (row.event != "interval" || row.status != "fail") return null
            val matches = if (row.revision == failedReceiptRevision) isPackageRefresh(row.key, installationId)
                else isScheduledRefresh(row.key, installationId, "interval")
            if (!matches) return null
            row.key
        }
    }

    companion object {
        private const val ADDITIONAL = "additional_periodic_receipt_revisions"
        private const val SETTLED = "settled_active"
        private val fields = listOf("installation_id", "package_sha256", "failed_receipt_revision", "boot_id", "journal_sha256")

        fun parse(json: JSONObject): MiuiRefreshRecovery {
            val names = json.keys().asSequence().toSet()
            require(names.containsAll(fields) && names.all { it in fields || it == ADDITIONAL || it == SETTLED })
            fun string(field: String) = json.get(field) as String
            val revision = (json.get("failed_receipt_revision") as BigDecimal).longValueExact()
            val additional = if (!json.has(ADDITIONAL)) emptyList() else {
                val array = json.getJSONArray(ADDITIONAL)
                List(array.length()) { (array.get(it) as BigDecimal).longValueExact() }
            }
            return MiuiRefreshRecovery(string("installation_id"), string("package_sha256"), revision,
                string("boot_id"), string("journal_sha256"), additional, json.has(SETTLED) && json.get(SETTLED) as Boolean)
        }

        fun schema(): JSONObject {
            val properties = JSONObject()
            for (field in fields) {
                val schema = when (field) {
                    "installation_id", "boot_id" -> JSONObject().put("type", "string").put("pattern", "^$MIUI_UUID$")
                    "failed_receipt_revision" -> JSONObject().put("type", "integer").put("minimum", 1)
                    else -> JSONObject().put("type", "string").put("pattern", "^$MIUI_HASH$")
                }
                properties.put(field, schema)
            }
            properties.put(ADDITIONAL, JSONObject().put("type", "array").put("uniqueItems", true)
                .put("items", JSONObject().put("type", "integer").put("minimum", 1))
                .put("description", "Explicitly reviewed later failed periodic receipts on this installation, if any."))
            properties.put(SETTLED, JSONObject().put("type", "boolean").put("default", false)
                .put("description", "Require the reviewed journal to be settled TXN2 and verify ACTIVE before Enable."))
            return JSONObject().put("type", "object").put("additionalProperties", false)
                .put("description", "Explicit reviewed recovery of an enabled MIUI package refresh. " +
                    "Supply the current installation and package pin, exact failed receipt revision, kernel boot ID " +
                    "and SHA-256 of the reviewed journal. By default recovery requires a pending TXN3 journal.")
                .put("properties", properties).put("required", JSONArray(fields))
        }
    }
}

internal data class MiuiRefreshFailure(val key: String, val revision: Long, val event: String, val status: String)

private val activeProof = Regex("""MIUI_STATE ($MIUI_UUID) ($MIUI_UUID) ACTIVE ($MIUI_HASH) [0-9]+\n""")

internal fun miuiActiveJournal(output: PluginOutput, challenge: String, bootId: String): String? {
    if (output.code != 0) return null
    val match = activeProof.matchEntire(output.text) ?: return null
    return match.groupValues[3].takeIf { match.groupValues[1] == challenge && match.groupValues[2] == bootId }
}

internal fun verifyMiuiRefresh(request: MiuiRefreshRecovery, enable: () -> PluginOutput,
                               inspect: (String) -> PluginOutput, capture: (String) -> Unit) {
    val execution = enable()
    capture(execution.text)
    if (execution.code == 125 && execution.text == "$MIUI_REFRESH_NOT_DISPATCHED\n")
        error(MIUI_REFRESH_NOT_DISPATCHED)
    if (execution.code != 0) throw PluginUnknown("MIUI Enable exited with code ${execution.code}. Recovery remains unconfirmed.")
    val challenge = UUID.randomUUID().toString()
    val inspection = inspect(challenge)
    capture(execution.text + inspection.text)
    val active = miuiActiveJournal(inspection, challenge, request.bootId)
    if (active == null || (!request.settledActive && active == request.journalSha256))
        throw PluginUnknown("MIUI Enable completed but the current boot's ACTIVE state was not verified.")
}
