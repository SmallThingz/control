package app.smallthingz.injector

import android.content.Context
import android.database.sqlite.SQLiteDatabase

/** Snapshot failures in the same transaction as their receipt, including startup reconciliation.
 * Acknowledgement/deletion never changes receipts or their recovery/admission evidence.
 */
internal val PLUGIN_INCIDENT_SCHEMA = listOf(
    """CREATE TABLE IF NOT EXISTS plugin_incidents (
        incident_id INTEGER PRIMARY KEY, receipt_key TEXT NOT NULL, revision INTEGER NOT NULL,
        plugin_id TEXT NOT NULL, generation TEXT, event TEXT NOT NULL, status TEXT NOT NULL,
        message TEXT NOT NULL, log TEXT NOT NULL, recorded_at INTEGER,
        acknowledged INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0,
        UNIQUE(receipt_key, revision))""",
    """CREATE INDEX IF NOT EXISTS plugin_incidents_visible ON plugin_incidents(deleted, incident_id)""",
    """CREATE TRIGGER IF NOT EXISTS plugin_incident_insert AFTER INSERT ON receipts
        WHEN NEW.status IN ('fail','unknown') BEGIN
        INSERT OR IGNORE INTO plugin_incidents
        (receipt_key,revision,plugin_id,generation,event,status,message,log,recorded_at)
        VALUES(NEW.key,NEW.revision,NEW.id,NEW.generation,NEW.event,NEW.status,NEW.message,NEW.log,
               CAST(strftime('%s','now') AS INTEGER)*1000);
        END""",
    """CREATE TRIGGER IF NOT EXISTS plugin_incident_update AFTER UPDATE OF status,message,log,revision ON receipts
        WHEN NEW.status IN ('fail','unknown') AND
          (OLD.status!=NEW.status OR OLD.message!=NEW.message OR OLD.log!=NEW.log OR OLD.revision!=NEW.revision)
        BEGIN
        INSERT OR IGNORE INTO plugin_incidents
        (receipt_key,revision,plugin_id,generation,event,status,message,log,recorded_at)
        VALUES(NEW.key,NEW.revision,NEW.id,NEW.generation,NEW.event,NEW.status,NEW.message,NEW.log,
               CAST(strftime('%s','now') AS INTEGER)*1000);
        END""",
    // Old receipts have no timestamp. Never invent an occurrence time at migration.
    """INSERT OR IGNORE INTO plugin_incidents
        (receipt_key,revision,plugin_id,generation,event,status,message,log,recorded_at)
        SELECT key,revision,id,generation,event,status,message,log,NULL FROM receipts
        WHERE status IN ('fail','unknown') ORDER BY revision,rowid"""
)

/** Nonoperational fault metadata: never insert/update a receipt or change recovery authority.
 * Dedupe by owner key even if a late observer obtains a different start-revision projection.
 */
internal const val INSERT_NATIVE_CLEANUP_INCIDENT = """
    INSERT INTO plugin_incidents
    (receipt_key,revision,plugin_id,generation,event,status,message,log,recorded_at)
    SELECT ?1,?2,?3,?4,'session','unknown',?5,?6,?7
    WHERE NOT EXISTS (SELECT 1 FROM plugin_incidents WHERE receipt_key=?1)
"""

internal data class PluginIncident(
    val id: Long, val receiptKey: String, val revision: Long, val pluginId: String,
    val generation: String?, val event: String, val status: String, val message: String,
    val log: String, val recordedAt: Long?, val acknowledged: Boolean, val verified: Boolean,
    val expectedUpdateRestored: Boolean = false,
) {
    val title: String get() = pluginIncidentTitle(pluginId, message, log)
    fun diagnostic(): String = listOf("Plugin: $pluginId", "Installation: ${generation ?: "unknown"}",
        "Request: $receiptKey", "Revision: $revision", "Event: $event", "Outcome: $status",
        "Recorded: ${recordedAt ?: "historical; timestamp unavailable"}",
        "Recovery verified: $verified", "Expected update recovery: $expectedUpdateRestored", message, log).joinToString("\n")
}

internal const val LEGACY_REFRESH_BLOCKED =
    "Package refresh requires the current enabled installation with no unresolved execution."
internal const val REFRESH_UNVERIFIED =
    "Application refresh paused: a previous operation is unverified. See Incidents."
internal const val REFRESH_BINDER_CAPACITY =
    "Application refresh paused: Android rejected the activity list. See Incidents."

