package app.smallthingz.injector

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.Process
import org.json.JSONObject
import java.util.UUID

private const val PROCESS_SUMMARY_PREFIX = "injector-owner-v1:"
private const val OWNER_PROCESS_TOKEN = "diagnosticProcessToken"

private fun canonicalUuid(value: String): Boolean =
    runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

internal fun ownerProcessSummary(token: String): ByteArray? =
    if (canonicalUuid(token)) (PROCESS_SUMMARY_PREFIX + token).toByteArray(Charsets.US_ASCII) else null

/** One health-diagnostic writer per app process. Publication failure never gates an owner. */
internal class OwnerProcessSummaryRegistration {
    private var attempted = false
    var token: String? = null
        private set

    @Synchronized fun register(sdk: Int, processToken: String, publish: (ByteArray) -> Unit) {
        if (attempted) return
        attempted = true
        if (sdk < 30) return
        val bytes = ownerProcessSummary(processToken) ?: return
        try {
            publish(bytes)
            token = processToken
        } catch (_: Exception) {
            // Throttling, unsupported service, or any unavailable evidence stays unclassified.
        }
    }

    @Synchronized fun stampNewOwner(record: JSONObject) {
        token?.let { record.put(OWNER_PROCESS_TOKEN, it) }
    }
}

internal data class OwnerProcessExit(
    val processName: String?, val realUid: Int, val packageUid: Int, val pid: Int,
    val reason: Int, val timestamp: Long, val summary: ByteArray?,
)

internal data class OwnerUpdateExit(
    val owner: String, val generation: String, val processToken: String,
    val processName: String, val uid: Int, val pid: Int, val timestamp: Long,
)

/** Match the old owner, not the newest exit/owner or the broadcast that happened to discover it. */
internal fun ownerPackageUpdateExit(
    sdk: Int, record: JSONObject, generation: String?, currentProcessToken: String,
    ownProcess: String, ownUid: Int, exits: List<OwnerProcessExit>,
): OwnerUpdateExit? {
    if (sdk < 34) return null // USER_REQUESTED on older releases is ambiguous.
    val token = record.optString(OWNER_PROCESS_TOKEN)
    val expected = ownerProcessSummary(token) ?: return null
    val owner = record.optString("nonce")
    if (token == currentProcessToken || !canonicalUuid(owner) || generation == null ||
        !canonicalUuid(generation) || record.optString("generation") != generation) return null
    val exit = exits.filter { it.summary?.contentEquals(expected) == true }.singleOrNull() ?: return null
    if (exit.processName != ownProcess || exit.realUid != ownUid || exit.packageUid != ownUid ||
        exit.reason != ApplicationExitInfo.REASON_PACKAGE_UPDATED || exit.pid <= 0 || exit.timestamp <= 0) return null
    return OwnerUpdateExit(owner, generation, token, ownProcess, ownUid, exit.pid, exit.timestamp)
}

internal const val SESSION_LOSS_DIAGNOSTIC_SCHEMA = """
    CREATE TABLE IF NOT EXISTS session_owner_loss_diagnostics (
        receipt_key TEXT NOT NULL, revision INTEGER NOT NULL, plugin_id TEXT NOT NULL,
        generation TEXT NOT NULL, owner TEXT NOT NULL, process_token TEXT NOT NULL,
        process_name TEXT NOT NULL, uid INTEGER NOT NULL, exit_pid INTEGER NOT NULL,
        exit_timestamp INTEGER NOT NULL, exit_reason INTEGER NOT NULL,
        PRIMARY KEY(receipt_key, revision))
"""

