package app.smallthingz.injector

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import org.json.JSONObject

/** Presence of evidence in Injector. A successful disable never rewrites another request's receipt. */
internal data class PluginStatusDiagnostic(
    val receipts: PluginReceiptFlags?,
    val session: SupervisedSessionEvidence?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("running_receipt", presence(receipts?.running))
        .put("waiting_receipt", presence(receipts?.waiting))
        .put("historical_unknown_receipt", presence(receipts?.historicalUnknown))
        .apply {
            session?.let {
                put("supervised_session", JSONObject()
                    .put("live_owner", presence(it.liveOwner))
                    .put("recorded_owner", presence(it.recordedOwner))
                    .put("recovery_intent", presence(it.recoveryIntent)))
            }
        }

    private fun presence(value: Boolean?): String = when (value) {
        true -> "present"
        false -> "absent"
        null -> "unknown"
    }
}

internal data class SupervisedSessionEvidence(val liveOwner: Boolean, val recordedOwner: Boolean?, val recoveryIntent: Boolean?)
internal data class PluginReceiptFlags(val running: Boolean, val waiting: Boolean, val historicalUnknown: Boolean)

// All generations for this ID. A newer success must not hide an unrelated unknown.
// Select only statuses: no keys, caller identifiers, messages, log or private profile.
internal const val PLUGIN_RECEIPT_FLAGS = """
    SELECT EXISTS(SELECT 1 FROM receipts WHERE id=?1 AND status='running'),
           EXISTS(SELECT 1 FROM receipts WHERE id=?1 AND status='waiting'),
           EXISTS(SELECT 1 FROM receipts WHERE id=?1 AND status='unknown')
"""

/** Called under the runtime lock. Opening PluginJournal here would reconcile old running receipts. */
internal fun readPluginStatusDiagnostic(context: Context, plugin: InstalledPlugin, liveOwner: Boolean): PluginStatusDiagnostic {
    val id = plugin.manifest.id
    fun recorded(name: String, key: String): Boolean? = try {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).contains(key)
    } catch (_: RuntimeException) {
        null
    }
    val flags = try {
        // Android's default corruption handler can delete the database. A status read must not repair it.
        SQLiteDatabase.openDatabase(context.getDatabasePath("plugin-receipts.db").path, null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS, { _ -> }).use { db ->
            db.rawQuery(PLUGIN_RECEIPT_FLAGS, arrayOf(id)).use { rows ->
                if (rows.moveToFirst()) PluginReceiptFlags(
                    rows.getInt(0) != 0, rows.getInt(1) != 0, rows.getInt(2) != 0,
                ) else null
            }
        }
    } catch (_: SQLiteException) {
        null
    } catch (_: SecurityException) {
        null
    }
    val session = plugin.manifest.session?.let {
        SupervisedSessionEvidence(liveOwner, recorded("plugin-session-owners", id),
            recorded("plugin-desired-sessions", plugin.installationId))
    }
    return PluginStatusDiagnostic(flags, session)
}