internal fun pluginIncidentTitle(id: String, message: String, log: String): String = when {
    id == MIUI_RETENTION_ID && log.lineSequence().any { line ->
        line in listOf("hide_self", "show_hidden").map { field ->
            "MIUI worker failure java.io.IOException: Pending write differs from both saved images for $field"
        }
    } -> "MIUI's activity list changed during an unfinished write. Recovery is still required."
    id == MIUI_RETENTION_ID && "android.os.TransactionTooLargeException" in log ->
        "Android could not accept the activity-list transaction; its outcome is unverified."
    message == LEGACY_REFRESH_BLOCKED -> "Application refresh was blocked by an unresolved operation."
    else -> message.lineSequence().firstOrNull().orEmpty().ifBlank { "Operation failed" }
}

/** Read existing evidence without journal initialization, migration, repair, or runtime recovery.
 * Missing or unreadable history is unavailable, never an authoritative empty inventory.
 */
internal fun readStoredPluginIncidents(context: Context): List<PluginIncident> =
    SQLiteDatabase.openDatabase(context.getDatabasePath("plugin-receipts.db").path, null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        { _ -> /* A diagnostic read must not let Android's corruption handler delete evidence. */ }
    ).use(::readPluginIncidents)

internal const val READ_PLUGIN_INCIDENTS = """
    SELECT i.*, EXISTS(SELECT 1 FROM verified_session_receipts v JOIN receipts r ON r.key=v.verification
       WHERE v.key=i.receipt_key AND r.status='success') AS verified,
       restored.key AS restoration_key, restored.id AS restoration_id,
       restored.generation AS restoration_generation, restored.event AS restoration_event,
       restored.status AS restoration_status, restored.revision AS restoration_revision,
       restored.message AS restoration_message, restored.log AS restoration_log
       FROM plugin_incidents i LEFT JOIN receipts restored
       ON restored.key='@recovery/' || substr(i.receipt_key,10,36) || '/restore'
       WHERE i.deleted=0 ORDER BY i.incident_id DESC
"""

internal data class IncidentRestorationProof(
    val key: String, val pluginId: String, val generation: String?, val event: String,
    val status: String, val revision: Long, val message: String, val log: String,
)

private val ownerLossKey = Regex(
    "@session/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})/lost/([a-zA-Z0-9][a-zA-Z0-9._-]{0,95})"
)

/** Diagnostic proof only: never add an admission link, acknowledge, or hide the original loss.
 * Restoration does not imply an expected loss, a successful restart, or a currently live owner.
 */
internal fun ownerLossRestorationVerified(incident: PluginIncident, proof: IncidentRestorationProof): Boolean {
    if (incident.event != "disable" || incident.status != "unknown" ||
        incident.message != "Session owner was lost. Restoration is unconfirmed." || incident.log.isNotEmpty()) return false
    // The SQL join selects a candidate; only a full canonical owner/plugin key can establish identity.
    val match = ownerLossKey.matchEntire(incident.receiptKey) ?: return false
    val owner = match.groupValues[1]
    if (match.groupValues[2] != incident.pluginId || proof.pluginId != incident.pluginId ||
        proof.key != "@recovery/$owner/restore" || proof.event != "disable" || proof.status != "success" ||
        proof.revision <= incident.revision || proof.message != "Session restored.") return false
    // Historical loss receipts omit generation. The restore producer binds its generation to the
    // recorded owner and acknowledges this exact nonce. Do not invent a stamp on the original loss.
    if (proof.generation.isNullOrBlank() || incident.generation != null && incident.generation != proof.generation) return false
    return proof.log.lineSequence().count { it == "RESTORED $owner" } == 1
}

internal fun readPluginIncidents(db: SQLiteDatabase): List<PluginIncident> {
    val causes = SessionLossDiagnostics.read(db)
    return db.rawQuery(READ_PLUGIN_INCIDENTS, null).use { rows ->
        fun text(name: String) = rows.getString(rows.getColumnIndexOrThrow(name))
        fun number(name: String) = rows.getLong(rows.getColumnIndexOrThrow(name))
        buildList {
            while (rows.moveToNext()) {
                val incident = PluginIncident(number("incident_id"), text("receipt_key"), number("revision"),
                    text("plugin_id"), rows.getColumnIndexOrThrow("generation").let { if (rows.isNull(it)) null else rows.getString(it) },
                    text("event"), text("status"), text("message"), text("log"),
                    rows.getColumnIndexOrThrow("recorded_at").let { if (rows.isNull(it)) null else rows.getLong(it) },
                    number("acknowledged") != 0L, number("verified") != 0L)
                val proof = text("restoration_key")?.let { key ->
                    IncidentRestorationProof(key, text("restoration_id"),
                        text("restoration_generation"), text("restoration_event"), text("restoration_status"),
                        number("restoration_revision"), text("restoration_message"), text("restoration_log"))
                }
                val restored = proof?.let { ownerLossRestorationVerified(incident, it) } == true
                val expected = proof?.let {
                    causes[incident.receiptKey to incident.revision]?.provesExpectedUpdate(incident, it)
                } == true
                add(incident.copy(verified = incident.verified || restored, expectedUpdateRestored = expected))
            }
        }
    }
}