internal data class OwnerLossDiagnostic(
    val key: String, val revision: Long, val pluginId: String, val cause: OwnerUpdateExit,
) {
    fun provesExpectedUpdate(incident: PluginIncident, restoration: IncidentRestorationProof): Boolean =
        key == incident.receiptKey && revision == incident.revision && pluginId == incident.pluginId &&
            key == "@session/${cause.owner}/lost/$pluginId" && canonicalUuid(cause.owner) &&
            canonicalUuid(cause.generation) && ownerProcessSummary(cause.processToken) != null &&
            cause.generation == restoration.generation && cause.pid > 0 && cause.timestamp > 0 &&
            ownerLossRestorationVerified(incident, restoration)
}

/** Optional diagnostic storage; never participates in receipt admission or restoration. */
internal object SessionLossDiagnostics {
    private val registration = OwnerProcessSummaryRegistration()

    fun register(context: Context) {
        registration.register(Build.VERSION.SDK_INT, PluginRecovery.processId) { bytes ->
            if (Build.VERSION.SDK_INT >= 30) {
                context.getSystemService(ActivityManager::class.java).setProcessStateSummary(bytes)
            }
        }
    }

    fun stampNewOwner(record: JSONObject) {
        try { registration.stampNewOwner(record) } catch (_: Exception) { /* Optional only. */ }
    }

    fun createStore(db: SQLiteDatabase) {
        try { db.execSQL(SESSION_LOSS_DIAGNOSTIC_SCHEMA) } catch (_: Exception) { /* Leave visible. */ }
    }

    fun capture(context: Context, record: JSONObject?, generation: () -> String?): OwnerUpdateExit? {
        if (Build.VERSION.SDK_INT < 34 || record == null || !record.has(OWNER_PROCESS_TOKEN)) return null
        return try {
            val currentGeneration = generation()
            val exits = context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, 0, 32).map {
                    OwnerProcessExit(it.processName, it.realUid, it.packageUid, it.pid,
                        it.reason, it.timestamp, it.processStateSummary)
                }
            ownerPackageUpdateExit(Build.VERSION.SDK_INT, record, currentGeneration, PluginRecovery.processId,
                context.packageName, Process.myUid(), exits)
        } catch (_: Exception) { null }
    }

    /** Called only alongside a newly created loss; no scan/backfill of older incidents. */
    fun recordNewLoss(db: SQLiteDatabase, receipt: PluginReceipt, cause: OwnerUpdateExit?) {
        if (cause == null) return
        try {
            db.insertOrThrow("session_owner_loss_diagnostics", null, ContentValues().apply {
                put("receipt_key", receipt.key); put("revision", receipt.revision); put("plugin_id", receipt.id)
                put("generation", cause.generation); put("owner", cause.owner); put("process_token", cause.processToken)
                put("process_name", cause.processName); put("uid", cause.uid); put("exit_pid", cause.pid)
                put("exit_timestamp", cause.timestamp); put("exit_reason", ApplicationExitInfo.REASON_PACKAGE_UPDATED)
            })
        } catch (_: Exception) { /* A failed diagnostic write cannot change recovery or hide the incident. */ }
    }

    fun read(db: SQLiteDatabase): Map<Pair<String, Long>, OwnerLossDiagnostic> = try {
        db.rawQuery("SELECT * FROM session_owner_loss_diagnostics", null).use { rows ->
            buildMap {
                fun text(name: String) = rows.getString(rows.getColumnIndexOrThrow(name))
                fun number(name: String) = rows.getLong(rows.getColumnIndexOrThrow(name))
                while (rows.moveToNext()) {
                    if (number("exit_reason") != ApplicationExitInfo.REASON_PACKAGE_UPDATED.toLong()) continue
                    val cause = OwnerUpdateExit(text("owner"), text("generation"), text("process_token"),
                        text("process_name"), number("uid").toInt(), number("exit_pid").toInt(), number("exit_timestamp"))
                    val value = OwnerLossDiagnostic(text("receipt_key"), number("revision"), text("plugin_id"), cause)
                    put(value.key to value.revision, value)
                }
            }
        }
    } catch (_: Exception) { emptyMap() } // Includes legacy databases with no diagnostic table.
}