// Old admission refusals remain in receipts and the migrated journal. Display the originating
// execution incident once instead of turning every skipped automatic retry into another alarm.
internal fun pluginIncidentVisible(incident: PluginIncident): Boolean =
    !incident.expectedUpdateRestored && !(incident.pluginId == MIUI_RETENTION_ID && incident.status == "fail" &&
        incident.message == LEGACY_REFRESH_BLOCKED && incident.log.isEmpty())

/** Read from the Apps process without creating a second runtime or mutating receipts. */
fun hasStoredIncidentAlert(context: Context): Boolean =
    hasUnacknowledgedPluginIncidents(readStoredPluginIncidents(context))

internal fun hasUnacknowledgedPluginIncidents(rows: List<PluginIncident>): Boolean =
    rows.any { pluginIncidentVisible(it) && !it.acknowledged }

/** Group only identical failures; volatile worker identity is not part of the cause.
 * Every original receipt and its full log remains available in the group.
 */
internal data class PluginIncidentGroup(val occurrences: List<PluginIncident>) {
    // Journal IDs order occurrences; native termination can reuse an older start receipt's revision.
    val latest get() = occurrences.maxBy { it.id }
    val ids get() = occurrences.map { it.id }
    val acknowledged get() = occurrences.all { it.acknowledged }
    val verified get() = occurrences.all { it.verified }
    fun diagnostic() = "Occurrences: ${occurrences.size}\n\n" +
        occurrences.joinToString("\n\n---\n\n") { it.diagnostic() }
}

internal fun groupPluginIncidents(rows: List<PluginIncident>): List<PluginIncidentGroup> =
    rows.filter(::pluginIncidentVisible).groupBy {
        listOf(it.pluginId, it.event, it.status, it.message,
            when {
                it.receiptKey.startsWith("@native/") && it.event == "session" ->
                    it.log.lineSequence().filterNot { line ->
                        line.startsWith("Session owner: ") || line.startsWith("Start request: ")
                    }.joinToString("\n")
                it.pluginId == MIUI_RETENTION_ID -> incidentCauseLog(it.log)
                else -> it.log
            })
    }.values.map { PluginIncidentGroup(it.sortedByDescending { row -> row.id }) }
        .sortedByDescending { it.latest.id }

private fun incidentCauseLog(log: String): String = log.lineSequence()
    .filterNot { it.startsWith("INJECTOR_REFRESH_BOOT ") }
    .joinToString("\n") { line ->
        if (line.startsWith("MIUI stage:")) line.replace(Regex("\\b(pid|boot_ms|elapsed_ms)=\\d+"), "$1=<runtime>")
        else line
    }

// Expected pre-execution contention is not an exceptional plugin failure.
internal fun pluginClaimFailureStatus(error: Exception) =
    if (error is PluginBusy || error is PluginAdmissionBlocked) "cancelled" else "fail"

/** Expiry and explicit policy/user stops are normal. Loss of a hold/service is exceptional. */
internal fun expectedNativeSessionEnd(reason: String): Boolean =
    reason in setOf("expired", "disabled", "notification_stop", "screen_off", "locked",
        "resume_cancelled", "start_rollback")

internal fun nativeProcessLossReason(exits: List<RecoveryExit>, recordedAt: Long): String? =
    exits.filter { it.timestamp >= recordedAt }.firstOrNull {
        it.reason !in setOf(android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            android.app.ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE)
    }?.let { "process_exit_${it.reason}" }

internal class PluginAdmissionBlocked(message: String) : IllegalStateException(message)
internal fun requirePluginAdmission(allowed: Boolean, message: String) {
    if (!allowed) throw PluginAdmissionBlocked(message)
}
