package app.smallthingz.injector

import android.app.Activity
import app.smallthingz.injector.awake.ScreenAwakeCapability
import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.util.concurrent.Executors

private const val MIUI_ENABLE_NOT_DISPATCHED = "MIUI Enable not dispatched: "
private class MiuiEnableNotDispatched(reason: String) : IllegalStateException(MIUI_ENABLE_NOT_DISPATCHED + reason)
private const val MIUI_ORDERED_VERIFIED = "MIUI ordered Enable verified."
private class MiuiOrderedApplied(val retainedLog: String) : Exception()
private class MiuiOrderedRetired(val retainedLog: String) : Exception("Ordered Enable retired without successor dispatch.")
private const val NOT_SUPERSEDED = "key NOT IN (SELECT key FROM configure_dispatch WHERE superseded_by IS NOT NULL)"
private const val NEEDS_SESSION_RECONCILIATION =
    "(status!='unknown' OR (event!='$VERIFY_RESTORATION' AND key NOT IN (SELECT key FROM verified_session_receipts)))"
internal const val SETTLE_VERIFIED_SESSION_RECEIPTS = """
    INSERT OR IGNORE INTO verified_session_receipts(key, verification)
    SELECT r.key, ?1 FROM receipts r LEFT JOIN configure_dispatch d ON d.key=r.key
    WHERE r.id=?2 AND r.revision<?3 AND r.status='unknown'
      AND ((r.key IN (?4,?5,?6,?7) AND (r.generation IS NULL OR r.generation=?8))
           OR (r.event='configure' AND r.generation=?8 AND d.owner=?9))
"""
private const val UNRESTORED_ROWS = """
    FROM receipts r WHERE id=?1 AND generation=?2
      AND event IN ('enable','disable','run','boot','interval','configure')
      AND (status='unknown' OR (status='fail' AND message GLOB 'Hook exited with code *. Side effects may have occurred.'))
      AND NOT EXISTS (SELECT 1 FROM configure_dispatch WHERE key=r.key AND superseded_by IS NOT NULL)
      AND rowid > (SELECT COALESCE(MAX(rowid),0) FROM receipts WHERE id=?1 AND generation=?2
                   AND event='disable' AND status='success' AND message='Completed disable')
"""
internal const val UNRESTORED_ACTION = "SELECT 1 $UNRESTORED_ROWS LIMIT 1"
internal const val PACKAGE_REFRESH_UNRESTORED = """
    SELECT r.key, r.revision, r.event, r.status $UNRESTORED_ROWS
      AND NOT EXISTS (
        SELECT 1 FROM verified_session_receipts settled JOIN receipts proof ON proof.key=settled.verification
        WHERE settled.key=r.key AND proof.id=r.id AND proof.generation=r.generation AND proof.event='enable'
          AND proof.status='success' AND proof.message='$MIUI_REFRESH_VERIFIED' AND proof.revision>r.revision
          AND r.id='$MIUI_RETENTION_ID'
          AND ((r.event='interval' AND r.status='fail' AND
               (r.key GLOB ('@job/' || r.generation || '/packages/*') OR
                r.key GLOB ('@job/' || r.generation || '/interval/[0-9]*'))) OR
               (r.event='enable' AND r.status='unknown' AND
                r.message='MIUI Enable exited with code 1. Recovery remains unconfirmed.'))
      )
"""
internal const val MIUI_REFRESH_ACTIVE_WORK = """
    SELECT 1 FROM receipts r WHERE id=?1 AND key<>?2 AND status IN ('running','waiting','unknown')
      AND $NOT_SUPERSEDED AND $NEEDS_SESSION_RECONCILIATION
      AND NOT (r.status='unknown' AND r.id='$MIUI_RETENTION_ID' AND r.event='interval'
        AND r.generation IS NOT NULL AND r.generation=?3
        AND r.key GLOB ('@job/' || r.generation || '/packages/?*') AND EXISTS (
        SELECT 1 FROM receipts restored
        WHERE restored.id=r.id AND restored.generation=r.generation
          AND restored.revision>r.revision AND restored.event='disable'
          AND restored.status='success' AND restored.message='Completed disable'
      )) LIMIT 1
"""
private const val REFRESH_BLOCKED = REFRESH_UNVERIFIED
private class RefreshAdmissionBlocked : IllegalStateException(REFRESH_BLOCKED)
internal const val PACKAGE_REFRESH_ACTIVE_WORK = """
    SELECT 1 FROM receipts WHERE id=?1 AND generation=?2 AND key<>?3
      AND status IN ('running','waiting') LIMIT 1
"""
internal const val FAILED_REPAIR_DISABLE = """
    SELECT key, generation FROM receipts
    WHERE id=?1 AND (generation=?2 OR (generation=?3 AND key=?4)) AND event='disable' AND status='fail'
      AND message GLOB 'Hook exited with code *. Side effects may have occurred.'
      AND rowid > (SELECT COALESCE(MAX(rowid),0) FROM receipts
                   WHERE id=?1 AND event='disable' AND status='success')
    ORDER BY rowid DESC LIMIT 1
"""
internal const val MIUI_ENABLE_RECEIPT_ADMISSION = """
    SELECT 1 FROM receipts WHERE key=?1 AND id=?2 AND generation=?3 AND event='enable' AND status='running'
      AND NOT EXISTS (SELECT 1 FROM receipts WHERE id=?2 AND key<>?1 AND status IN ('running','waiting','unknown')
                      AND $NOT_SUPERSEDED AND $NEEDS_SESSION_RECONCILIATION)
"""
private const val SUPERSEDE_CONFIGURE = """
    UPDATE configure_dispatch SET superseded_by=?1
    WHERE superseded_by IS NULL AND owner=(SELECT owner FROM configure_dispatch WHERE key=?1 AND accepted IS NOT NULL)
      AND key IN (SELECT old.key FROM receipts old JOIN receipts newer
        ON newer.key=?1 AND newer.id=old.id AND newer.generation=old.generation AND newer.rowid>old.rowid
        WHERE old.event='configure' AND old.status='unknown' AND
          (configure_dispatch.owner NOT LIKE 'settings-v1/%' OR old.rowid >
            (SELECT COALESCE(MAX(rowid),0) FROM receipts WHERE id=old.id AND event='disable' AND status='success')))
"""
private const val CONTROLLER_ORPHANS = """
    SELECT key FROM receipts WHERE id=?1 AND generation=?2 AND boot=?3 AND status='unknown'
"""
internal const val BLOCK_CONTROLLER_REMOVAL = """
    SELECT 1 FROM receipts r WHERE id=?1 AND generation=?2 AND
      (status IN ('running','waiting') OR (status='unknown' AND
       NOT EXISTS (SELECT 1 FROM configure_dispatch WHERE key=r.key AND superseded_by IS NOT NULL) AND
       r.rowid > (SELECT COALESCE(MAX(rowid),0) FROM receipts WHERE id=?1 AND generation=?2
                  AND event='disable' AND status='success'))) LIMIT 1
"""
// A confirmed Disable has fenced older configure writers and restored their controller.
internal const val SETTINGS_INSPECTION_ROWS = """
    SELECT CASE WHEN r.event='configure' AND r.generation=?2 AND r.boot=?4 AND d.owner=?3 THEN r.key END
    FROM receipts r LEFT JOIN configure_dispatch d USING(key)
    WHERE r.id=?1 AND r.status='unknown' AND d.superseded_by IS NULL AND
      r.revision > (SELECT COALESCE(MAX(revision),0) FROM receipts WHERE id=?1 AND event='disable' AND status='success')
"""
// A receipt's revision advances on completion. Its rowid preserves admission order.
private const val INSERT_NATIVE_END = """
    INSERT OR IGNORE INTO receipts(key,id,event,status,message,log,generation,revision)
    SELECT ?1,started.id,'disable','success','Completed disable',?2,?3,
           (SELECT COALESCE(MAX(revision),0)+1 FROM receipts)
    FROM receipts started
    WHERE started.key=?4 AND started.id=?5 AND started.event IN ('enable','run') AND started.status='success'
      AND NOT EXISTS (
        SELECT 1 FROM receipts newer WHERE newer.id=started.id AND newer.rowid>started.rowid
          AND newer.event IN ('enable','run','disable')
          AND newer.status NOT IN ('fail','cancelled')
      )
"""
private const val NATIVE_END_PENDING_SUCCESSOR = """
    SELECT newer.key FROM receipts started JOIN receipts newer
      ON newer.id=started.id AND newer.rowid>started.rowid
    WHERE started.key=? AND started.id=?
      AND newer.event IN ('enable','run','disable') AND newer.status IN ('running','waiting')
    ORDER BY newer.rowid DESC LIMIT 1
"""

internal fun sessionWindowAllowsStart(state: Lifecycle.State?, closing: Boolean, attached: Boolean,
                                     shown: Boolean, windowVisibility: Int, requireResumed: Boolean,
                                     focused: Boolean, multiWindow: Boolean): Boolean =
    state != null && state.isAtLeast(Lifecycle.State.STARTED) && !closing && attached && shown &&
        windowVisibility == View.VISIBLE && (!requireResumed || (state == Lifecycle.State.RESUMED && (focused || multiWindow)))

/** A metadata-free toggle may enable a native plugin without running its separate Run action. */
internal fun nativeAcquisitionHook(hooks: PluginHooks, event: String): String? = when (event) {
    "enable" -> hooks.enable
    "run" -> hooks.run
    else -> null
}

/** Call on the main thread. Android still decides whether to accept a foreground-service start. */
internal fun Activity.isSessionWindowUsable(requireResumed: Boolean = false): Boolean {
    if (this is InjectorActivity) {
        // Fail closed off-main before canEnter can marshal and wait for the main thread.
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        if (!PluginHost.canEnter(this)) return false
    }
    val decor = window.peekDecorView() ?: return false
    return sessionWindowAllowsStart(
        state = (this as? LifecycleOwner)?.lifecycle?.currentState,
        closing = isFinishing || isDestroyed,
        attached = decor.isAttachedToWindow, shown = decor.isShown, windowVisibility = decor.windowVisibility,
        requireResumed = requireResumed, focused = requireResumed && hasWindowFocus(),
        multiWindow = requireResumed && isInMultiWindowMode,
    )
}

/** A fresh explicit ON re-admits the stored identity before invoking the qualified handler.
 * In particular submit(existingUnknownKey) is not a continuation: it returns the original receipt.
 * This table has no update/delete/settlement operation and never touches original receipts. */
internal class LocalMiuiOrderedEnableJournal(private val db: SQLiteDatabase) {
    init {
        db.execSQL("""CREATE TABLE IF NOT EXISTS local_miui_ordered_enable (
            id TEXT PRIMARY KEY NOT NULL, transaction_id TEXT UNIQUE NOT NULL, body TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS local_miui_ordered_children (
            parent_id TEXT PRIMARY KEY NOT NULL, child_id TEXT UNIQUE NOT NULL, body TEXT NOT NULL)""")
    }

    fun read(): LocalMiuiOrderedEnableReservation? = db.rawQuery(
        "SELECT transaction_id,body FROM local_miui_ordered_enable WHERE id=?", arrayOf(MIUI_RETENTION_ID)
    ).use { rows ->
        if (!rows.moveToFirst()) null else LocalMiuiOrderedEnableReservation.parse(
            org.json.JSONObject(rows.getString(1))).also {
            check(it.transactionId == rows.getString(0)) { "Ordered Enable identity differs from its durable index." }
        }
    }

    /** Commit before returning an identity that could reach a worker. Lost replies reuse it.
     * A different artifact/generation/boot/evidence cannot replace an unresolved lineage. */
    fun reserve(binding: LocalMiuiOrderedEnableBinding,
                newTransactionId: () -> String): LocalMiuiOrderedEnableReservation {
        // Nested callers could dispatch before their outer transaction commits.
        check(!db.inTransaction()) { "Ordered Enable reservation requires its own committed transaction." }
        db.beginTransaction()
        val result: LocalMiuiOrderedEnableReservation
        try {
            result = read()?.also {
                check(it.binding == binding) { "A different ordered Enable already owns this lineage." }
            } ?: LocalMiuiOrderedEnableReservation(binding, newTransactionId()).also {
                db.insertOrThrow("local_miui_ordered_enable", null, ContentValues().apply {
                    put("id", MIUI_RETENTION_ID); put("transaction_id", it.transactionId)
                    put("body", it.toJson().toString())
                })
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return result
    }

    fun child(parent: LocalMiuiOrderedEnableReservation): LocalMiuiOrderedContinuation? = db.rawQuery(
        "SELECT child_id,body FROM local_miui_ordered_children WHERE parent_id=?", arrayOf(parent.transactionId)
    ).use { rows -> if (!rows.moveToFirst()) null else LocalMiuiOrderedContinuation.parse(
        org.json.JSONObject(rows.getString(1))).also {
        check(it.parentId == parent.transactionId && it.child.transactionId == rows.getString(0) && it.child.binding == parent.binding)
    } }

    fun lineage(root: LocalMiuiOrderedEnableReservation): List<LocalMiuiOrderedEnableReservation> = buildList {
        val seen = mutableSetOf<String>()
        var current = root
        while (true) {
            check(seen.add(current.transactionId)) { "Ordered Enable lineage cycle." }
            add(current)
            current = child(current)?.child ?: break
        }
    }

    fun reserveChild(parent: LocalMiuiOrderedEnableReservation, disposition: LocalMiuiRetiredDisposition,
                     newTransactionId: () -> String): LocalMiuiOrderedContinuation {
        check(!db.inTransaction())
        db.beginTransaction()
        val result: LocalMiuiOrderedContinuation
        try {
            val root = requireNotNull(read())
            check(parent in lineage(root)) { "Parent does not belong to the admitted lineage." }
            result = child(parent)?.also { check(it.disposition == disposition) { "Retired phase already chosen." } }
                ?: LocalMiuiOrderedContinuation(parent.transactionId,
                    LocalMiuiOrderedEnableReservation(parent.binding, newTransactionId()), disposition).also {
                    check(it.child.transactionId !in lineage(root).map { member -> member.transactionId })
                    db.insertOrThrow("local_miui_ordered_children", null, ContentValues().apply {
                        put("parent_id", parent.transactionId); put("child_id", it.child.transactionId)
                        put("body", it.toJson().toString())
                    })
                }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return result
    }
}

private class PluginJournal(context: Context) : SQLiteOpenHelper(context, "plugin-receipts.db", null, 4) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE receipts (key TEXT UNIQUE NOT NULL, id TEXT NOT NULL, event TEXT NOT NULL, status TEXT NOT NULL, message TEXT NOT NULL, log TEXT NOT NULL DEFAULT '', generation TEXT, boot INTEGER, revision INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX plugin_receipts ON receipts(id)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        check(new == 4 && old in 1..3)
        if (old == 1) db.execSQL("ALTER TABLE receipts ADD COLUMN log TEXT NOT NULL DEFAULT ''")
        if (old <= 2) {
            db.execSQL("ALTER TABLE receipts ADD COLUMN generation TEXT")
            db.execSQL("ALTER TABLE receipts ADD COLUMN boot INTEGER")
        }
        db.execSQL("ALTER TABLE receipts ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE receipts SET revision=rowid")
    }
    override fun onOpen(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS live_updates (id TEXT PRIMARY KEY, token TEXT UNIQUE NOT NULL,
            old_generation TEXT NOT NULL, new_generation TEXT NOT NULL, state TEXT NOT NULL, approval TEXT NOT NULL,
            old_pin TEXT NOT NULL, new_pin TEXT NOT NULL)""")
        db.execSQL("CREATE TABLE IF NOT EXISTS configure_dispatch (key TEXT PRIMARY KEY, owner TEXT, accepted TEXT, superseded_by TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS verified_session_receipts (key TEXT PRIMARY KEY, verification TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS local_miui_recoveries (id TEXT PRIMARY KEY, key TEXT UNIQUE NOT NULL, body TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS local_miui_code_publications (id TEXT PRIMARY KEY, key TEXT UNIQUE NOT NULL, body TEXT NOT NULL, published INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS local_miui_ordered_attempts (attempt_id TEXT PRIMARY KEY, key TEXT NOT NULL, transaction_id TEXT NOT NULL, generation TEXT NOT NULL, permit TEXT NOT NULL, applied INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS local_miui_ordered_verifications (key TEXT PRIMARY KEY, transaction_id TEXT NOT NULL, generation TEXT NOT NULL)")
        PLUGIN_INCIDENT_SCHEMA.forEach(db::execSQL)
        SessionLossDiagnostics.createStore(db)
        db.execSQL("UPDATE receipts SET status='unknown', message='Process ended before completion was recorded', revision=(SELECT COALESCE(MAX(revision),0)+1 FROM receipts) WHERE status='running'")
    }
}

class PluginRuntime internal constructor(context: Context,
    private val codeOnlyPackages: List<ReviewedLocalMiuiPackage>,
    private val codeRepairIo: LocalMiuiCodeRepairIo?) {
    constructor(context: Context) : this(context, REVIEWED_LOCAL_MIUI_CODE_ONLY_PACKAGES, null)
    private val app = context.applicationContext
    private val store = PluginStore(app)
    private val sessionRecords = app.getSharedPreferences("plugin-session-owners", Context.MODE_PRIVATE)
    private val approvals = app.getSharedPreferences("plugin-execution-approval", Context.MODE_PRIVATE)
    private fun codeRepairRootReady() = codeRepairIo?.rootReady() ?: CapabilityAccess.existingRootReady(app)
    private fun collectCodeRepair(builder: ProcessBuilder, stderr: File? = null,
                                  start: (ProcessBuilder) -> Process): PluginOutput =
        codeRepairIo?.collect(builder, stderr, start) ?: localMiuiCollectEof(builder, stderr, start)

    internal fun remove(id: String, expectedGeneration: String? = null) = synchronized(lock) {
        store.removeChecked(id, expectedGeneration) { plugin ->
            db.rawQuery(BLOCK_CONTROLLER_REMOVAL, arrayOf(id, plugin.installationId)).use { !it.moveToFirst() }
        }
    }

    /** Publication only: callers stage and verify the complete package before entering this lock. */
    internal fun replaceInstallation(id: String, expectedInstallationId: String,
        presentationOnly: Boolean = false, packageChangesOnly: Boolean = false,
        publish: () -> InstalledPlugin): InstalledPlugin = synchronized(lock) {
        store.claimRun(id).use {
            checkReplacement(id, expectedInstallationId, presentationOnly, packageChangesOnly)
            publish().also { replacement ->
                check(replacement.manifest.id == id && replacement.enabled == presentationOnly)
                events.emit(snapshot(id), request = null)
            }
        }
    }

    internal fun checkReplacement(id: String, expectedInstallationId: String,
        presentationOnly: Boolean = false, packageChangesOnly: Boolean = false): Unit = synchronized(lock) {
        require(!packageChangesOnly || presentationOnly)
        val plugin = checkReplacementState(id, expectedInstallationId, preserveEffects = presentationOnly)
        if (presentationOnly) checkEnabledPresentationTarget(plugin, packageChangesOnly)
        else check(!plugin.enabled) { "Disable the plugin before replacing it." }
    }

    private fun checkLiveReplacement(generation: String, candidate: InstalledPlugin): InstalledPlugin = synchronized(lock) {
        val old = checkReplacementState(candidate.manifest.id, generation, preserveEffects = true)
        requireLiveUpdate(old, candidate)
        check(isApproved(old)) { "Previous installation has no execution approval." }
        old
    }

    /** Called under the runtime lock for all replacement modes. */
    private fun checkReplacementState(id: String, expectedInstallationId: String, preserveEffects: Boolean,
                                      reviewedKeys: Set<String> = emptySet(), recoveryKey: String? = null,
                                      codePublicationKey: String? = null): InstalledPlugin {
        check(pendingCodePublicationKey(id).let { it == null || it == codePublicationKey }) {
            "Inspect the pending local code publication before changing this plugin."
        }
        check(localMiuiRecoveryKey(id).let { it == null || it == recoveryKey }) {
            "Inspect the pending local MIUI recovery before replacing this plugin."
        }
        check(pendingUpdate(id) == null) { "Inspect the pending live update before replacing this plugin." }
        val plugin = requireNotNull(store.get(id)) { "This plugin is no longer installed." }
        check(plugin.installationId == expectedInstallationId) { "Installation changed since review. Reopen the catalog entry." }
        check(sessions[id] == null) { "Wait for the plugin session to stop and restore." }
        check(!sessionRecords.contains(id)) { "Session restoration is unconfirmed. Inspect Logs before replacing it." }
        check(ScreenAwakeCapability.snapshot(plugin.installationId)?.active != true) { "Stop the active plugin session before replacing it." }
        // Check the whole plugin history: a stale generation's pending/unknown request is not evidence of restoration.
        val receipts = admissionHistory(id).filter { it.key !in reviewedKeys }
        // Enabled replacements preserve side effects and still require the in-flight and unknown gates.
        replacementReceiptBlock(receipts, preserveEffects || plugin.manifest.session != null || plugin.manifest.runtime == "native",
            plugin.manifest.hooks.disable != null)?.let {
            throw IllegalStateException(it)
        }
        return plugin
    }

    private fun pendingUpdate(id: String): LivePluginUpdate? = db.rawQuery(
        "SELECT token,id,old_generation,new_generation,state,approval,old_pin,new_pin FROM live_updates WHERE id=?", arrayOf(id)
    ).use { r ->
        if (!r.moveToFirst()) null else LivePluginUpdate(r.getString(0), r.getString(1), r.getString(2), r.getString(3),
            r.getString(4), r.getString(5), GithubReleasePin.parse(org.json.JSONObject(r.getString(6))),
            GithubReleasePin.parse(org.json.JSONObject(r.getString(7))))
    }

    private fun localMiuiInterval(plugin: InstalledPlugin, key: String): InstalledPlugin? =
        confirmLocalMiuiSchedule(plugin, key, { PluginJobService.hasLocalMiuiInterval(app, plugin) }) {
            check(automaticRefreshEligible(plugin, key)) { "Local MIUI refresh is currently blocked." }
            PluginJobService.interval(app, plugin)
        }

    internal fun <T : Any> repairPublishedLocalMiui(key: String, control: CatalogReplacementControl,
                                                    settle: (InstalledPlugin) -> T): T? =
        store.claimRun(MIUI_RETENTION_ID).use {
            val code = synchronized(lock) { localMiuiCodePublication(key) }
            if (code != null) {
                val published = finishLocalMiuiCodePublication(code, key, control)
                return@use control.authorized { settle(published) }
            }
            val recovery = synchronized(lock) { localMiuiRecovery(key) }
            if (recovery != null) {
                val published = finishLocalMiuiRecovery(recovery, key, control)
                return@use control.authorized {
                    synchronized(lock) {
                        store.confirmLocalDurability(published)
                        check(localMiuiInterval(published, key) != null)
                        settle(published)
                    }
                }
            }
            control.authorized {
                synchronized(lock) {
                    val current = store.get(MIUI_RETENTION_ID)
                    if (current == null || !current.requestedOn || !isApproved(current) ||
                        !current.isReviewedLocalMiui() || current.localProvenance?.requestKey != key) return@synchronized null
                    // A readable rename may have survived a failed index sync in this process.
                    store.confirmLocalDurability(current)
                    localMiuiInterval(current, key)?.let(settle)
                }
            }
        }

    internal fun replaceLocalMiui(request: LocalMiuiHandoff, key: String,
                                  control: CatalogReplacementControl): InstalledPlugin {
        if (request.codeOnly != null) return publishLocalMiuiCodeOnly(request, key, control)
        if (request.pendingRecovery != null) return recoverLocalMiui(request, key, control)
        val id = MIUI_RETENTION_ID
        val provenance = LocalPackageProvenance(request.sha256, request.sourceCommit, request.installationId,
            request.predecessorSha256, key, request.bootId, request.journalSha256)
        fun predecessor(): InstalledPlugin = synchronized(lock) {
            val old = checkReplacementState(id, request.installationId, preserveEffects = true)
            check(old.requestedOn && isApproved(old) && old.matchesLocalMiuiPredecessor(request.predecessorSha256) &&
                PluginRecovery.get(app, old.installationId) == null) {
                "The approved MIUI predecessor changed since review."
            }
            check(!db.rawQuery(PACKAGE_REFRESH_UNRESTORED, arrayOf(id, old.installationId)).use { it.moveToFirst() }) {
                "Verify the unresolved refresh before replacing MIUI."
            }
            old
        }
        return store.claimRun(id).use {
            val old = control.authorized { predecessor() }
            check(CapabilityAccess.existingRootReady(app)) { "Previously authorized root is unavailable." }
            store.stageLocalMiui(request, provenance) { candidate, retain ->
                check(candidate.manifest.liveUpdate?.fromSha256 == request.predecessorSha256 &&
                    candidate.manifest.copy(liveUpdate = old.manifest.liveUpdate) == old.manifest &&
                    candidate.manifest.liveUpdate?.inspect == old.manifest.liveUpdate?.inspect) {
                    "Reviewed code handoff changed the installed manifest contract."
                }
                val boot = PluginJobService.bootCount(app)
                fun inspect(plugin: InstalledPlugin) {
                    val challenge = java.util.UUID.randomUUID().toString()
                    val output = control.inspect(PluginProcess.localMiuiInspection(plugin, request.bootId, challenge))
                    check(miuiActiveJournal(output, challenge, request.bootId) == request.journalSha256) {
                        "The current boot and reviewed ACTIVE journal could not be verified."
                    }
                }
                inspect(old)
                val archive = File.createTempFile("miui-handoff-", ".zip", app.cacheDir)
                try {
                    archive.writeBytes(request.bytes)
                    val script = PluginProcess.stageOnlyScript(candidate.installationId, old.stateDirectory.name)
                    val stage = ProcessBuilder("su", "-c", script).redirectInput(archive)
                    check(control.inspect(stage).code == 0) { "Could not stage the reviewed MIUI code." }
                } finally { archive.delete() }

                inspect(candidate)
                control.authorized {
                    synchronized(lock) {
                        check(predecessor() == old && PluginJobService.bootCount(app) == boot) {
                            "Installation or boot changed during inspection."
                        }
                        control.committing {
                            store.publishLocalMiui(old, candidate).also {
                                retain()
                                check(localMiuiInterval(it, key) != null) {
                                    "Published generation interval remains unconfirmed."
                                }
                                notifyStateChanged(id)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun pendingCodePublicationKey(id: String): String? = db.rawQuery(
        "SELECT key FROM local_miui_code_publications WHERE id=? AND published=0", arrayOf(id)
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun localMiuiCodePublication(key: String): LocalMiuiCodePublication? = db.rawQuery(
        "SELECT body FROM local_miui_code_publications WHERE key=?", arrayOf(key)
    ).use { if (it.moveToFirst()) LocalMiuiCodePublication.parse(org.json.JSONObject(it.getString(0))) else null }

    private fun codePublicationForGeneration(generation: String): LocalMiuiCodePublication? = db.rawQuery(
        "SELECT body FROM local_miui_code_publications WHERE id=? AND published=1", arrayOf(MIUI_RETENTION_ID)
    ).use { rows -> if (!rows.moveToFirst()) null else
        LocalMiuiCodePublication.parse(org.json.JSONObject(rows.getString(0))).takeIf { it.binding.generation == generation } }

    /** Canonical raw row digest includes log, boot and revision, not the display summary. */
    private fun requireCodePredecessorReceipt(binding: LocalMiuiOrderedEnableBinding) {
        db.rawQuery("SELECT key,id,event,status,message,log,generation,boot,revision FROM receipts WHERE key=?",
            arrayOf(binding.predecessorKey)).use { rows ->
            check(rows.moveToFirst() && rows.getString(1) == MIUI_RETENTION_ID && rows.getString(2) == "enable" &&
                rows.getString(3) in setOf("unknown", "fail") && rows.getString(6) == binding.predecessorGeneration)
            val values = org.json.JSONArray()
            for (i in 0..8) values.put(if (rows.isNull(i)) org.json.JSONObject.NULL else
                if (i in 7..8) rows.getLong(i) else rows.getString(i))
            check(localMiuiDigest(values.toString().toByteArray(Charsets.UTF_8)) == binding.predecessorReceiptSha256) {
                "Original pending Enable receipt changed."
            }
        }
    }

    private fun requireCodeArtifact(plugin: InstalledPlugin, record: LocalMiuiCodePublication): ReviewedLocalMiuiPackage {
        val pin = requireNotNull(codeOnlyPackages.singleOrNull {
            it.sha256 == record.provenance.sha256 && it.sourceCommit == record.provenance.sourceCommit &&
                it.predecessorSha256 == BUDGET_MIUI_ZIP_SHA256
        }) { "No qualified local pending-Enable code artifact." }
        check(plugin.installationId == record.binding.generation && plugin.localProvenance == record.provenance &&
            plugin.stateDirectory.name == record.binding.state && plugin.approvalId == record.binding.approval &&
            plugin.sourcePin == null && isApproved(plugin))
        check(localMiuiDigest(File(plugin.directory, "hook.sh").readBytes()) == pin.hookSha256 &&
            localMiuiDigest(File(plugin.directory, "payload.sha256").readBytes()) == pin.payloadDigest)
        return pin
    }

    private fun publishLocalMiuiCodeOnly(request: LocalMiuiHandoff, key: String,
                                       control: CatalogReplacementControl): InstalledPlugin = store.claimRun(MIUI_RETENTION_ID).use {
        val evidence = requireNotNull(request.codeOnly)
        check(request.pendingRecovery == null && codeOnlyPackages.any {
            it.sha256 == request.sha256 && it.sourceCommit == request.sourceCommit &&
                it.predecessorSha256 == request.predecessorSha256 && it.size == request.bytes.size
        }) { "No qualified code-only artifact." }
        val old = control.authorized { synchronized(lock) {
            check(db.rawQuery("SELECT 1 FROM local_miui_code_publications WHERE id=?", arrayOf(MIUI_RETENTION_ID)).use { !it.moveToFirst() })
            val current = checkReplacementState(MIUI_RETENTION_ID, request.installationId, true, setOf(evidence.predecessorKey))
            check(current.enabled && current.refreshSuppressed && current.sourcePin == null && isApproved(current) &&
                current.localProvenance?.sha256 == BUDGET_MIUI_ZIP_SHA256 && request.predecessorSha256 == BUDGET_MIUI_ZIP_SHA256 &&
                current.stateDirectory.name == evidence.state && current.approvalId == evidence.approval &&
                PluginRecovery.get(app, current.installationId) == null)
            current
        } }
        val provenance = LocalPackageProvenance(request.sha256, request.sourceCommit, request.installationId,
            request.predecessorSha256, key, request.bootId, request.journalSha256)
        store.stageLocalMiui(request, provenance) { candidate, retain ->
            val binding = LocalMiuiOrderedEnableBinding(candidate.installationId, evidence.state, evidence.approval,
                request.sha256, request.bootId, old.installationId, evidence.predecessorKey, evidence.receiptSha256,
                request.journalSha256, evidence.migrationSha256)
            val record = LocalMiuiCodePublication(requireNotNull(old.localProvenance), provenance, binding)
            control.authorized { synchronized(lock) {
                requireCodePredecessorReceipt(binding)
                check(candidate.manifest.liveUpdate?.fromSha256 == BUDGET_MIUI_ZIP_SHA256 &&
                    candidate.manifest.copy(liveUpdate = old.manifest.liveUpdate) == old.manifest &&
                    candidate.manifest.liveUpdate?.inspect == old.manifest.liveUpdate?.inspect)
                requireCodeArtifact(candidate, record)
                check(store.get(MIUI_RETENTION_ID) == old)
                control.committing {
                    retain() // A lost SQLite commit acknowledgement must not erase its candidate.
                    db.execSQL("PRAGMA synchronous=FULL")
                    db.insertOrThrow("local_miui_code_publications", null, ContentValues().apply {
                        put("id", MIUI_RETENTION_ID); put("key", key); put("body", record.toJson().toString()); put("published", 0)
                    })
                }
            } }
            finishLocalMiuiCodePublication(record, key, control)
        }
    }

    /** Lost publication replies may finish the same reservation; never configure, enable or schedule. */
    private fun finishLocalMiuiCodePublication(record: LocalMiuiCodePublication, key: String,
                                              control: CatalogReplacementControl): InstalledPlugin {
        var alreadyPublished = false
        val candidate = control.authorized { synchronized(lock) {
            check(localMiuiCodePublication(key) == record && record.provenance.requestKey == key)
            val current = requireNotNull(store.get(MIUI_RETENTION_ID))
            val published = db.rawQuery("SELECT published FROM local_miui_code_publications WHERE key=?", arrayOf(key))
                .use { it.moveToFirst() && it.getInt(0) == 1 }
            if (published) {
                requireCodeArtifact(current, record)
                store.confirmLocalDurability(current)
                alreadyPublished = true
                return@synchronized current
            }
            requireCodePredecessorReceipt(record.binding)
            checkReplacementState(MIUI_RETENTION_ID, current.installationId, true,
                setOf(record.binding.predecessorKey), codePublicationKey = key)
            store.localMiuiCodeObjects(record).second.also { requireCodeArtifact(it, record) }
        } }
        if (alreadyPublished) return candidate
        check(codeRepairRootReady()) { "Previously authorized root is unavailable." }
        val archive = File.createTempFile("miui-code-only-", ".zip", app.cacheDir)
        try {
            PluginProcess.archive(candidate.directory, archive)
            val stage = ProcessBuilder("su", "-c", PluginProcess.stageOnlyScript(candidate.installationId,
                candidate.stateDirectory.name)).redirectInput(archive)
            check(collectCodeRepair(stage) { builder -> control.authorized { builder.start() } }.code == 0)
        } finally { archive.delete() }
        val challenge = java.util.UUID.randomUUID().toString()
        val pin = requireCodeArtifact(candidate, record)
        val inspect = ProcessBuilder("su", "-c", localMiuiPassiveScript(candidate, pin, challenge))
        val output = collectCodeRepair(inspect) { builder -> control.authorized { builder.start() } }
        check(output.code == 0)
        val observed = LocalMiuiPendingEnableJournal.parse(output.text, challenge, record.binding.boot, candidate.installationId)
        check(observed.journalSha256 == record.binding.journalSha256 && observed.migrationSha256 == record.binding.migrationSha256)
        return control.authorized { synchronized(lock) {
            requireCodePredecessorReceipt(record.binding)
            val current = requireNotNull(store.get(MIUI_RETENTION_ID))
            checkReplacementState(MIUI_RETENTION_ID, current.installationId, true,
                setOf(record.binding.predecessorKey), codePublicationKey = key)
            requireCodeArtifact(candidate, record)
            control.committing {
                val result = if (current.installationId == record.binding.predecessorGeneration)
                    store.publishLocalMiuiCodeOnly(record) else store.localMiuiCodeObjects(record).second
                store.confirmLocalDurability(result)
                check(db.update("local_miui_code_publications", ContentValues().apply { put("published", 1) },
                    "key=?", arrayOf(key)) == 1)
                notifyStateChanged(MIUI_RETENTION_ID)
                result
            }
        } }
    }

    private fun localMiuiRecoveryKey(id: String): String? =
        db.rawQuery("SELECT key FROM local_miui_recoveries WHERE id=?", arrayOf(id)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun localMiuiRecovery(key: String): LocalMiuiRecoveryRecord? =
        db.rawQuery("SELECT body FROM local_miui_recoveries WHERE key=?", arrayOf(key)).use {
            if (it.moveToFirst()) LocalMiuiRecoveryRecord.parse(org.json.JSONObject(it.getString(0))) else null
        }

    private fun localMiuiFailures(generation: String, ownKey: String): List<LocalMiuiRecoveryReceipt> =
        db.rawQuery("SELECT r.key,r.revision,r.event,r.status,r.message FROM receipts r " +
            "WHERE r.key IN (SELECT key FROM ($PACKAGE_REFRESH_UNRESTORED)) AND r.key<>?3",
            arrayOf(MIUI_RETENTION_ID, generation, ownKey)).use { rows ->
            buildList {
                while (rows.moveToNext()) add(LocalMiuiRecoveryReceipt(rows.getString(0), rows.getLong(1),
                    rows.getString(2), rows.getString(3), rows.getString(4)))
            }
        }

    private fun requireLocalMiuiRecovery(record: LocalMiuiRecoveryRecord, key: String): Pair<InstalledPlugin, InstalledPlugin> {
        check(localMiuiRecoveryKey(MIUI_RETENTION_ID) == key && localMiuiRecovery(key) == record)
        val objects = store.localRecoveryObjects(record)
        val current = requireNotNull(store.get(MIUI_RETENTION_ID))
        check(current.requestedOn && isApproved(current) && PluginRecovery.get(app, current.installationId) == null)
        check(localMiuiFailures(record.before, key).sortedBy { it.revision } == record.failures.sortedBy { it.revision }) {
            "Reviewed MIUI receipt evidence changed."
        }
        val own = requireNotNull(status(key))
        check(own.id == MIUI_RETENTION_ID && own.event == "enable" && own.status in setOf("running", "unknown"))
        checkReplacementState(MIUI_RETENTION_ID, current.installationId, true,
            (record.failures.map { it.key } + key).toSet(), key)
        return objects
    }

    private fun recoverLocalMiui(request: LocalMiuiHandoff, key: String,
                                 control: CatalogReplacementControl): InstalledPlugin = store.claimRun(MIUI_RETENTION_ID).use {
        val pending = requireNotNull(request.pendingRecovery)
        val (old, failures) = control.authorized {
            synchronized(lock) {
                check(localMiuiRecoveryKey(MIUI_RETENTION_ID) == null)
                val failures = localMiuiFailures(request.installationId, key)
                val reviewed = checkNotNull(pending.reviewedKeys(failures, request.installationId)) {
                    "Review the exact failed package refresh and normally exited unknown recovery Enable."
                }
                val current = checkReplacementState(MIUI_RETENTION_ID, request.installationId, true, reviewed.toSet())
                val pin = current.sourcePin
                check(current.requestedOn && isApproved(current) && pin != null &&
                    pin.repository.equals(PluginCatalog.DEFAULT_CATALOG.url, true) &&
                    pin.manifestPath == "plugins/$MIUI_RETENTION_ID/plugin.json" &&
                    pin.sha256 == request.predecessorSha256 &&
                    PluginRecovery.get(app, current.installationId) == null)
                current to failures
            }
        }
        check(CapabilityAccess.existingRootReady(app)) { "Previously authorized root is unavailable." }
        val provenance = LocalPackageProvenance(request.sha256, request.sourceCommit, request.installationId,
            request.predecessorSha256, key, request.bootId, request.journalSha256)
        store.stageLocalMiui(request, provenance) { candidate, retain ->
            check(candidate.manifest.liveUpdate?.fromSha256 == request.predecessorSha256 &&
                candidate.manifest.copy(liveUpdate = old.manifest.liveUpdate) == old.manifest &&
                candidate.manifest.liveUpdate?.inspect == old.manifest.liveUpdate?.inspect)
            val archive = File.createTempFile("miui-recovery-", ".zip", app.cacheDir)
            try {
                archive.writeBytes(request.bytes)
                val stage = ProcessBuilder("su", "-c",
                    PluginProcess.stageOnlyScript(candidate.installationId, old.stateDirectory.name)).redirectInput(archive)
                check(control.inspect(stage).code == 0) { "Could not stage the reviewed recovery payload." }
            } finally { archive.delete() }
            val record = LocalMiuiRecoveryRecord(old.installationId, candidate.installationId, old.stateDirectory.name,
                old.approvalId, requireNotNull(old.sourcePin), provenance, failures)
            control.authorized {
                synchronized(lock) {
                    check(localMiuiFailures(old.installationId, key).sortedBy { it.revision } == failures.sortedBy { it.revision })
                    check(checkReplacementState(MIUI_RETENTION_ID, old.installationId, true,
                        failures.map { it.key }.toSet()) == old && isApproved(old))
                    control.committing {
                        // Retain before a commit whose acknowledgement may be lost.
                        retain()
                        // SQLite's FULL synchronous commit is the durable no-replay boundary.
                        db.execSQL("PRAGMA synchronous=FULL")
                        db.beginTransaction()
                        try {
                            db.insertOrThrow("local_miui_recoveries", null, ContentValues().apply {
                                put("id", MIUI_RETENTION_ID); put("key", key); put("body", record.toJson().toString())
                            })
                            db.insertOrThrow("receipts", null, ContentValues().apply {
                                put("id", MIUI_RETENTION_ID); put("key", key); put("event", "enable")
                                put("status", "running"); put("message", "Recovering MIUI with reviewed local code")
                                put("generation", old.installationId); put("revision", nextRevision())
                            })
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                    }
                }
            }
            var log = ""
            try {
                val guarded = MiuiRefreshRecovery(candidate.installationId, request.sha256,
                    pending.failedReceiptRevision, request.bootId, request.journalSha256)
                val output = PluginProcess.miuiRefresh(candidate, guarded, launch = { builder ->
                    control.authorized {
                        synchronized(lock) { requireLocalMiuiRecovery(record, key) }
                        PluginProcess.start(builder)
                    }
                }, pendingInspectorApk = File(app.applicationInfo.sourceDir))
                log = output.text
                check(output.code == 0) { "Reviewed MIUI recovery exited with code ${output.code}. Inspect its current journal." }
                finishLocalMiuiRecovery(record, key, control, log)
            } catch (failure: Exception) {
                if (failure is PluginUnknown && failure.partial.isNotEmpty())
                    log += PluginOutput(-1, failure.partial).text
                synchronized(lock) {
                    val own = status(key)
                    if (own?.status == "running") complete(own, "unknown",
                        failure.message ?: "Local MIUI recovery is unconfirmed.", log)
                }
                throw failure
            }
        }
    }

    /** An existing reservation is inspection-only even if its original launch never happened. */
    private fun finishLocalMiuiRecovery(record: LocalMiuiRecoveryRecord, key: String,
                                        control: CatalogReplacementControl, log: String = ""): InstalledPlugin {
        val (old, candidate) = synchronized(lock) { requireLocalMiuiRecovery(record, key) }
        check(CapabilityAccess.existingRootReady(app)) { "Previously authorized root is unavailable." }
        val challenge = java.util.UUID.randomUUID().toString()
        val proof = control.inspect(PluginProcess.localMiuiInspection(candidate, record.provenance.bootId, challenge))
        val active = miuiActiveJournal(proof, challenge, record.provenance.bootId)
        check(active != null && active != record.provenance.journalSha256) {
            "Reviewed local recovery has no verified settled ACTIVE result."
        }
        return control.authorized {
            synchronized(lock) {
                requireLocalMiuiRecovery(record, key)
                control.committing {
                    val current = requireNotNull(store.get(MIUI_RETENTION_ID))
                    val published = if (current.installationId == old.installationId)
                        store.publishLocalMiui(old, candidate) else current
                    store.confirmLocalDurability(published)
                    check(localMiuiInterval(published, key) != null) { "Published interval remains unconfirmed." }
                    val own = requireNotNull(status(key))
                    val priorLog = if (log.isNotEmpty()) log else
                        db.rawQuery("SELECT log FROM receipts WHERE key=?", arrayOf(key)).use {
                            if (it.moveToFirst()) it.getString(0) else ""
                        }
                    complete(own, "success", MIUI_REFRESH_VERIFIED, priorLog + proof.text,
                        verifiedRefresh = record.failures.map { it.key }, settledLocalRecovery = true)
                    notifyStateChanged(MIUI_RETENTION_ID)
                    published
                }
            }
        }
    }

    internal fun replaceLive(generation: String, candidate: InstalledPlugin, retain: () -> Unit,
                             control: CatalogReplacementControl? = null): InstalledPlugin {
        val id = candidate.manifest.id
        control?.authorized { Unit }
        store.claimRun(id).use {
            val old = checkLiveReplacement(generation, candidate)
            check(CapabilityAccess.pluginRootReady(app)) { "Previously authorized root is unavailable." }
            val update = LivePluginUpdate(java.util.UUID.randomUUID().toString(), id, generation, candidate.installationId,
                old.stateDirectory.name, old.approvalId, requireNotNull(old.sourcePin), requireNotNull(candidate.sourcePin))
            val archive = File.createTempFile("live-update-", ".zip", app.cacheDir)
            try {
                PluginProcess.archive(candidate.directory, archive)
                check(PluginProcess.stageOnly(archive, update.after, update.state) { false }.code == 0) { "Update staging failed." }
            } finally { archive.delete() }
            if (old.refreshSuppressed) {
                requireRepairHandoff(old, candidate)
                return replaceStoppedCode(update, old, candidate, retain, control)
            }
            check(liveUpdateProof(inspectReplacement(candidate, update.token, control), update.token) == "PREVIOUS") {
                "Could not verify the previous applied state."
            }
            val reserve = { synchronized(lock) {
                requireLiveConfigureIntent(checkLiveReplacement(generation, candidate))
                control?.committing { Unit }
                db.beginTransaction()
                try {
                    db.execSQL("INSERT INTO live_updates(id,token,old_generation,new_generation,state,approval,old_pin,new_pin) VALUES(?,?,?,?,?,?,?,?)",
                        arrayOf(id, update.token, generation, update.after, update.state, update.approval,
                            update.oldPin.toJson().toString(), update.newPin.toJson().toString()))
                    db.execSQL("INSERT INTO receipts(key,id,event,status,message,generation,revision) VALUES(?,?,'update','running','Applying reviewed update',?,?)",
                        arrayOf<Any>(update.key, id, generation, nextRevision()))
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                retain()
                notifyStateChanged(id)
            } }
            if (control == null) reserve() else control.authorized(reserve)
            // The durable reservation precedes the only mutating dispatch. Recovery only inspects.
            val configured = runCatching {
                val permit = dispatchPermit(update)
                check(permit.createNewFile()) { "Update dispatch permit already exists." }
                PluginProcess.liveUpdate(candidate, update.token, inspect = false, permit = permit)
            }
            val receipt = settleLiveUpdate(update, configured.getOrNull()?.text ?: configured.exceptionOrNull()?.message.orEmpty())
            if (receipt.status == "fail") throw CatalogReplacementNotApplied(receipt.message)
            check(receipt.status == "success") { receipt.message }
            return requireNotNull(store.get(id))
        }
    }

    /** Caller holds the installation claim. This branch never dispatches Configure or a repair. */
    private fun replaceStoppedCode(update: LivePluginUpdate, old: InstalledPlugin,
                                   candidate: InstalledPlugin, retain: () -> Unit,
                                   control: CatalogReplacementControl? = null): InstalledPlugin {
        val boot = PluginJobService.bootCount(app)
        val origin = store.repairOrigin(old, boot)
        val failedDisable = db.rawQuery(FAILED_REPAIR_DISABLE,
            arrayOf(update.id, update.before, origin?.generation.orEmpty(), origin?.key.orEmpty())).use { rows ->
            check(rows.moveToFirst()) { "No failed controller Disable is available for a recovery handoff." }
            RepairDisable(rows.getString(0), rows.getString(1), boot)
        }
        val proof = inspectReplacement(candidate, update.token, control, repairHandoff = true)
        val publish = { synchronized(lock) {
            checkLiveReplacement(update.before, candidate)
            check(PluginJobService.bootCount(app) == boot) { "Boot changed during recovery review." }
            store.publishRepairPackage(update, proof, failedDisable) {
                control?.committing { Unit }
                // Evidence of the read-only check, even if local pointer publication subsequently fails.
                // No lifecycle receipt is changed and this record is never reused to authorize publication.
                db.insertOrThrow("receipts", null, ContentValues().apply {
                    put("key", "@repair-inspect/${update.token}"); put("id", update.id); put("event", "inspect-repair")
                    put("generation", update.before); put("boot", boot); put("revision", nextRevision())
                    put("status", "success"); put("message", "Recovery package inspection passed. Controller restoration is unconfirmed.")
                    put("log", "Disable ${failedDisable.key} of ${failedDisable.generation}; state ${update.state}; from ${update.before} ${update.oldPin.sha256}; reviewed ${update.after} ${update.newPin.sha256}")
                })
            }.also {
                retain()
                notifyStateChanged(update.id)
            }
        } }
        return if (control == null) publish() else control.authorized(publish)
    }

    private fun inspectReplacement(candidate: InstalledPlugin, token: String, control: CatalogReplacementControl?,
                                   repairHandoff: Boolean = false): PluginOutput {
        val script = PluginProcess.liveUpdateScript(candidate, token, inspect = true, permit = null)
        val command = if (repairHandoff) "export INJECTOR_RECOVERY_HANDOFF=1\n$script" else script
        val builder = ProcessBuilder("su", "-c", command).redirectInput(File("/dev/null"))
        return if (control == null) PluginProcess.finish(builder) else control.inspect(builder)
    }

    internal fun hasPendingLiveUpdate(id: String): Boolean = synchronized(lock) { pendingUpdate(id) != null }

    /** Call from a worker. A fresh readback may complete local publication after process death. */
    internal fun reconcileLiveUpdate(id: String): PluginReceipt? {
        val update = synchronized(lock) {
            pendingUpdate(id)?.takeIf { status(it.key)?.status == "unknown" }
        } ?: return null
        val claim = try { store.claimRun(id) } catch (_: PluginBusy) { return null }
        return claim.use {
            // A handoff that finished or was superseded while acquiring the claim is never inspected here.
            if (synchronized(lock) { pendingUpdate(id) } != update) return@use null
            settleLiveUpdate(update, "")
        }
    }

    private fun dispatchPermit(update: LivePluginUpdate) = File(app.cacheDir, "live-update-${update.token}.permit")

    private fun settleLiveUpdate(update: LivePluginUpdate, log: String): PluginReceipt {
        val request = requireNotNull(status(update.key))
        var retired: File? = null
        val result = try {
            // Close admission before inspecting. A delayed su child must take the same staged-file lock
            // and see its permit before configuring. An already-entered child holds the lock through exit.
            java.nio.file.Files.deleteIfExists(dispatchPermit(update).toPath())
            check(isApproved(requireNotNull(store.get(update.id)))) { "Installation approval changed." }
            val installed = resolveLiveUpdate(store, update, { PluginJobService.ensureInterval(app, it) }) { next ->
                check(CapabilityAccess.pluginRootReady(app)) { "Previously authorized root is unavailable." }
                PluginProcess.liveUpdate(next, update.token, inspect = true)
            }
            if (installed.installationId == update.before) {
                retired = File(installed.directory.parentFile, update.after)
                "fail" to "Previous applied configuration verified."
            } else {
                retired = File(installed.directory.parentFile, update.before)
                "success" to "Updated the enabled plugin."
            }
        } catch (e: Exception) { "unknown" to (e.message ?: "Live update outcome is unconfirmed.") }
        val receipt = complete(request, result.first, result.second, log.ifEmpty { log(request.key).orEmpty() })
        retired?.let { store.retireLiveObject(update.id, it) }
        return receipt
    }

    private fun isApproved(plugin: InstalledPlugin) = plugin.approvedBy(approvals.getString(plugin.manifest.id, null))

    fun approveInstallation(id: String, installationId: String) {
        // Reapproval must not block cancellation on the startup's already-held claim.
        if (store.get(id)?.let { it.installationId == installationId && isApproved(it) } == true) return
        store.claimRun(id).use {
            val plugin = requireNotNull(store.get(id))
            require(plugin.installationId == installationId) { "Installation changed since review" }
            check(approvals.edit().putString(id, plugin.approvalId).commit())
        }
    }
    private val db = synchronized(lock) {
        (journal ?: PluginJournal(app).also { journal = it }).writableDatabase
    }

    private fun requireCommand(key: String) = ControlRuntimeJobs.requireEffect(app, key)

    private fun requireWaitingCommand(receipt: PluginReceipt): Boolean = try {
        requireCommand(receipt.key)
        true
    } catch (revoked: SecurityException) {
        complete(receipt, "cancelled", "Original integration authorization is no longer available.")
        false
    }

    init {
        synchronized(lock) {
            if (!recovered) {
                // onOpen already marks interrupted running commands unknown. Only durable
                // waiting commands retain authorization; no current grant can revive old work.
                val states = db.rawQuery("SELECT key,status FROM receipts", null).use { rows ->
                    buildMap<String, String> { while (rows.moveToNext()) put(rows.getString(0), rows.getString(1)) }
                }
                ControlRuntimeJobs.reconcile(app, states)
                db.rawQuery("SELECT DISTINCT r.id FROM receipts r JOIN configure_dispatch d USING (key) WHERE d.accepted IS NOT NULL", null)
                    .use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
                    .forEach { id -> runCatching {
                        store.claimRun(id).use { store.get(id)?.let(::publishAcceptedSettings) }
                    } }
            }
            recoverSessions()
            if (nativeObservation == null) {
                nativeObservation = ScreenAwakeCapability.observe { event ->
                    if (!event.active) {
                        // The service emits under the recovery lock, before discarding the recorded lease.
                        val startKey = if (event.reason == "disabled") null
                            else PluginRecovery.get(app, event.installationId)
                                ?.takeIf { it.owner == event.sessionId }?.request
                        worker.execute { nativeEnded(event, startKey) }
                    }
                }
            }
            if (nativeFaultObservation == null) {
                nativeFaultObservation = ScreenAwakeCapability.observeCleanupFaults { fault ->
                    val startKey = PluginRecovery.get(app, fault.installationId)
                        ?.takeIf { it.owner == fault.sessionId }?.request
                    worker.execute { nativeCleanupUnconfirmed(fault, startKey) }
                }
            }
            store.list().filter { it.manifest.runtime == "native" }.forEach { installed(it.manifest.id) }
            if (!recovered) {
                db.rawQuery("SELECT * FROM receipts WHERE status='waiting'", null).use { rows ->
                    while (rows.moveToNext()) {
                        val receipt = rows.receipt()
                        val p = store.get(receipt.id)
                        if (p == null || p.directory.name != rows.getString(rows.getColumnIndexOrThrow("generation"))) {
                            complete(receipt, "cancelled", "Installation changed while waiting")
                        } else {
                            val retry = try { requireWaitingCommand(receipt) }
                            catch (unavailable: RuntimeException) {
                                // A single unavailable SDK ledger must not break runtime startup.
                                // The existing probe retries authorization in needsProbe before root
                                // inspection and again in probeResult before any command dispatch.
                                android.util.Log.w("PluginRuntime", "Waiting command authorization is unavailable", unavailable)
                                true
                            }
                            if (retry && !PluginJobService.hasProbe(app, receipt.key))
                                PluginJobService.probe(app, p, receipt, 0)
                        }
                    }
                }
                store.get(MIUI_RETENTION_ID)?.let { resumeDeferredInventory(it) }
                recovered = true
            }
        }
    }

    private fun nativeEnded(event: ScreenAwakeCapability.Event, startKey: String?): Unit = synchronized(lock) {
        val plugin = store.list().firstOrNull { it.installationId == event.installationId } ?: return@synchronized
        val id = plugin.manifest.id
        if (!expectedNativeSessionEnd(event.reason))
            recordNativeIncident(plugin,event.sessionId,startKey,event.reason)
        try {
            if (startKey != null && event.reason != "service_stopped") {
                // Wait for the start that recorded the lease, or an overlapping lifecycle request.
                // A rejected successor leaves this end as the latest confirmed lifecycle change.
                val blocker = when (status(startKey)?.status) {
                    "running", "waiting" -> startKey
                    "success" -> db.rawQuery(NATIVE_END_PENDING_SUCCESSOR, arrayOf(startKey, id)).use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                    else -> null
                }
                if (blocker != null) {
                    events.request(blocker) { receipt ->
                        if (receipt.status != "running" && receipt.status != "waiting") {
                            worker.execute { nativeEnded(event, startKey) }
                        }
                    }
                } else if (ScreenAwakeCapability.snapshot(event.installationId) == null) {
                    db.execSQL(INSERT_NATIVE_END, arrayOf("@session/${event.sessionId}/end", event.reason,
                        event.installationId, startKey, id))
                }
            }
        } finally {
            notifyStateChanged(id)
        }
    }

    private fun nativeCleanupUnconfirmed(fault: ScreenAwakeCapability.CleanupFault, startKey: String?) = synchronized(lock) {
        try {
            val plugin = store.list().firstOrNull { it.installationId == fault.installationId }
                ?: return@synchronized
            db.execSQL(INSERT_NATIVE_CLEANUP_INCIDENT, arrayOf<Any>(
                "@native/${fault.sessionId}/cleanup-unconfirmed", startKey?.let { status(it)?.revision } ?: 0L,
                plugin.manifest.id, plugin.installationId,
                "Screen-awake cleanup is unconfirmed. Use Stop to retry.",
                "Session owner: ${fault.sessionId}\nStart request: ${startKey ?: "unavailable"}\n" +
                    "Phase: ${fault.phase}\n" + android.util.Log.getStackTraceString(fault.failure).take(16_384),
                System.currentTimeMillis()))
            notifyStateChanged(plugin.manifest.id)
        } catch (failure: Exception) {
            // One write attempt per signal; diagnostic failure cannot terminate the owner or
            // create an operational unknown receipt that vetoes ordinary process recovery.
            android.util.Log.e("ScreenAwake", "Could not record cleanup diagnostic for ${fault.sessionId}", failure)
        }
    }

    // Independent diagnostic metadata must not alter receipt-based recovery/admission decisions.
    // One owner has at most one termination incident, even after repeated foreground reconciliation.
    private fun recordNativeIncident(plugin: InstalledPlugin, owner: String, startKey: String?, reason: String) {
        val revision = startKey?.let { status(it)?.revision } ?: 0L
        db.execSQL("""
            INSERT OR IGNORE INTO plugin_incidents
            (receipt_key,revision,plugin_id,generation,event,status,message,log,recorded_at)
            VALUES(?,?,?,?, 'session','fail',?,?,?)
        """, arrayOf<Any>("@native/$owner/termination",revision,plugin.manifest.id,plugin.installationId,
            "Screen-awake session ended unexpectedly: $reason.",
            "Session owner: $owner\nStart request: ${startKey ?: "unavailable"}\nReason: $reason",
            System.currentTimeMillis()))
        notifyStateChanged(plugin.manifest.id)
    }

    private fun message(summary: String, log: String) = if (log.isEmpty()) summary else "$summary\n$log"
    private fun Cursor.receipt() = PluginReceipt(getString(0), getString(1), getString(2), getString(3),
        message(getString(4), getString(5)), getLong(getColumnIndexOrThrow("revision")),
        getString(getColumnIndexOrThrow("generation")))
    internal fun incidents(): List<PluginIncident> = synchronized(lock) { readPluginIncidents(db) }

    internal fun editIncidents(ids: List<Long>, delete: Boolean = false) = synchronized(lock) {
        val affected = incidentPlugins(ids)
        db.beginTransaction()
        try {
            ids.distinct().forEach { id ->
                db.execSQL(if (delete) "UPDATE plugin_incidents SET deleted=1 WHERE incident_id=?"
                    else "UPDATE plugin_incidents SET acknowledged=1-acknowledged WHERE incident_id=? AND deleted=0",
                    arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        affected.forEach { events.emit(snapshot(it), request = null) }
    }

    internal fun setIncidentAcknowledged(ids: List<Long>, acknowledged: Boolean) = synchronized(lock) {
        val affected = incidentPlugins(ids)
        db.beginTransaction()
        try {
            ids.distinct().forEach { id ->
                db.execSQL("UPDATE plugin_incidents SET acknowledged=? WHERE incident_id=? AND deleted=0",
                    arrayOf(if (acknowledged) 1 else 0, id))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        affected.forEach { events.emit(snapshot(it), request = null) }
    }

    /** Refresh visible status colors after UI or MCP edits without replaying receipt callbacks. */
    private fun incidentPlugins(ids: List<Long>): List<String> {
        if (ids.isEmpty()) return emptyList()
        val keys = ids.distinct()
        return db.rawQuery("SELECT DISTINCT plugin_id FROM plugin_incidents WHERE incident_id IN (" +
            keys.joinToString(",") { "?" } + ")", keys.map(Long::toString).toTypedArray()).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    fun log(key: String): String? = db.rawQuery("SELECT log FROM receipts WHERE key=?", arrayOf(key)).use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    fun status(key: String): PluginReceipt? = db.rawQuery("SELECT * FROM receipts WHERE key=?", arrayOf(key)).use {
        if (it.moveToFirst()) it.receipt() else null
    }
    fun latest(id: String): PluginReceipt? = db.rawQuery("SELECT * FROM receipts WHERE id=? ORDER BY revision DESC, rowid DESC LIMIT 1", arrayOf(id)).use {
        if (it.moveToFirst()) it.receipt() else null
    }
    fun listReceipts(id: String): List<PluginReceipt> = db.rawQuery("SELECT * FROM receipts WHERE id=? ORDER BY revision DESC, rowid DESC", arrayOf(id)).use {
        buildList { while (it.moveToNext()) add(it.receipt()) }
    }

    private fun admissionHistory(id: String): List<PluginReceipt> = db.rawQuery(
        "SELECT * FROM receipts WHERE id=? AND $NOT_SUPERSEDED AND $NEEDS_SESSION_RECONCILIATION " +
            "ORDER BY revision DESC, rowid DESC", arrayOf(id)
    ).use { rows ->
        val covered = orderedCoveredKeys(id)
        buildList { while (rows.moveToNext()) rows.receipt().let { if (it.key !in covered) add(it) } }
    }

    /** Coverage is a separate verified successor fact; original receipt rows remain byte-for-byte history. */
    private fun orderedCoveredKeys(id: String): Set<String> {
        if (id != MIUI_RETENTION_ID) return emptySet()
        val plugin = store.get(id) ?: return emptySet()
        val publication = codePublicationForGeneration(plugin.installationId) ?: return emptySet()
        if (codeOnlyPackages.none { it.sha256 == publication.provenance.sha256 }) return emptySet()
        if (runCatching { requireCodeArtifact(plugin, publication); requireCodePredecessorReceipt(publication.binding) }.isFailure)
            return emptySet()
        val transaction = db.rawQuery("""SELECT v.transaction_id FROM local_miui_ordered_verifications v
            JOIN receipts r ON r.key=v.key JOIN local_miui_ordered_attempts a ON a.key=v.key
            WHERE r.id=? AND r.generation=? AND r.event='enable' AND r.status='success' AND r.message=?
              AND v.generation=r.generation AND a.generation=r.generation AND a.transaction_id=v.transaction_id AND a.applied=1
            ORDER BY r.revision DESC LIMIT 1""", arrayOf(id, plugin.installationId, MIUI_ORDERED_VERIFIED))
            .use { if (it.moveToFirst()) it.getString(0) else null } ?: return emptySet()
        val journal = LocalMiuiOrderedEnableJournal(db)
        val root = journal.read()?.takeIf { it.binding == publication.binding } ?: return emptySet()
        val lineage = journal.lineage(root)
        val verifiedIndex = lineage.indexOfFirst { it.transactionId == transaction }
        if (verifiedIndex != lineage.lastIndex) return emptySet()
        val coveredTransactions = lineage.take(verifiedIndex + 1).map { it.transactionId }.toSet()
        return db.rawQuery("""SELECT r.key,a.transaction_id FROM local_miui_ordered_attempts a JOIN receipts r ON r.key=a.key
            WHERE a.generation=? AND r.generation=a.generation AND r.id=?
              AND r.event='enable' AND r.status IN ('unknown','fail')""",
            arrayOf(plugin.installationId, id)).use { rows -> buildSet {
            add(publication.binding.predecessorKey)
            while (rows.moveToNext()) if (rows.getString(1) in coveredTransactions) add(rows.getString(0))
        } }
    }

    /** A read-only monitor may reuse a confirmed Enable for this exact installed generation. */
    internal fun cpuMonitorHasRootProof(id: String, installationId: String): Boolean = synchronized(lock) {
        val plugin = store.get(id)
        if (!matchesCpuMonitorInstallation(plugin, installationId, approvals.getString(id, null))) return@synchronized false
        db.rawQuery(
            "SELECT generation, event, status FROM receipts WHERE id=? AND generation=? " +
                "AND event IN ('enable','disable') ORDER BY revision DESC, rowid DESC LIMIT 1",
            arrayOf(id, installationId),
        ).use {
            it.moveToFirst() && isConfirmedCpuEnable(installationId, it.getString(0), it.getString(1), it.getString(2))
        }
    }

    fun run(id: String, key: String, done: (PluginReceipt) -> Unit = {}) = execute(id, "run", key, onResult = done)
    fun enable(id: String, key: String, done: (PluginReceipt) -> Unit = {}) = execute(id, "enable", key, onResult = done)
    fun disable(id: String, key: String, done: (PluginReceipt) -> Unit = {}) = execute(id, "disable", key, onResult = done)
    fun configureInputs(id: String, expectedInstallationId: String, edits: Map<String, Any>, requestId: String,
                     reset: Boolean = false, onResult: (PluginReceipt) -> Unit = {}): PluginReceipt {
        require(!requestId.startsWith("@"))
        return submit(id, "configure", requestId, null, { false },
            settings = InputChange(expectedInstallationId, edits.toMap(), reset), done = onResult)
    }

    internal data class InputChange(val installationId: String, val edits: Map<String, Any>, val reset: Boolean)
    fun execute(id: String, event: String, requestId: String, selectedGeneration: String? = null,
                onResult: (PluginReceipt) -> Unit = {}): PluginReceipt {
        require(event in setOf("run", "enable", "disable"))
        require(!requestId.startsWith("@job/"))
        return submit(id, event, requestId, null, { false }, selectedGeneration = selectedGeneration, done = onResult)
    }

    fun executeForeground(activity: Activity, id: String, event: String, requestId: String,
                          selectedGeneration: String? = null,
                          onResult: (PluginReceipt) -> Unit = {}): PluginReceipt {
        require(event in setOf("run", "enable", "disable") && !requestId.startsWith("@job/"))
        return submit(id, event, requestId, null, { false }, WeakReference(activity),
            selectedGeneration = selectedGeneration, done = onResult)
    }

    internal fun tileApproved(plugin: InstalledPlugin): Boolean = isApproved(plugin)

    internal fun tileHasUnknown(id: String): Boolean = synchronized(lock) {
        val covered = orderedCoveredKeys(id)
        db.rawQuery(
            "SELECT key FROM receipts WHERE id=? AND status='unknown' AND $NOT_SUPERSEDED AND $NEEDS_SESSION_RECONCILIATION AND revision > " +
                "(SELECT COALESCE(MAX(revision),0) FROM receipts WHERE id=? AND event='disable' AND status='success')",
            arrayOf(id, id),
        ).use { rows ->
            var unknown = false
            while (rows.moveToNext()) if (rows.getString(0) !in covered) unknown = true
            unknown
        }
    }

    internal fun tileBlockedByUnknown(plugin: InstalledPlugin): Boolean = synchronized(lock) {
        val id = plugin.manifest.id
        if (!tileHasUnknown(id)) return@synchronized false
        val live = sessions[id]
        val record = sessionRecords.getString(id, null)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        !(record?.optString("generation") == plugin.installationId && canInspectSession(plugin, live) &&
            (live == null || live.ready && !live.stopped.get() && live.nonce == record.optString("nonce")))
    }

    // Only called from a system-delivered TileService click or its short, in-memory burst.
    internal fun executeTile(plugin: InstalledPlugin, state: PluginRuntimeState, action: PluginTileAction,
                             onResult: (PluginReceipt) -> Unit): PluginReceipt? = synchronized(lock) {
        check(Looper.myLooper() == Looper.getMainLooper())
        val id = plugin.manifest.id
        if (store.get(id)?.installationId != plugin.installationId || !tileApproved(plugin) ||
            snapshot(id) != state || state.busy || state.waiting || tileBlockedByUnknown(plugin)) return@synchronized null
        submit(id, action.event, "@tile/" + java.util.UUID.randomUUID(), null, { false },
            tile = TileExecution(plugin.installationId, action.duration), done = onResult)
    }

    internal data class TileExecution(val installationId: String, val duration: String?)

    fun pendingEnable(id: String): PluginReceipt? = pending(id, "enable")

    internal fun needsProbe(key: String): Boolean = synchronized(lock) {
        val receipt = status(key)?.takeIf { it.status == "waiting" } ?: return@synchronized false
        if (!requireWaitingCommand(receipt)) return@synchronized false
        val plugin = store.get(receipt.id)
        plugin == null || !cancelBlockedRefreshProbe(plugin, receipt)
    }

    private fun pending(id: String, event: String): PluginReceipt? = db.rawQuery(
        "SELECT * FROM receipts WHERE id=? AND event=? AND status='waiting'", arrayOf(id, event)
    ).use { if (it.moveToFirst()) it.receipt() else null }

    /** Observe applied state and receipts across UI, MCP and job callers. Close when the view stops. */
    fun observe(id: String? = null, observer: (PluginRuntimeState) -> Unit): java.io.Closeable = synchronized(lock) {
        val ids = if (id == null) store.list().map { it.manifest.id } else listOf(id)
        events.observe(id, ids.map(::snapshot), observer)
    }

    /** Native service completion calls this after committing its applied enabled flag. */
    fun notifyStateChanged(id: String) = synchronized(lock) {
        events.emit(snapshot(id), request = null)
    }

    private fun restoreAvailable(plugin: InstalledPlugin?, receipt: PluginReceipt?): Boolean {
        if (plugin == null ||
            receipt?.status in setOf("running", "waiting") || pendingUpdate(plugin.manifest.id) != null) return false
        val id = plugin.manifest.id
        if (BatteryRestorationInspection.supports(plugin))
            return sessions[id] == null && ownsRecordedGeneration(id, plugin.installationId)
        if (plugin.requestedOn || plugin.manifest.hooks.disable == null) return false
        if (plugin.manifest.session != null) {
            if (sessions[id]?.plugin?.installationId == plugin.installationId) return true
            return ownsRecordedGeneration(id, plugin.installationId)
        }
        if (plugin.enabled && plugin.refreshSuppressed) return true
        return db.rawQuery(UNRESTORED_ACTION, arrayOf(id, plugin.installationId)).use { it.moveToFirst() }
    }

    private fun ownsRecordedGeneration(id: String, generation: String): Boolean {
        val raw = sessionRecords.getString(id, null) ?: return false
        return runCatching { org.json.JSONObject(raw).optString("generation") == generation }.getOrDefault(false)
    }

    internal fun restoreChanges(id: String, generation: String, revision: Long?, key: String): PluginReceipt = synchronized(lock) {
        val plugin = store.get(id)
        snapshot(id).withRestoreApproval(generation, revision, plugin, { approvals.getString(it, null) }) {
            if (BatteryRestorationInspection.supports(requireNotNull(plugin))) verifyRestoration(id, generation, key)
            else submit(id, "disable", key, null, { false }, selectedGeneration = generation) {}
        }
    }

    internal fun verifyRestoration(id: String, generation: String, key: String): PluginReceipt = synchronized(lock) {
        require(id == "battery-charge-limit" && key.length in 1..256 && !key.startsWith("@"))
        status(key)?.let {
            require(it.id == id && it.event == VERIFY_RESTORATION) { "Request ID already used for another operation." }
            return@synchronized it
        }
        ControlRuntimeJobs.claim(app, key)
        val receipt = PluginReceipt(key, id, VERIFY_RESTORATION, "running", "Verifying restoration…", nextRevision())
        val busy = snapshot(id).let { it.busy || it.waiting }
        db.insertOrThrow("receipts", null, ContentValues().apply {
            put("key", key); put("id", id); put("event", receipt.event); put("status", receipt.status)
            put("message", receipt.message); put("revision", receipt.revision); put("generation", generation)
        })
        try {
            val plugin = checkNotNull(store.get(id)) { "Battery is no longer installed." }
            check(plugin.installationId == generation && supportsBatteryRestorationVerification(plugin.manifest)) {
                "This installation does not support Battery restoration verification."
            }
            check(isApproved(plugin)) { "Review and approve this installation in injector first." }
            check(!busy && sessions[id] == null && pendingUpdate(id) == null) { "Battery has a pending or live operation." }
            val claim = store.claimRun(id)
            try {
                val evidence = BatteryRestorationVerification.capture(
                    generation, sessionRecords.getString(id, null), PluginRecovery.restorationRecord(app, generation),
                )
                verifyingRestorations.add(id)
                sessionWorkers.execute { verifyRestorationClaimed(plugin, receipt, evidence, claim) }
            } catch (failure: Exception) {
                verifyingRestorations.remove(id)
                claim.close()
                throw failure
            }
            events.emit(snapshot(id), receipt)
            receipt
        } catch (failure: Exception) {
            complete(receipt, "fail", failure.message ?: "Battery restoration verification is unavailable.")
        }
    }

    private fun verifyRestorationClaimed(plugin: InstalledPlugin, receipt: PluginReceipt,
                                         evidence: BatteryRestorationVerification, claim: java.io.Closeable) {
        val id = receipt.id
        fun checkCurrent() {
            val current = store.get(id)
            check(current != null && isApproved(current) && pendingUpdate(id) == null && evidence.matches(
                current.installationId, sessions[id] != null, sessionRecords.getString(id, null),
                PluginRecovery.restorationRecord(app, evidence.generation), latest(id)?.revision, receipt.revision,
            )) { "Battery ownership or requests changed during verification." }
        }
        try {
            requireCommand(receipt.key)
            verifyBatteryRestoration(
                checkCurrent = { synchronized(lock) { checkCurrent() } },
                rootReady = { CapabilityAccess.existingRootReady(app) },
                inspect = { requireCommand(receipt.key); PluginProcess.inspectSession(plugin, evidence.nonce) },
                settle = {
                    synchronized(lock) {
                        checkCurrent()
                        requireCommand(receipt.key)
                        PluginRecovery.settleVerifiedRestoration(app, evidence.generation, evidence.recoveryRecord) {
                            store.setEnabled(id, false)
                        }
                        complete(receipt, "success", "Controller restoration verified.", verified = evidence)
                        try { clearSessionRecord(id, evidence.nonce, evidence.generation) } catch (failure: Exception) {
                            android.util.Log.w("PluginRuntime", "Could not retire verified Battery ownership", failure)
                        }
                    }
                },
            )
        } catch (failure: Exception) {
            synchronized(lock) {
                if (status(receipt.key)?.status == "running")
                    complete(receipt, if (failure is ControlCommandRevoked) "cancelled" else "fail",
                        failure.message ?: "Battery restoration could not be verified.")
            }
        } finally {
            synchronized(lock) {
                verifyingRestorations.remove(id)
                claim.close()
                notifyStateChanged(id)
            }
        }
    }

    internal fun recoverMiuiRefresh(request: MiuiRefreshRecovery, key: String,
                                    authorizeStart: (ProcessBuilder) -> Process): PluginReceipt = synchronized(lock) {
        require(key.length in 1..256 && !key.startsWith("@"))
        val id = MIUI_RETENTION_ID
        status(key)?.let {
            require(it.id == id && it.event == "enable") { "Request ID already used for another operation." }
            return@synchronized it
        }
        ControlRuntimeJobs.claim(app, key)
        val receipt = PluginReceipt(key, id, "enable", "running", "Verifying MIUI refresh recovery…", nextRevision())
        db.insertOrThrow("receipts", null, ContentValues().apply {
            put("key", key); put("id", id); put("event", receipt.event); put("status", receipt.status)
            put("message", receipt.message); put("revision", receipt.revision); put("generation", request.installationId)
        })
        try {
            val claim = store.claimRun(id)
            try {
                val (plugin, failedKeys) = requireMiuiRefresh(request, receipt)
                worker.execute {
                    var log = ""
                    var controllerStarted = false
                    claim.use {
                        try {
                            requireCommand(receipt.key)
                            check(CapabilityAccess.existingRootReady(app)) { "Previously authorized root access is unavailable." }
                            synchronized(lock) { check(requireMiuiRefresh(request, receipt).second == failedKeys) }
                            verifyMiuiRefresh(request, enable = {
                                val output = PluginProcess.miuiRefresh(plugin, request, launch = authorizeStart)
                                controllerStarted = output.code != 125 || output.text != "$MIUI_REFRESH_NOT_DISPATCHED\n"
                                output
                            }, inspect = { challenge -> PluginProcess.miuiRefresh(plugin, request, challenge) }, capture = { log = it })
                            synchronized(lock) {
                                check(requireMiuiRefresh(request, receipt).second == failedKeys)
                                complete(receipt, "success", MIUI_REFRESH_VERIFIED, log, verifiedRefresh = failedKeys)
                            }
                        } catch (failure: Exception) {
                            if (failure is PluginUnknown && failure.partial.isNotEmpty())
                                log += PluginOutput(-1, failure.partial).text
                            synchronized(lock) {
                                if (status(key)?.status == "running") {
                                    when {
                                        controllerStarted || failure is PluginUnknown ->
                                            complete(receipt, "unknown", failure.message ?: "MIUI recovery could not be verified.", log)
                                        failure is PluginInstallCancelled || failure is ControlCommandRevoked ->
                                            complete(receipt, "cancelled", "Plugin management approval changed.")
                                        else -> complete(receipt, "fail", failure.message ?: "MIUI recovery is unavailable.", log)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (failure: Exception) {
                claim.close()
                throw failure
            }
            events.emit(snapshot(id), receipt)
            receipt
        } catch (failure: Exception) {
            complete(receipt, "fail", failure.message ?: "MIUI refresh recovery is unavailable.")
        }
    }

    private fun requireMiuiRefresh(request: MiuiRefreshRecovery, receipt: PluginReceipt): Pair<InstalledPlugin, List<String>> {
        val id = receipt.id
        val plugin = store.get(id)
        check(plugin != null && request.matches(plugin) && isApproved(plugin)) {
            "Review the current enabled, approved MIUI installation and package pin."
        }
        check(pendingUpdate(id) == null && PluginRecovery.get(app, plugin.installationId) == null &&
            !db.rawQuery(MIUI_REFRESH_ACTIVE_WORK, arrayOf(id, receipt.key, plugin.installationId)).use { it.moveToFirst() }) {
            "MIUI has another pending or unconfirmed execution."
        }
        val unresolved = db.rawQuery(PACKAGE_REFRESH_UNRESTORED, arrayOf(id, plugin.installationId)).use { rows ->
            buildList {
                while (rows.moveToNext()) add(MiuiRefreshFailure(rows.getString(0), rows.getLong(1), rows.getString(2), rows.getString(3)))
            }
        }
        val failedKeys = checkNotNull(request.reviewedFailureKeys(unresolved)) {
            "Review the exact unresolved package refresh and any later periodic failures on this installation."
        }
        return plugin to failedKeys
    }

    fun snapshot(id: String): PluginRuntimeState = synchronized(lock) {
        val plugin = installed(id)
        db.rawQuery(
            "SELECT *, (SELECT COALESCE(MAX(revision),0) FROM receipts WHERE id=?1 AND event='configure' " +
                "AND status='success') AS input_revision FROM receipts WHERE id=?1 ORDER BY " +
                "CASE WHEN status IN ('running','waiting') THEN 0 ELSE 1 END, revision DESC, rowid DESC LIMIT 1",
            arrayOf(id)
        ).use { rows ->
            val receipt = if (rows.moveToFirst()) rows.receipt() else null
            PluginRuntimeState(id, plugin?.installationId, plugin?.enabled == true, receipt,
                if (receipt == null) 0 else rows.getLong(rows.getColumnIndexOrThrow("input_revision")),
                refreshSuppressed = plugin?.refreshSuppressed == true, restoreAvailable = restoreAvailable(plugin, receipt),
                refreshIssue = refreshIssue(plugin))
        }
    }

    /** Admission evidence is distinct from enablement and from the last skipped automatic job. */
    private fun refreshIssue(plugin: InstalledPlugin?): String? {
        if (plugin == null || !plugin.requestedOn || !plugin.manifest.supportsApplicationRefresh()) return null
        return db.rawQuery(PACKAGE_REFRESH_UNRESTORED, arrayOf(plugin.manifest.id, plugin.installationId)).use { rows ->
            val covered = orderedCoveredKeys(plugin.manifest.id)
            var issue: String? = null
            while (rows.moveToNext()) if (rows.getString(0) !in covered) {
                issue = if (log(rows.getString(0))?.contains("android.os.TransactionTooLargeException") == true)
                    REFRESH_BINDER_CAPACITY else REFRESH_UNVERIFIED
                break
            }
            issue
        }
    }

    private fun installed(id: String): InstalledPlugin? {
        val plugin = store.get(id) ?: return null
        if (plugin.manifest.runtime == "native" && plugin.enabled &&
            ScreenAwakeCapability.snapshot(plugin.installationId)?.active != true) {
            store.setEnabled(id, false)
            return plugin.copy(enabled = false)
        }
        return plugin
    }

    private fun nextRevision(): Long = db.rawQuery("SELECT COALESCE(MAX(revision),0)+1 FROM receipts", null).use {
        it.moveToFirst()
        it.getLong(0)
    }

    private fun complete(receipt: PluginReceipt, status: String, summary: String, log: String = "",
                         verified: BatteryRestorationVerification? = null,
                         verifiedRefresh: List<String> = emptyList(), settledLocalRecovery: Boolean = false): PluginReceipt = synchronized(lock) {
        val revision = nextRevision()
        val result = receipt.copy(status = status, message = message(summary, log), revision = revision)
        db.beginTransaction()
        try {
            db.update("receipts", ContentValues().apply {
                put("status", status); put("message", summary); put("log", log); put("revision", revision)
            }, "key=?", arrayOf(receipt.key))
            if (status == "success" && summary == MIUI_ORDERED_VERIFIED) {
                val attempt = db.rawQuery("SELECT transaction_id,generation FROM local_miui_ordered_attempts WHERE key=? AND applied=1",
                    arrayOf(receipt.key)).use { rows -> check(rows.moveToFirst()); rows.getString(0) to rows.getString(1) }
                check(receipt.id == MIUI_RETENTION_ID && receipt.event == "enable")
                db.insertOrThrow("local_miui_ordered_verifications", null, ContentValues().apply {
                    put("key", receipt.key); put("transaction_id", attempt.first); put("generation", attempt.second)
                })
            }
            if (receipt.event == "update" && status in setOf("success", "fail")) {
                check(db.delete("live_updates", "id=? AND token=?", arrayOf(receipt.id, receipt.key.removePrefix("@update/"))) == 1)
            }
            if (receipt.event == "configure" && status == "success") {
                db.execSQL(SUPERSEDE_CONFIGURE, arrayOf(receipt.key))
                db.execSQL("UPDATE configure_dispatch SET accepted=NULL WHERE key=?", arrayOf(receipt.key))
            }
            if (verified != null) {
                db.execSQL(SETTLE_VERIFIED_SESSION_RECEIPTS, (listOf<Any?>(receipt.key, receipt.id, receipt.revision) +
                    verified.ownedRequests(receipt.id) + listOf(verified.generation, verified.nonce)).toTypedArray())
            }
            for (failedKey in verifiedRefresh) {
                check(status == "success" && summary == MIUI_REFRESH_VERIFIED)
                db.insertOrThrow("verified_session_receipts", null, ContentValues().apply {
                    put("key", failedKey); put("verification", receipt.key)
                })
            }
            if (settledLocalRecovery) {
                check(status == "success" && summary == MIUI_REFRESH_VERIFIED)
                check(db.delete("local_miui_recoveries", "key=?", arrayOf(receipt.key)) == 1)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        // Persisted outcomes and safety cleanup never depend on a still-live SDK grant.
        ControlRuntimeJobs.completed(app, receipt.key, status)
        // Request callbacks need their own receipt even while a different request is active.
        events.emit(snapshot(receipt.id), result)
        result
    }

    internal fun submit(id: String, event: String, key: String, generation: String?, stopped: () -> Boolean,
                        foregroundActivity: WeakReference<Activity>? = null, recovery: DesiredSession? = null, tile: TileExecution? = null,
                        settings: InputChange? = null, selectedGeneration: String? = null,
                        recoveryForeground: RecoveryForeground? = null, done: (PluginReceipt) -> Unit): PluginReceipt = synchronized(lock) {
        check(localMiuiRecoveryKey(id) == null) { "Inspect the pending local MIUI recovery first." }
        check(pendingCodePublicationKey(id) == null) { "Inspect the pending local code publication first." }
        require(PluginManifest.validId(id) && key.length in 1..256)
        require(!key.startsWith("@update/"))
        require(recovery != null || !key.startsWith("@recovery/"))
        require(recoveryForeground == null || recovery != null)
        require(tile != null || !key.startsWith("@tile/"))
        require((event == "configure") == (settings != null))
        status(key)?.let { existing ->
            require(existing.id == id && existing.event == event) { "Request ID already used for another operation" }
            if (settings != null && existing.status == "unknown") {
                val current = store.get(id)
                if (current?.installationId == settings.installationId) runCatching {
                    store.claimRun(id).use { publishAcceptedSettings(current) }
                }
                val result = requireNotNull(status(key))
                main.post { done(result) }
                return@synchronized result
            }
            if (existing.status in setOf("running", "waiting")) events.request(key, done)
            main.post { done(existing) }
            return@synchronized existing
        }
        check(pendingUpdate(id) == null) { "Inspect the pending live update before changing this plugin." }
        // A package change during an inventory scan needs its own scan after successful completion.
        val packageRefresh = generation != null && isPackageRefresh(key, generation)
        val priorRefresh = if (packageRefresh) db.rawQuery(
            "SELECT * FROM receipts WHERE id=? AND generation=? AND event=? AND status IN ('running','waiting') LIMIT 1",
            arrayOf(id, generation, event),
        ).use { if (it.moveToFirst()) it.receipt() else null }
        else if (generation != null) pending(id, event) else null
        priorRefresh?.let { pending ->
            if (packageRefresh) events.request(pending.key) { result ->
                if (result.status == "success") try {
                    submit(id, event, key, generation, stopped, done = done)
                } catch (error: Exception) {
                    done(result.copy(status = "cancelled", message = error.message ?: "Package refresh admission changed"))
                }
                else if (result.status !in setOf("running", "waiting")) done(result)
            } else main.post { done(pending) }
            return@synchronized pending
        }
        val explicitEnable = event == "enable" && generation == null && recovery == null && !key.startsWith("@job/")
        // Capture before our new running receipt becomes the latest controller operation.
        val miuiEnableReview = if (explicitEnable) captureMiuiEnableReview(id, key) else null
        // Recovery dispatch compares the reserved receipt with its journal row, including
        // provenance. Pin both to the desired generation before either dispatch check.
        ControlRuntimeJobs.claim(app, key)
        val receipt = PluginReceipt(key, id, event, "running", "Submitted", nextRevision(),
            generation = recovery?.generation)
        db.insertOrThrow("receipts", null, ContentValues().apply {
            put("key", key); put("id", id); put("event", event); put("status", receipt.status); put("message", receipt.message); put("revision", receipt.revision)
            if (settings != null) put("generation", settings.installationId)
            else if (generation != null) put("generation", generation)
            else if (recovery != null) put("generation", recovery.generation)
        })
        events.request(key, done)
        if (settings != null) return@synchronized submitSettings(receipt, settings)
        val sessionPlugin = store.get(id)
        if (selectedGeneration != null && sessionPlugin?.installationId != selectedGeneration)
            return@synchronized complete(receipt, "fail", "Installation changed.")
        if (tile != null && sessionPlugin?.installationId != tile.installationId)
            return@synchronized complete(receipt, "fail", "Tile installation changed.")
        if (sessionPlugin?.manifest?.session != null)
            return@synchronized submitSession(sessionPlugin, receipt, generation, foregroundActivity, tile, recovery, recoveryForeground)
        val claim = try { store.claimRun(id) } catch (e: Exception) {
            return@synchronized complete(receipt, pluginClaimFailureStatus(e), e.message ?: "Plugin busy")
        }
        try {
            val p = requireNotNull(installed(id)) { "Unknown plugin" }
            check(selectedGeneration == null || p.installationId == selectedGeneration) { "Installation changed." }
            check(tile == null || tile.installationId == p.installationId) { "Tile installation changed." }
            if (p.manifest.runtime == "native") {
                check(generation == null) { "Native sessions require an explicit foreground action." }
                requirePluginAdmission(event == "disable" || foregroundActivity != null || tile != null || recoveryForeground != null, "Open injector to start this session.")
            }
            if (stopped() || generation != null && !store.allowsRefresh(p, generation)) {
                claim.close()
                return@synchronized complete(receipt, "cancelled", "Trigger cancelled before execution")
            }
            check(isApproved(p)) { "Review this installation in injector before execution" }
            if (recoveryForeground != null) requireRecoveryDispatch(p, requireNotNull(recovery), receipt, recoveryForeground)
            if (usesPackageRefreshBarrier(p, event, key)) requireAutomaticRefresh(p, key)
            if (event == "enable" && p.manifest.hooks.enable == null)
                p.manifest.validateSettingsContract(enabling = true)
            if (event == "disable" && recovery == null && p.manifest.runtime == "native")
                PluginRecovery.stopNative(app, p.installationId, null)
            if (event == "enable") check(pendingEnable(id) == null) { "An enable request is already waiting for root" }
            if (event == "disable" && generation == null && recovery == null &&
                (p.manifest.triggers.boot || p.manifest.triggers.intervalMinutes != null)) {
                // An older deferred Enable must never clear the new stop after process loss.
                val waitingEnable = pendingEnable(id)
                if (waitingEnable != null) cancelWaitingTriggers(id)
                store.suppressRefresh(p)
                if (waitingEnable != null && !p.enabled && !(p.manifest.inspectsSessionlessSettings && tileHasUnknown(id))) {
                    PluginJobService.cancel(app, id)
                    claim.close()
                    return@synchronized complete(receipt, "success", "Waiting enable cancelled.")
                }
            }
            if (!packageRefresh && p.manifest.triggers.waitForRoot && (event == "enable" && (!p.enabled || store.refreshSuppressed(p)) || generation != null)) {
                db.update("receipts", ContentValues().apply {
                    put("generation", p.directory.name); put("boot", PluginJobService.bootCount(app))
                }, "key=?", arrayOf(key))
                // Persist a fallback before starting the bounded worker probe. A process exit
                // leaves a durable waiter; the probe never holds the journal lock while checking root.
                PluginJobService.probe(app, p, receipt, 1)
                claim.close()
                val waiting = complete(receipt, "waiting", "Waiting for previously authorized root")
                worker.execute {
                    if (needsProbe(key)) {
                        val ready = CapabilityAccess.pluginRootReady(app)
                        probeResult(key, p.installationId, 0, ready, { false }) {}
                    }
                }
                return@synchronized waiting
            }
            if (event in setOf("enable", "disable", "run", "boot", "interval")) {
                db.update("receipts", ContentValues().apply { put("generation", p.installationId) },
                    "key=?", arrayOf(key))
            }
            val nativeHook = nativeAcquisitionHook(p.manifest.hooks, event)
            val nativeStart = if (tile != null && p.manifest.runtime == "native" && nativeHook != null) {
                val action = PluginNativeAction.read(p.directory, p.manifest, nativeHook, event)
                val inputs = PluginInputs.loadValues(p)
                val duration = tile.duration ?: inputs.getValue(requireNotNull(action.durationInput)) as String
                ScreenAwakeCapability.acquire(app, p.installationId, duration, 0, action.screenOffBehavior(inputs), -1)
            } else null
            events.emit(snapshot(id).copy(receipt = receipt), request = null)
            launch(p, receipt, claim, stopped, false, foregroundActivity, recovery, nativeStart, tile != null,
                explicitEnable = explicitEnable, recoveryForeground = recoveryForeground, miuiEnableReview = miuiEnableReview)
            receipt
        } catch (e: Exception) {
            claim.close()
            complete(receipt, if (e is RefreshAdmissionBlocked || e is PluginAdmissionBlocked) "cancelled" else "fail", e.message ?: e.javaClass.simpleName)
        }
    }

    private data class MiuiEnablePrior(val receipt: PluginReceipt, val failedHook: Boolean)
    private data class MiuiEnableReview(val generation: String, val prior: MiuiEnablePrior?)

    // Only the reviewed MIUI transaction protocol may retry an enabled controller. A generic
    // failed hook is not evidence that replay is safe. Approval is still checked under the claim.
    private fun supportsMiuiEnableReview(plugin: InstalledPlugin): Boolean {
        val m = plugin.manifest
        val pin = plugin.sourcePin
        return plugin.requestedOn && m.id == MIUI_RETENTION_ID && m.backend == "root" &&
            m.runtime == "shell" && m.session == null && m.triggers.packageChanges &&
            m.hooks.enable == "hook.sh" && m.hooks.run == "hook.sh" && m.liveUpdate?.inspect == "hook.sh" &&
            (plugin.isReviewedLocalMiui() || pin != null &&
                pin.repository.equals(PluginCatalog.DEFAULT_CATALOG.url, ignoreCase = true) &&
                pin.manifestPath == "plugins/$MIUI_RETENTION_ID/plugin.json" &&
                pin.sha256.equals(MIUI_INVENTORY_PACKAGE, ignoreCase = true))
    }

    private fun miuiEnablePrior(generation: String, except: String): MiuiEnablePrior? = db.rawQuery("""
        SELECT * FROM receipts WHERE id=?1 AND generation=?2 AND key<>?3
          AND event IN ('enable','disable','run','boot','interval','configure')
          AND status IN ('success','fail','unknown') AND $NOT_SUPERSEDED
          AND NOT (event='enable' AND status='fail' AND log='' AND message GLOB '${MIUI_ENABLE_NOT_DISPATCHED}*')
        ORDER BY revision DESC, rowid DESC LIMIT 1
    """, arrayOf(MIUI_RETENTION_ID, generation, except)).use { rows ->
        if (!rows.moveToFirst()) null else MiuiEnablePrior(rows.receipt(),
            // Use the whole raw summary, not the display message (which includes hook log).
            Regex("Hook exited with code -?[1-9][0-9]*\\. Side effects may have occurred\\.")
                .matches(rows.getString(rows.getColumnIndexOrThrow("message"))))
    }

    private fun captureMiuiEnableReview(id: String, key: String): MiuiEnableReview? {
        val current = store.get(id)?.takeIf(::supportsMiuiEnableReview) ?: return null
        return MiuiEnableReview(current.installationId, miuiEnablePrior(current.installationId, key))
    }

    private fun checkMiuiEnableAdmission(admitted: Boolean, reason: () -> String) {
        if (!admitted) throw MiuiEnableNotDispatched(reason())
    }

    /** Called under the installation claim, again just before the existing staged dispatch. */
    private fun requireMiuiEnableReview(plugin: InstalledPlugin, receipt: PluginReceipt,
                                       review: MiuiEnableReview): Boolean = synchronized(lock) {
        val current = store.get(plugin.manifest.id) ?: throw MiuiEnableNotDispatched("Installation is unavailable.")
        checkMiuiEnableAdmission(current.installationId == review.generation &&
            plugin.installationId == review.generation && supportsMiuiEnableReview(current) &&
            isApproved(current) && pendingUpdate(current.manifest.id) == null &&
            localMiuiRecoveryKey(current.manifest.id) == null) { "MIUI Enable admission changed." }
        checkMiuiEnableAdmission(db.rawQuery(MIUI_ENABLE_RECEIPT_ADMISSION,
            arrayOf(receipt.key, current.manifest.id, review.generation)).use { it.moveToFirst() }) {
            "Resolve the pending MIUI operation before enabling again."
        }
        checkMiuiEnableAdmission(miuiEnablePrior(review.generation, receipt.key) == review.prior) {
            "MIUI controller history changed before Enable."
        }
        val prior = review.prior ?: return@synchronized false
        if (prior.receipt.status == "success") return@synchronized false
        // Only an actual nonzero hook result permits reconciliation, never admission text.
        // Our marked predispatch failures are ignored above so they neither launder a failed
        // Configure into replay nor obscure a newer success or the original failed Run.
        checkMiuiEnableAdmission(prior.receipt.status == "fail" && prior.failedHook &&
            prior.receipt.event in setOf("run", "enable", "boot", "interval")) {
            "Inspect the failed MIUI operation before enabling again."
        }
        // This is NOT restore-target authorization. Normal Enable retains Txn's pending-write
        // reconciliation/refusal and all existing permit, repair-origin and exit-status checks.
        true
    }

    private fun submitSettings(receipt: PluginReceipt, change: InputChange): PluginReceipt {
        val id = receipt.id
        val claim = try { store.claimRun(id) } catch (error: Exception) {
            return complete(receipt, pluginClaimFailureStatus(error), error.message ?: "Plugin busy.")
        }
        try {
            val plugin = requireNotNull(store.get(id)) { "Unknown plugin." }
            check(plugin.installationId == change.installationId) { "Installation changed since editing." }
            publishAcceptedSettings(plugin)
            check(pendingEnable(id) == null) { "Enable is waiting for root." }
            val session = sessions[id]
            if (session != null) check(plugin.enabled && session.plugin.installationId == plugin.installationId &&
                session.ready && !session.stopped.get() && session.supervisor?.terminal?.isDone == false) {
                "Session is starting or stopping."
            }
            val fenced = plugin.manifest.inspectsSessionlessSettings
            val boot = if (fenced) PluginJobService.bootCount(app) else null
            val fenceOwner = boot?.let { "settings-v1/${plugin.stateDirectory.name}/$it" }
            val oldPermits = if (fenceOwner != null) {
                db.rawQuery(SETTINGS_INSPECTION_ROWS, arrayOf(id, plugin.installationId, fenceOwner, boot.toString())).use { rows ->
                    buildList<File> {
                        while (rows.moveToNext()) {
                            check(plugin.enabled && !rows.isNull(0)) {
                                "The unconfirmed request has no matching fenced settings dispatch."
                            }
                            add(settingsPermit(rows.getString(0)))
                        }
                    }
                }
            } else emptyList()
            val needsInspection = oldPermits.isNotEmpty() || tileHasUnknown(id) || plugin.manifest.session != null && session == null &&
                (plugin.enabled || sessionRecords.contains(id))
            val inspectNonce = if (needsInspection && !fenced) {
                val record = sessionRecords.getString(id, null)?.let { org.json.JSONObject(it) }
                check(canInspectSession(plugin, session) && record?.optString("generation") == plugin.installationId) {
                    "No matching controller inspection is available for the unconfirmed request."
                }
                requireNotNull(record).getString("nonce")
            } else null
            if (plugin.enabled || inspectNonce != null) {
                check(isApproved(plugin)) { "Review this installation in injector before execution." }
            }
            val awake = ScreenAwakeCapability.snapshot(plugin.installationId)
            val updateAwake = awake != null && (change.reset || change.edits.isNotEmpty())
            events.emit(snapshot(id), receipt)
            val restarting = session != null && plugin.manifest.hooks.configure == null &&
                plugin.manifest.settings?.fallback == "restart-session"
            // runSession waits for CONFIG completion before retiring its owner. A restart must not
            // occupy that future while waiting for the very same owner's terminal restoration.
            val settingsRun = session?.let { SettingsRun().apply { if (!restarting) attach(it) } }
            worker.execute {
                var log = ""
                var result = "success"
                var message = "Settings saved."
                var acknowledged = false
                var accepted: String? = null
                var restoredNonce: String? = null
                var commandEntered = false
                try {
                    requireCommand(receipt.key)
                    commandEntered = true
                    PluginInputs.changeClaimed(plugin, change.edits, change.reset, needsInspection || updateAwake,
                        commit = { publish -> commitSessionSettings(lock,
                            current = { settingsRun?.owner?.let { owner ->
                                sessions[id] === owner && owner.ready && !owner.stopped.get() &&
                                    owner.supervisor?.terminal?.isDone == false &&
                                    store.get(id)?.installationId == plugin.installationId && isApproved(plugin)
                            } ?: true },
                            record = {
                                accepted?.let { values ->
                                    try {
                                        check(db.update("configure_dispatch", ContentValues().apply { put("accepted", values) },
                                            "key=?", arrayOf(receipt.key)) == 1)
                                        acknowledged = true
                                    } catch (error: Exception) {
                                        throw PluginUnknown("Worker accepted settings but its acknowledgement could not be recorded.")
                                    }
                                }
                            }, publish = {
                                // An accepted controller ACK is already-applied state. Publish that
                                // evidence regardless of revocation; local-only edits need admission.
                                publishControlCommandInputs(acknowledged, { requireCommand(receipt.key) }, publish)
                            })
                        }) { previous, candidate ->
                        val active = if (inspectNonce == null) plugin.enabled
                            else reconcileSession(plugin, inspectNonce, session)
                        if (!active) restoredNonce = inspectNonce
                        if (active) {
                            if (oldPermits.isNotEmpty()) {
                                oldPermits.forEach { java.nio.file.Files.deleteIfExists(it.toPath()) }
                                check(CapabilityAccess.pluginRootReady(app)) { "Root access is unavailable." }
                                val challenge = java.util.UUID.randomUUID().toString()
                                // An inspection failure has no configure side effects. Retain the old unknown.
                                // Inspect the saved selection, never the uncommitted edit being requested.
                                val committedInputs = PluginInputs.toJson(checkNotNull(previous) {
                                    "Saved settings could not be read for controller inspection."
                                }).toString()
                                val consistent = try { PluginProcess.inspectSettings(plugin, challenge, committedInputs) }
                                    catch (e: PluginUnknown) { throw IllegalStateException("Controller inspection was inconclusive.", e) }
                                check(consistent) { "Current controller settings could not be verified." }
                            }
                            if (fenced) {
                                check(store.get(id)?.installationId == plugin.installationId && isApproved(plugin) &&
                                    boot == PluginJobService.bootCount(app)) { "Settings admission changed." }
                            }
                            val values = org.json.JSONObject().put("values", PluginInputs.toJson(candidate))
                                .put("reset", change.reset).toString()
                            db.insertOrThrow("configure_dispatch", null, ContentValues().apply {
                                put("key", receipt.key)
                                put("owner", fenceOwner ?: session?.nonce ?: awake?.sessionId)
                            })
                            log = applySettings(plugin, session, awake, change, candidate, receipt, settingsRun)
                            accepted = values
                        }
                    }
                } catch (error: Exception) {
                    result = when {
                        error is ControlCommandRevoked && !commandEntered -> "cancelled"
                        acknowledged || error is PluginUnknown || error is ControlCommandRevoked -> "unknown"
                        else -> "fail"
                    }
                    if (error is PluginUnknown) log = PluginOutput(-1, error.partial).text
                    message = error.message ?: "Could not change settings."
                } finally {
                    synchronized(lock) {
                        try {
                            finishSettingsOrRestore(plugin, restoredNonce, receipt, result, message, log)
                        } finally {
                            finishSessionSettings(claim) { settingsRun?.finish() }
                        }
                    }
                }
            }
            return receipt
        } catch (error: Exception) {
            claim.close()
            return complete(receipt, "fail", error.message ?: "Could not change settings.")
        }
    }

    /** Retry only local publication of a proven ACK while holding the installation claim. */
    private fun publishAcceptedSettings(plugin: InstalledPlugin) {
        db.rawQuery("""SELECT r.*, d.accepted FROM receipts r JOIN configure_dispatch d USING (key)
            WHERE r.id=? AND r.generation=? AND r.event='configure' AND r.status='unknown'
            AND d.accepted IS NOT NULL ORDER BY r.rowid""", arrayOf(plugin.manifest.id, plugin.installationId)).use { rows ->
            while (rows.moveToNext()) {
                val receipt = rows.receipt()
                // This is durable ACK reconciliation, not a new CONFIG or hook dispatch.
                val saved = org.json.JSONObject(rows.getString(rows.getColumnIndexOrThrow("accepted")))
                val json = saved.getJSONObject("values")
                PluginInputs.publishAcknowledged(plugin, json.keys().asSequence().associateWith(json::get), saved.getBoolean("reset"))
                complete(receipt, "success", "Accepted settings saved.")
            }
        }
    }

    private fun settingsPermit(key: String) =
        File(app.noBackupFilesDir, "settings-${catalogDigest(key.toByteArray(Charsets.UTF_8))}.permit")

    private fun applySettings(plugin: InstalledPlugin, session: SessionRun?, awake: ScreenAwakeCapability.Event?,
                              change: InputChange, candidate: Map<String, Any>, receipt: PluginReceipt,
                              settingsRun: SettingsRun?): String {
        requireCommand(receipt.key)
        if (plugin.manifest.runtime == "native") {
            configureAwake(plugin, requireNotNull(awake) { "Screen-awake session ended." }, change, candidate, receipt.key)
            return ""
        }
        if (session != null) {
            applySessionSettings(
                live = plugin.manifest.hooks.configure?.let { {
                    val result = synchronized(lock) {
                        // The registered handler is the ready supervisor for this exact live owner.
                        check(sessions[plugin.manifest.id] === session && session.ready && !session.stopped.get()) {
                            "Session settings handler is no longer available."
                        }
                        checkNotNull(session.supervisor).configure(candidate) { requireCommand(receipt.key) }
                    }
                    try { result.get(); Unit }
                    catch (error: java.util.concurrent.ExecutionException) {
                        val cause = error.cause
                        if (cause is IllegalArgumentException) throw cause
                        throw PluginUnknown(cause?.message ?: "Session settings acknowledgement is unconfirmed.")
                    }
                } },
                restart = if (plugin.manifest.settings?.fallback == "restart-session") ({
                    restartSessionSettings(plugin, session, candidate, receipt, checkNotNull(settingsRun))
                }) else null,
            )
            return ""
        }
        val hook = requireNotNull(plugin.manifest.hooks.configure) { "This plugin has no live settings handler." }
        check(plugin.manifest.session == null) { "No ready session owns this installation." }
        val output = runHook(plugin, hook, "configure", PluginInputs.toJson(candidate).toString(), receipt.key)
        if (output.code == 1) error(output.text.trim().takeLast(300).ifEmpty { "Plugin rejected settings." })
        if (output.code != 0) throw PluginUnknown("Settings outcome is unconfirmed.", output.bytes)
        return output.text
    }

    private fun restartSessionSettings(plugin: InstalledPlugin, previous: SessionRun, candidate: Map<String, Any>,
                                       receipt: PluginReceipt, settingsRun: SettingsRun) {
        // This worker holds neither the provider grant monitor nor the runtime lock while sampling main.
        val activity = requireNotNull(PluginHost.visibleSessionActivity(app)?.let(::WeakReference)) {
            "Open injector to restart this session with new settings."
        }
        fun requireForeground() {
            requireSessionForeground(activity, false).get(2, java.util.concurrent.TimeUnit.SECONDS)
        }
        requireForeground()
        val id = plugin.manifest.id
        val inputs = PluginInputs.toJson(candidate).toString()
        fun stillRequested() {
            requireCommand(receipt.key)
            val newerRequest = db.rawQuery("""SELECT 1 FROM receipts WHERE id=? AND event IN ('enable','run','disable')
                AND rowid>(SELECT rowid FROM receipts WHERE key=?) AND key<>? LIMIT 1""",
                arrayOf(id, receipt.key, "@session/${previous.nonce}/end")).use { it.moveToFirst() }
            requireSettingsRestart(store.get(id)?.installationId == plugin.installationId, isApproved(plugin),
                status(receipt.key)?.status == "running" && !newerRequest)
        }
        restartRootSessionSettings(lock, rootReady = { CapabilityAccess.pluginRootReady(app) },
            requireForeground = ::requireForeground, requestStop = {
            stillRequested()
            val supervisor = previous.supervisor
            check(sessions[id] === previous && previous.ready && !previous.stopped.get() &&
                supervisor != null && !supervisor.terminal.isDone) { "Session ownership changed." }
            previous.stopped.set(true)
            supervisor.stop()
        }, awaitRestoration = { previous.terminal.get() }, start = {
            val started = CompletableFuture<Unit>()
            val successor = synchronized(lock) {
                stillRequested()
                check(sessions[id] == null && !sessionRecords.contains(id)) { "Previous owner has not retired." }
                // The settings request keeps the real installation claim through input publication.
                SessionRun(plugin, receipt, activity, java.io.Closeable {}, null, null, false,
                    settingsInputs = inputs, settingsStarted = started).also {
                    check(db.update("configure_dispatch", ContentValues().apply { put("owner", it.nonce) },
                        "key=?", arrayOf(receipt.key)) == 1)
                    settingsRun.attach(it)
                    sessions[id] = it
                }
            }
            sessionWorkers.execute { runSession(successor, null) }
            try {
                started.get()
                synchronized(lock) {
                    check(sessions[id] === successor && successor.ready && !successor.stopped.get()) {
                        "Settings successor ended before acknowledgement was recorded."
                    }
                }
            } catch (error: Exception) {
                val cause = (error as? java.util.concurrent.ExecutionException)?.cause ?: error
                if (cause is PluginUnknown) throw cause
                if (successor.dispatched) throw PluginUnknown(cause.message ?: "Settings successor outcome is unconfirmed.")
                throw (cause as? Exception ?: error)
            }
        })
    }

    internal fun probeResult(key: String, generation: String, attempt: Int, ready: Boolean, stopped: () -> Boolean,
                             done: () -> Unit) = synchronized(lock) {
        val receipt = status(key)
        if (stopped() || receipt?.status != "waiting") { done(); return@synchronized }
        if (!requireWaitingCommand(receipt)) { done(); return@synchronized }
        val p = store.get(receipt.id)
        if (p == null || p.directory.name != generation || receipt.event != "enable" && !store.allowsRefresh(p, generation)) {
            complete(receipt, "cancelled", "Installation or trigger changed while waiting")
            done(); return@synchronized
        }
        if (cancelBlockedRefreshProbe(p, receipt)) { done(); return@synchronized }
        val claim = if (ready) runCatching { store.claimRun(receipt.id) }.getOrNull() else null
        if (claim == null) {
            PluginJobService.probe(app, p, receipt, attempt + 1)
            done(); return@synchronized
        }
        try {
            check(store.get(receipt.id)?.let { it.installationId == generation && isApproved(it) } == true)
            requireCommand(receipt.key)
            val bootAfterRequest = db.rawQuery("SELECT boot FROM receipts WHERE key=?", arrayOf(key)).use {
                it.moveToFirst() && it.getInt(0) != PluginJobService.bootCount(app)
            }
            // Only the original reservation can cross this boundary. Process death after it is unknown.
            val updated = db.update("receipts", ContentValues().apply {
                put("status", "running"); put("message", "Root available; dispatching hook"); put("revision", nextRevision())
            }, "key=? AND generation=? AND status='waiting'", arrayOf(key, generation))
            if (updated != 1) { claim.close(); done(); return@synchronized }
            events.request(key) { if (it.status !in setOf("running", "waiting")) done() }
            val running = requireNotNull(status(key))
            events.emit(snapshot(p.manifest.id).copy(receipt = running))
            launch(p, running, claim, { false }, receipt.event == "enable" && bootAfterRequest && p.manifest.triggers.boot)
        } catch (e: Exception) {
            claim.close()
            complete(receipt, "fail", e.message ?: "Unable to dispatch hook")
            done()
        }
    }

    private fun launch(p: InstalledPlugin, receipt: PluginReceipt, claim: java.io.Closeable, stopped: () -> Boolean, bootAfter: Boolean,
                       foregroundActivity: WeakReference<Activity>? = null, recovery: DesiredSession? = null,
                       nativeStart: CompletableFuture<ScreenAwakeCapability.Event>? = null, fromTile: Boolean = false,
                       explicitEnable: Boolean = false, recoveryForeground: RecoveryForeground? = null,
                       miuiEnableReview: MiuiEnableReview? = null) {
        worker.execute {
            var log = ""
            claim.use {
                var commandEntered = false
                var outcome = try {
                    if (stopped()) "cancelled" to "Stopped before hook execution" else {
                        requireCommand(receipt.key)
                        commandEntered = true
                        perform(p, receipt, foregroundActivity, recovery, nativeStart, explicitEnable, stopped, recoveryForeground, miuiEnableReview) { log = it }
                        if (bootAfter) PluginJobService.boot(app, p)
                        "success" to "Completed ${receipt.event}"
                    }
                } catch (e: MiuiInventoryDeferred) {
                    log = e.log
                    MIUI_INVENTORY_STATUS to MIUI_INVENTORY_REASON
                } catch (e: MiuiOrderedApplied) {
                    log = e.retainedLog
                    "success" to MIUI_ORDERED_VERIFIED
                } catch (e: MiuiOrderedRetired) {
                    log = e.retainedLog
                    "fail" to requireNotNull(e.message)
                } catch (e: PluginUnknown) {
                    log = PluginOutput(-1, e.partial).text
                    "unknown" to (e.message ?: "Unconfirmed execution")
                } catch (e: Exception) {
                    val error = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                    val status = when {
                        error is ControlCommandRevoked -> if (commandEntered) "unknown" else "cancelled"
                        error is RefreshAdmissionBlocked -> "cancelled"
                        error is ScreenAwakeCapability.RollbackUnconfirmed -> "unknown"
                        p.manifest.runtime == "native" && recovery != null &&
                            error is ScreenAwakeCapability.StartDeferred -> "cancelled"
                        else -> "fail"
                    }
                    status to (error.message ?: error.javaClass.simpleName)
                }
                if (receipt.event == "disable" && outcome.first == "fail" && p.enabled) {
                    try { PluginJobService.interval(app, p) }
                    catch (error: Exception) {
                        outcome = "fail" to "${outcome.second} Interval scheduling failed: ${error.message ?: error.javaClass.simpleName}"
                    }
                }
                synchronized(lock) {
                    // Burst continuations use a fresh claim after observing this terminal receipt.
                    if (fromTile) claim.close()
                    complete(receipt, outcome.first, outcome.second, log)
                    if (outcome.first == MIUI_INVENTORY_STATUS && !stopped()) resumeDeferredInventory(p)
                }
            }
        }
    }

    private fun confirmedRecoveryRequest(plugin: InstalledPlugin, desired: DesiredSession): Boolean {
        val recordedGeneration = db.rawQuery(
            "SELECT generation FROM receipts WHERE key=? AND id=? AND status='success' AND " +
                (if (plugin.manifest.session != null) "event IN ('enable','run','configure')" else "event IN ('enable','run')"),
            arrayOf(desired.request, plugin.manifest.id),
        ).use { if (it.moveToFirst()) it.getString(0) else return false }
        if (recordedGeneration != null) return recordedGeneration == desired.generation
        if (plugin.manifest.session == null) return false
        // Older root session receipts predate generation stamping. Their independent durable
        // owner journal binds the exact installation; a new verified restore preserves that bind
        // after retiring the old journal. Never rewrite those original receipts.
        val record = sessionRecords.getString(plugin.manifest.id, null)?.let { org.json.JSONObject(it) }
        val restored = db.rawQuery(
            "SELECT generation FROM receipts WHERE id=? AND key IN (?,?) AND event='disable' AND status='success' AND generation=?",
            arrayOf(plugin.manifest.id, desired.restoreKey, desired.serviceStopKey, desired.generation),
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        return recoveryRequestGenerationMatches(recordedGeneration, desired, true,
            record?.optString("generation"), record?.optString("nonce"), restored)
    }

    /** Called under the management lock at admission, dispatch, and publication, never as a
     * general foreground override. Only this owner's one recovery operation is excluded. */
    private fun requireRecoveryDispatch(plugin: InstalledPlugin, desired: DesiredSession, receipt: PluginReceipt,
                                        host: RecoveryForeground, publishedOwner: String? = null) {
        val current = requireNotNull(store.get(plugin.manifest.id)) { "Recovery installation removed." }
        val raw = sessionRecords.getString(plugin.manifest.id, null)
        val record = raw?.let { org.json.JSONObject(it) }
        check(record == null || record.optString("generation") == current.installationId) { "Recovery journal generation changed." }
        if (publishedOwner != null) check(record?.optString("nonce") == publishedOwner) { "Recovery owner changed." }
        val step = recoveryDispatchStep(desired, PluginRecovery.get(app, current.installationId),
            host.active, current.installationId, isApproved(current) && confirmedRecoveryRequest(current, desired),
            PluginJobService.bootCount(app), android.os.SystemClock.elapsedRealtime(), admissionHistory(plugin.manifest.id),
            current.manifest.session != null, if (publishedOwner != null) null else record?.optString("nonce"), receipt)
        check(step == if (receipt.event == "disable") RecoveryStep.RESTORE else RecoveryStep.START) {
            "Recovery admission changed."
        }
    }

    internal fun recoverDesired(activity: WeakReference<Activity>, exits: List<RecoveryExit>) =
        recoverDesired(activity, exits, null, null)

    internal fun recoverDesired(host: RecoveryForeground, exits: List<RecoveryExit>): CompletableFuture<Unit> =
        recoverDesired(null, exits, null, host)

    private fun recoverDesired(activity: WeakReference<Activity>?, exits: List<RecoveryExit>,
                               nativeInstallation: String?, host: RecoveryForeground?): CompletableFuture<Unit> {
        fun foreground(): Boolean = if (host != null) host.active else try {
            requireSessionForeground(requireNotNull(activity), requireResumed = true).get(2, java.util.concurrent.TimeUnit.SECONDS)
            true
        } catch (_: Exception) { false }

        if (!foreground()) return CompletableFuture.completedFuture(Unit)
        val pending = mutableListOf<CompletableFuture<Unit>>()
        val awaitingRoot = synchronized(lock) { reconcileDesired(activity, exits, null, nativeInstallation, host, pending) }
        if (awaitingRoot.isNotEmpty() && CapabilityAccess.pluginRootReady(app) && foreground()) {
            // Consent, owner, approval and receipts can change while root admission is pending.
            synchronized(lock) { reconcileDesired(activity, exits, awaitingRoot, null, host, pending) }
        }
        return CompletableFuture.allOf(*pending.toTypedArray()).thenApply { Unit }
    }

    private fun followRecovery(key: String, pending: MutableList<CompletableFuture<Unit>>,
                               follow: (PluginReceipt) -> CompletableFuture<Unit>) {
        val done = CompletableFuture<Unit>()
        val settled = java.util.concurrent.atomic.AtomicBoolean(false)
        pending += done
        events.request(key) { receipt ->
            if (receipt.status !in setOf("running", "waiting") && settled.compareAndSet(false, true)) {
                worker.execute {
                    try {
                        follow(receipt).whenComplete { _, failure ->
                            if (failure == null) done.complete(Unit) else done.completeExceptionally(failure)
                        }
                    } catch (failure: Exception) { done.completeExceptionally(failure) }
                }
            }
        }
    }

    private fun reconcileDesired(activity: WeakReference<Activity>?, exits: List<RecoveryExit>,
                                 rootChecked: Map<String, DesiredSession>?,
                                 nativeInstallation: String?, host: RecoveryForeground?,
                                 pending: MutableList<CompletableFuture<Unit>>): Map<String, DesiredSession> {
        val awaitingRoot = mutableMapOf<String, DesiredSession>()
        for (p in store.list()) {
            if (host != null && !host.active) break
            if (p.manifest.id in verifyingRestorations) continue
            if (nativeInstallation != null &&
                (p.installationId != nativeInstallation || p.manifest.runtime != "native")) continue
            if (rootChecked != null && p.installationId !in rootChecked) continue
            if (rootChecked == null && p.enabled && p.manifest.triggers.intervalMinutes != null &&
                isApproved(p)) {
                val history = admissionHistory(p.manifest.id)
                val enable = history.firstOrNull { it.event == "enable" && it.status == "success" }
                if (enable != null && history.none { it.revision > enable.revision &&
                        (it.event == "disable" || it.status in setOf("unknown", "waiting", "running")) })
                    PluginJobService.ensureInterval(app, p)
            }
            val desired = PluginRecovery.get(app, p.installationId) ?: continue
            if (desired.process == PluginRecovery.processId ||
                rootChecked != null && desired != rootChecked[p.installationId]) continue
            val id = p.manifest.id
            if (!confirmedRecoveryRequest(p, desired)) continue
            if (p.manifest.runtime == "native") {
                val loss = nativeProcessLossReason(exits,desired.recordedAt)
                    ?: "process_owner_lost".takeIf { android.os.Build.VERSION.SDK_INT < 30 }
                if (loss != null) recordNativeIncident(p,desired.owner,desired.request,loss)
            }
            when (exitDecision(android.os.Build.VERSION.SDK_INT, exits, desired)) {
                ExitDecision.CLEAR -> {
                    PluginRecovery.forget(app, p.installationId, desired.owner)
                    continue
                }
                ExitDecision.DEFER -> {
                    PluginRecovery.defer(app, desired)
                    continue
                }
                ExitDecision.CONTINUE -> Unit
            }
            if (sessions[id] != null || ScreenAwakeCapability.snapshot(p.installationId)?.active == true) continue
            val root = p.manifest.session != null
            if (!root && p.manifest.runtime != "native") continue
            val raw = sessionRecords.getString(id, null)
            val record = if (raw == null) null else runCatching { org.json.JSONObject(raw) }.getOrNull() ?: continue
            if (record != null && record.optString("generation") != p.installationId) continue
            val history = admissionHistory(id)
            val startKey = if (root) desired.startKey else desired.nativeStartKey(history)
            val step = desired.step(p.installationId, isApproved(p),
                PluginJobService.bootCount(app), android.os.SystemClock.elapsedRealtime(), history, root, record?.optString("nonce"),
                rootChecked = rootChecked != null)
            when (step) {
                RecoveryStep.STOP -> {
                    // This eligible foreground may arrive before the previous pre-dispatch deferral settles.
                    if (!root && history.any { it.key == startKey && it.event in setOf("enable", "run") && it.status == "running" }) {
                        followRecovery(startKey, pending) { settled ->
                            if (settled.status == "cancelled") recoverDesired(activity, exits, p.installationId, host)
                            else CompletableFuture.completedFuture(Unit)
                        }
                    }
                }
                RecoveryStep.START -> {
                    followRecovery(startKey, pending) { CompletableFuture.completedFuture(Unit) }
                    val event = if (root) "enable" else desired.nativeStartEvent(history)
                    submit(id, event, startKey, null, { false }, activity, recovery = desired, recoveryForeground = host) {}
                }
                RecoveryStep.CHECK_ROOT -> awaitingRoot[p.installationId] = desired
                RecoveryStep.RESTORE -> {
                    followRecovery(desired.restoreKey, pending) { settled ->
                        if (settled.status == "success") recoverDesired(activity, exits, null, host)
                        else CompletableFuture.completedFuture(Unit)
                    }
                    submit(id, "disable", desired.restoreKey, null, { false }, activity, recovery = desired, recoveryForeground = host) {}
                }
            }
        }
        return awaitingRoot
    }

    private fun recoverSessions() {
        if (sessionsRecovered) return
        sessionsRecovered = true
        for ((id, value) in sessionRecords.all) {
            if (!PluginManifest.validId(id)) continue
            val record = runCatching { org.json.JSONObject(value as String) }.getOrNull()
            val nonce = record?.optString("nonce").orEmpty()
            val key = "@session/$nonce/lost/$id"
            val last = latest(id)
            // A disable receipt can predate this owner or describe an inspected owner retained
            // during successor startup. Keep the handle available for explicit reconciliation.
            if (status(key) == null && last?.status != "unknown") {
                val cause = SessionLossDiagnostics.capture(app, record) { store.get(id)?.installationId }
                val loss = sessionReceipt(id, key, "unknown", "Session owner was lost. Restoration is unconfirmed.")
                SessionLossDiagnostics.recordNewLoss(db, loss, cause)
            }
        }
    }

    private fun sessionReceipt(id: String, key: String, state: String, summary: String, log: String = ""): PluginReceipt {
        val receipt = PluginReceipt(key, id, "disable", "running", summary, nextRevision())
        db.insertOrThrow("receipts", null, ContentValues().apply {
            put("key", key); put("id", id); put("event", "disable"); put("status", "running")
            put("message", summary); put("revision", receipt.revision)
        })
        return complete(receipt, state, summary, log)
    }

    private fun submitSession(p: InstalledPlugin, receipt: PluginReceipt, generation: String?,
                              activity: WeakReference<Activity>?, tile: TileExecution?, recovery: DesiredSession?,
                              recoveryForeground: RecoveryForeground?,
                              reject: (String) -> PluginReceipt = { complete(receipt, "fail", it) }): PluginReceipt {
        val id = p.manifest.id
        val live = sessions[id]
        try {
            requireCommand(receipt.key)
            check(id !in verifyingRestorations) { "Wait for Battery restoration verification." }
            check(tile == null || tile.installationId == p.installationId) { "Tile installation changed." }
            check(generation == null) { "Foreground sessions cannot run from automatic triggers." }
            check(isApproved(p)) { "Review this installation in injector before execution" }
            if (receipt.event == "enable" && p.manifest.hooks.enable == null)
                p.manifest.validateSettingsContract(enabling = true)
            db.update("receipts", ContentValues().apply { put("generation", p.installationId) }, "key=?", arrayOf(receipt.key))
            if (recoveryForeground != null) requireRecoveryDispatch(p, requireNotNull(recovery), receipt, recoveryForeground)
            if (live != null) check(live.plugin.installationId == p.installationId) { "Session installation changed." }
            // Persistence failure belongs to this admitted request's terminal receipt.
            if (receipt.event == "disable" && recovery == null)
                PluginRecovery.forget(app, p.installationId, null)
            if (receipt.event == "disable" && live != null) {
                live.stops.add(receipt)
                live.stopped.set(true)
                live.supervisor?.stop()
                if (!live.dispatched) PluginSessionService.release(app, live.nonce)
                events.emit(snapshot(id), receipt)
                return receipt
            }
            if (receipt.event == "enable" && live != null) {
                // Revocation sets the stop fence under the same monitor. Check and intent
                // update must be indivisible so an earlier Stop cannot kill an accepted reuse.
                val ready = synchronized(PluginRecovery) {
                    requirePluginAdmission(!live.stopped.get(), "Session is stopping.")
                    if (live.ready) PluginRecovery.remember(app, p.installationId, live.nonce, receipt.key, 0)
                    else live.starts.add(receipt)
                    live.ready
                }
                if (ready) return complete(receipt, "success", "Session is active.")
                events.emit(snapshot(id), receipt)
                return receipt
            }
            if (receipt.event == "disable") {
                val raw = sessionRecords.getString(id, null)
                check(raw != null) { "No owned session receipt is available to confirm restoration." }
                val record = org.json.JSONObject(raw)
                check(record.getString("generation") == p.installationId) { "Session installation changed." }
                val claim = store.claimRun(id)
                val inspect = tile != null && tileHasUnknown(id)
                sessionWorkers.execute { restoreLostSession(p, receipt, record.getString("nonce"), claim, inspect,
                    rootChecked = receipt.key == recovery?.restoreKey, recovery = recovery, recoveryForeground = recoveryForeground) }
                events.emit(snapshot(id), receipt)
                return receipt
            }
            requirePluginAdmission(activity != null || tile != null || recoveryForeground != null, "Open injector to start this session.")
            var inspectNonce: String? = null
            if (live == null) {
                check(receipt.event == "enable") { "Enable this foreground session first." }
                val raw = sessionRecords.getString(id, null)
                if (raw != null || p.enabled || tileHasUnknown(id)) {
                    val record = raw?.let { org.json.JSONObject(it) }
                    check(canInspectSession(p, live) && record?.optString("generation") == p.installationId) {
                        "No matching session evidence is available to confirm restoration."
                    }
                    inspectNonce = requireNotNull(record).getString("nonce")
                }
            } else requirePluginAdmission(receipt.event == "run" && live.ready && !live.stopped.get(), "Session is busy.")
            val claim = store.claimRun(id)
            if (tile != null && store.get(id)?.installationId != tile.installationId) {
                claim.close()
                error("Tile installation changed.")
            }
            val slot = SessionRun(p, receipt, activity, claim, live, inspectNonce, recovery != null,
                recoveryIntent = recovery, recoveryForeground = recoveryForeground)
            sessions[id] = slot
            if (live != null) { live.stopped.set(true); live.supervisor?.stop() }
            events.emit(snapshot(id), receipt)
            // Request the existing notification service while SystemUI's click allowance is fresh.
            val tileService = if (tile != null) acquireSessionService(slot) else null
            sessionWorkers.execute { runSession(slot, tileService) }
            return receipt
        } catch (error: Exception) {
            if (error is PluginBusy || error is PluginAdmissionBlocked) return complete(receipt,"cancelled",error.message ?: "Plugin is busy")
            return reject(error.message ?: "Cannot start session.")
        }
    }

    // Read the initiating Activity's current window on the main thread, including after staging.
    private fun checkSessionWindow(activity: Activity?, requireResumed: Boolean) {
        check(activity?.isSessionWindowUsable(requireResumed) == true) { "Open injector to start this session." }
    }

    private fun requireSessionForeground(activity: WeakReference<Activity>, requireResumed: Boolean): CompletableFuture<Unit> {
        val result = CompletableFuture<Unit>()
        main.post {
            try {
                checkSessionWindow(activity.get(), requireResumed)
                result.complete(Unit)
            } catch (error: Exception) { result.completeExceptionally(error) }
        }
        return result
    }

    private fun acquireSessionService(slot: SessionRun): CompletableFuture<Unit> {
        val p = slot.plugin
        val id = p.manifest.id
        return PluginSessionService.acquire(app, slot.nonce, p.manifest.name) { serviceDestroyed ->
            if (!serviceDestroyed) PluginRecovery.forget(app, p.installationId, slot.nonce)
            sessionWorkers.execute {
                synchronized(lock) {
                    // A delayed notification/service callback cannot stop its replacement.
                    if (sessions[id] === slot) {
                        val desired = if (serviceDestroyed) PluginRecovery.get(app, p.installationId) else null
                        if (desired?.owner == slot.nonce) {
                            submit(id, "disable", desired.serviceStopKey, null, { false }, recovery = desired) {}
                        } else disable(id, "@session/" + slot.nonce + "/notification-stop")
                    }
                }
            }
        }
    }

    private fun runSession(slot: SessionRun, tileService: CompletableFuture<Unit>?) {
        val p = slot.plugin
        val id = p.manifest.id
        var priorRestored = slot.inspectNonce == null
        var blockedByActiveOwner = false
        var end = PluginSessionSupervisor.End(priorRestored, null,
            if (priorRestored) "Stopped before hook execution." else "Previous restoration is unconfirmed.", "")
        var startupError: String? = null
        var revokedBeforeDispatch = false
        try {
            requireCommand(slot.requestKey)
            slot.previous?.let { previous ->
                val restored = previous.terminal.get(30, java.util.concurrent.TimeUnit.SECONDS)
                if (!restored.restored) throw PluginUnknown(restored.summary, restored.log.toByteArray())
                synchronized(lock) { store.setEnabled(id, false) }
            }
            if (slot.stopped.get()) return
            if (slot.recoveryForeground != null) synchronized(lock) {
                requireRecoveryDispatch(p, requireNotNull(slot.recoveryIntent), requireNotNull(status(slot.requestKey)), slot.recoveryForeground)
            } else if (tileService == null)
                requireSessionForeground(requireNotNull(slot.activity), slot.recoveryRootChecked).get(15, java.util.concurrent.TimeUnit.SECONDS)
            (tileService ?: acquireSessionService(slot)).get(15, java.util.concurrent.TimeUnit.SECONDS)
            if (slot.stopped.get()) return
            check(slot.recoveryRootChecked || CapabilityAccess.pluginRootReady(app)) { "Previously authorized root is unavailable." }
            slot.inspectNonce?.let { nonce ->
                reconcileSession(p, nonce, null)
                priorRestored = true
                end = PluginSessionSupervisor.End(true, 0, "Previous controller restoration verified.", "")
            }
            if (slot.stopped.get()) return
            requireCommand(slot.requestKey)
            val archive = File.createTempFile("plugin-session-", ".zip", app.cacheDir)
            try {
                PluginProcess.archive(p.directory, archive)
                val staged = PluginProcess.stageOnly(archive, p.installationId, p.stateDirectory.name, slot.stopped::get)
                check(staged.code == 0) { "Session staging failed." }
            } finally { archive.delete() }
            if (slot.stopped.get()) return
            if (slot.recoveryForeground != null) synchronized(lock) {
                requireRecoveryDispatch(p, requireNotNull(slot.recoveryIntent), requireNotNull(status(slot.requestKey)), slot.recoveryForeground)
            } else if (tileService == null)
                requireSessionForeground(requireNotNull(slot.activity), slot.recoveryRootChecked).get(15, java.util.concurrent.TimeUnit.SECONDS)
            val inputs = slot.settingsInputs ?: PluginInputs.load(p).toString()
            synchronized(lock) {
                if (slot.stopped.get()) return
                check(store.get(id)?.installationId == p.installationId) { "Session installation changed." }
                if (slot.recoveryForeground != null)
                    requireRecoveryDispatch(p, requireNotNull(slot.recoveryIntent), requireNotNull(status(slot.requestKey)), slot.recoveryForeground)
                if (slot.settingsStarted != null) check(isApproved(p)) { "Settings admission changed." }
                requireCommand(slot.requestKey)
                val record = org.json.JSONObject().put("nonce", slot.nonce).put("generation", p.installationId)
                    .put("request", slot.requestKey).put("inputSha256", catalogDigest(inputs.toByteArray()))
                SessionLossDiagnostics.stampNewOwner(record)
                SessionOwnerRecord.publish(sessionRecords.getString(id, null), slot.inspectNonce, p.installationId,
                    record.toString()) { value ->
                    sessionRecords.edit().putString(id, value).commit()
                }
                end = PluginSessionSupervisor.End(false, null, "Session restoration is unconfirmed.", "")
                slot.dispatched = true
            }
            // No journal/global lock is held during launch or pipe I/O.
            requireCommand(slot.requestKey)
            val process = PluginProcess.session(p.installationId, p.stateDirectory.name, requireNotNull(p.manifest.session).hook,
                slot.nonce, inputs, p.manifest.runtime)
            val supervisor = synchronized(lock) {
                PluginSessionSupervisor(process, slot.nonce, slot.stopped.get()).also { slot.supervisor = it }
            }
            supervisor.ready.get()
            synchronized(lock) {
                if (!slot.stopped.get() && !supervisor.terminal.isDone && sessions[id] === slot) {
                    if (slot.recoveryForeground != null)
                        requireRecoveryDispatch(p, requireNotNull(slot.recoveryIntent), requireNotNull(status(slot.requestKey)),
                            slot.recoveryForeground, publishedOwner = slot.nonce)
                    val request = slot.starts.lastOrNull()?.key ?: slot.requestKey
                    PluginRecovery.publishSuccessor(app, slot.recoveryIntent, slot.recoveryForeground, slot.nonce, request,
                        stop = { slot.stopped.set(true); slot.supervisor?.stop(); Unit }) {
                        PluginRecovery.remember(app, p.installationId, slot.nonce, request, 0)
                        store.setEnabled(id, true)
                        slot.ready = true
                        slot.claim.close()
                        slot.startRequests.ready { if (status(it.key)?.status == "running") complete(it, "success", "Session started.") }
                    }
                }
            }
            slot.claim.close()
            end = supervisor.terminal.get()
        } catch (failure: Exception) {
            val error = (failure as? java.util.concurrent.ExecutionException)?.cause ?: failure
            revokedBeforeDispatch = error is ControlCommandRevoked && !slot.dispatched && slot.previous == null
            blockedByActiveOwner = error is SessionStillActive
            startupError = if (error is java.util.concurrent.TimeoutException) "Session startup timed out."
                else error.message ?: error.javaClass.simpleName
            val supervisor = slot.supervisor
            end = if (supervisor != null) supervisor.stop().get()
                else if (!priorRestored || slot.dispatched || error is PluginUnknown)
                    PluginSessionSupervisor.End(false, null, startupError, (error as? PluginUnknown)?.partial?.toString(Charsets.UTF_8).orEmpty())
                else PluginSessionSupervisor.End(true, 0, startupError, "")
        } finally {
            // A failed successor must wake its settings caller before waiting for publication cleanup.
            slot.settingsStarted?.completeExceptionally(if (end.restored)
                IllegalStateException(startupError ?: end.summary)
                else PluginUnknown(end.summary, end.log.toByteArray(Charsets.UTF_8)))
            // Record confirmed restoration after any in-flight CONFIG has received its own outcome.
            synchronized(lock) { slot.settings }?.join()
            runCatching { slot.claim.close() }
            PluginSessionService.release(app, slot.nonce)
            try {
                synchronized(lock) {
                    val current = sessions[id] === slot
                    val replacing = sessions[id]?.previous === slot
                    if ((current || replacing) && end.restored && (slot.dispatched || slot.previous != null))
                        store.setEnabled(id, false)
                    slot.startRequests.finish { request ->
                        if (status(request.key)?.status == "running") complete(request,
                            if (blockedByActiveOwner) "fail" else if (!end.restored) "unknown" else if (revokedBeforeDispatch || slot.stopped.get()) "cancelled" else "fail",
                            startupError ?: end.summary, end.log)
                    }
                    slot.stops.forEach { complete(it, if (end.restored) "success" else "unknown", end.summary, end.log) }
                    if (slot.ready && slot.stops.isEmpty())
                        sessionReceipt(id, "@session/" + slot.nonce + "/end",
                            if (!end.restored) "unknown" else if (slot.stopped.get() || tileHasUnknown(id)) "success" else "fail",
                            if (!end.restored) end.summary else if (slot.stopped.get()) "Session ended and restored."
                            else "Session ended unexpectedly; original state was restored.", end.log)
                    if (end.restored) {
                        val restoredNonce = if (slot.dispatched) slot.nonce else slot.inspectNonce
                        if (restoredNonce != null) clearSessionRecord(id, restoredNonce, p.installationId)
                    }
                    if (current) { sessions.remove(id); notifyStateChanged(id) }
                }
            } catch (error: Exception) {
                end = end.copy(restored = false, summary = "Could not record session restoration: " + error.message)
                synchronized(lock) {
                    if (sessions[id] === slot) sessions.remove(id)
                    (slot.starts + slot.stops).forEach { request ->
                        if (status(request.key)?.status == "running")
                            runCatching { complete(request, "unknown", end.summary, end.log) }
                    }
                }
            } finally { slot.terminal.complete(end) }
        }
    }

    private fun canInspectSession(plugin: InstalledPlugin, live: SessionRun?): Boolean =
        plugin.manifest.hooks.inspect != null || (live == null && BatteryRestorationInspection.supports(plugin) &&
            PluginRecovery.get(app, plugin.installationId) == null)

    /** Inspect the previously staged worker without launching a monitor or issuing a restore. */
    private fun reconcileSession(plugin: InstalledPlugin, nonce: String, live: SessionRun?): Boolean {
        val observed = PluginProcess.inspectSession(plugin, nonce)
        val id = plugin.manifest.id
        return synchronized(lock) {
            check(store.get(id)?.installationId == plugin.installationId)
            val record = sessionRecords.getString(id, null)?.let { org.json.JSONObject(it) }
            check(record?.optString("generation") == plugin.installationId && record.optString("nonce") == nonce) {
                "Session ownership changed during inspection."
            }
            if (live != null) check(sessions[id] === live && live.nonce == nonce && live.ready && !live.stopped.get()) {
                "Session ownership changed during inspection."
            }
            observed.reconcile(live != null) {
                store.setEnabled(id, false)
                sessionReceipt(id, "@session/$nonce/inspected/${java.util.UUID.randomUUID()}",
                    "success", "Controller restoration verified.")
            }
        }
    }

    private fun clearSessionRecord(id: String, nonce: String, generation: String? = store.get(id)?.installationId) {
        SessionOwnerRecord.clear(sessionRecords.getString(id, null), nonce, generation) { value ->
            sessionRecords.edit().putString(id, value).commit()
        }
    }

    private fun finishSettingsOrRestore(plugin: InstalledPlugin, restoredNonce: String?, receipt: PluginReceipt,
                                        status: String, summary: String, log: String = "") = synchronized(lock) {
        SessionOwnerRecord.finish(restoredNonce, { complete(receipt, status, summary, log) }, retire = { nonce ->
            // The receipt is durable. A retained handle can be inspected again if retirement fails.
            try { clearSessionRecord(receipt.id, nonce, plugin.installationId) } catch (error: Exception) {
                android.util.Log.w("PluginRuntime", "Could not retire restored session record", error)
            }
        }, publishState = { notifyStateChanged(receipt.id) })
    }

    internal object SessionOwnerRecord {
        fun finish(restoredNonce: String?, recordReceipt: () -> PluginReceipt, retire: (String) -> Unit,
                   publishState: () -> Unit = {}) {
            val terminal = recordReceipt()
            if (restoredNonce != null && terminal.status in setOf("success", "fail", "cancelled")) {
                retire(restoredNonce)
                publishState()
            }
        }

        private fun matches(raw: String?, nonce: String, generation: String?): Boolean {
            val record = raw?.let { org.json.JSONObject(it) } ?: return false
            return record.optString("nonce") == nonce && record.optString("generation") == generation
        }

        fun publish(prior: String?, inspectedNonce: String?, generation: String, successor: String,
                    commit: (String?) -> Boolean) {
            check(if (inspectedNonce == null) prior == null else matches(prior, inspectedNonce, generation)) {
                "Session ownership changed before startup."
            }
            if (!commit(successor)) {
                // A failed commit can still replace the in-memory value.
                if (!commit(prior)) throw PluginUnknown("Could not preserve previous session ownership.")
                error("Could not record session ownership.")
            }
        }

        fun clear(raw: String?, nonce: String, generation: String?, commit: (String?) -> Boolean) {
            if (matches(raw, nonce, generation) && !commit(null)) {
                commit(raw)
                error("Could not record session restoration.")
            }
        }
    }

    private fun restoreLostSession(p: InstalledPlugin, receipt: PluginReceipt, nonce: String, claim: java.io.Closeable,
                                   inspect: Boolean, rootChecked: Boolean, recovery: DesiredSession? = null,
                                   recoveryForeground: RecoveryForeground? = null) {
        var log = ""
        claim.use {
            try {
                requireCommand(receipt.key)
                check(store.get(p.manifest.id)?.installationId == p.installationId) { "Installation changed." }
                check(rootChecked || CapabilityAccess.pluginRootReady(app)) { "Previously authorized root is unavailable." }
                // Only an explicit stop may retire a previous boot's recorded
                // owner. Never turn this observation into a restoration proof.
                if (recovery == null && recoveryForeground == null && PluginProcess.newBootBaseline(p, nonce)) {
                    synchronized(lock) {
                        requireCommand(receipt.key)
                        val id = p.manifest.id
                        val current = checkNotNull(store.get(id))
                        val owner = org.json.JSONObject(checkNotNull(sessionRecords.getString(id, null)))
                        check(current.installationId == p.installationId && isApproved(current) &&
                            owner.getString("generation") == p.installationId && owner.getString("nonce") == nonce &&
                            sessions[id] == null && PluginRecovery.restorationRecord(app, p.installationId) == null &&
                            pendingUpdate(id) == null && latest(id)?.revision == receipt.revision) {
                            "Battery ownership changed during baseline verification."
                        }
                        store.setEnabled(id, false)
                        finishSettingsOrRestore(p, nonce, receipt, "success",
                            "New boot baseline verified. Previous session restoration remains unconfirmed.")
                    }
                    return
                }
                if (inspect) {
                    reconcileSession(p, nonce, null)
                    synchronized(lock) {
                        finishSettingsOrRestore(p, nonce, receipt, "success", "Controller restoration verified.")
                        claim.close()
                    }
                    return
                }
                val archive = File.createTempFile("plugin-session-restore-", ".zip", app.cacheDir)
                val output = try {
                    PluginProcess.archive(p.directory, archive)
                    if (recoveryForeground != null) synchronized(lock) {
                        requireRecoveryDispatch(p, requireNotNull(recovery), receipt, recoveryForeground)
                    }
                    requireCommand(receipt.key)
                    PluginProcess.restoreSession(archive, p.installationId, p.stateDirectory.name,
                        requireNotNull(p.manifest.hooks.disable), nonce, PluginInputs.load(p).toString(), p.manifest.runtime)
                } finally { archive.delete() }
                log = output.text
                if (output.code != 0 || output.text.lineSequence().count { it == "RESTORED $nonce" } != 1)
                    throw PluginUnknown("Session restoration was not acknowledged.", output.bytes)
                synchronized(lock) {
                    check(store.get(p.manifest.id)?.installationId == p.installationId)
                    store.setEnabled(p.manifest.id, false)
                    finishSettingsOrRestore(p, nonce, receipt, "success", "Session restored.", log)
                    claim.close()
                }
            } catch (failure: Exception) {
                complete(receipt, when (failure) {
                    is ControlCommandRevoked -> "cancelled"
                    is SessionStillActive -> "fail"
                    else -> "unknown"
                }, failure.message ?: "Session restoration is unconfirmed.",
                    (failure as? PluginUnknown)?.partial?.toString(Charsets.UTF_8) ?: log)
            }
        }
    }

    private fun cancelWaitingTriggers(id: String) {
        val waiting = db.rawQuery("SELECT * FROM receipts WHERE id=? AND status='waiting'", arrayOf(id)).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.receipt()) }
        }
        waiting.forEach { complete(it, "cancelled", "Waiting request cancelled before dispatch") }
    }

    private data class OrderedReply(val code: Int, val stdout: String, val log: String, val attempt: String)

    /** Dedicated continuation; never resubmits an old unknown receipt or grants a new permission. */
    private fun performLocalMiuiOrderedEnable(plugin: InstalledPlugin, receipt: PluginReceipt,
                                              explicit: Boolean, stopped: () -> Boolean): Boolean {
        if (plugin.manifest.id != MIUI_RETENTION_ID) return false
        val publication = synchronized(lock) { codePublicationForGeneration(plugin.installationId) } ?: return false
        // Completion belongs to this exact lineage, not to the current ON/OFF presentation.
        // A later ordinary Disable must not route its next Enable back into pending recovery.
        if (synchronized(lock) { orderedCoveredKeys(MIUI_RETENTION_ID).isNotEmpty() }) return false
        check(explicit) { "Pending MIUI recovery requires an explicit Enable." }
        val b = publication.binding
        val cache = app.cacheDir.canonicalFile
        val journal = LocalMiuiOrderedEnableJournal(db)
        fun path(): List<LocalMiuiOrderedEnableReservation> = journal.read()?.let {
            check(it.binding == b); journal.lineage(it)
        }.orEmpty()
        fun requireAdmission() = synchronized(lock) {
            check(!stopped()) { "Enable stopped before dispatch." }
            val transactions = path().map { it.transactionId }.toSet()
            val registered = db.rawQuery("SELECT key,transaction_id,applied FROM local_miui_ordered_attempts WHERE generation=?",
                arrayOf(plugin.installationId)).use { rows -> buildList {
                while (rows.moveToNext()) if (rows.getString(1) in transactions)
                    add(rows.getString(0) to (rows.getInt(2) == 1))
            } }
            check(store.get(MIUI_RETENTION_ID) == plugin && plugin.enabled &&
                (plugin.refreshSuppressed || registered.any { it.second }) &&
                pendingUpdate(MIUI_RETENTION_ID) == null && pendingCodePublicationKey(MIUI_RETENTION_ID) == null &&
                localMiuiRecoveryKey(MIUI_RETENTION_ID) == null && sessions[MIUI_RETENTION_ID] == null &&
                !sessionRecords.contains(MIUI_RETENTION_ID) && PluginRecovery.get(app, plugin.installationId) == null)
            val pin = requireCodeArtifact(plugin, publication)
            requireCodePredecessorReceipt(b)
            val own = requireNotNull(status(receipt.key))
            check(own.id == MIUI_RETENTION_ID && own.event == "enable" && own.status == "running" && own.generation == plugin.installationId)
            val resumable = registered.map { it.first }.filter { key ->
                status(key)?.let { it.id == MIUI_RETENTION_ID && it.generation == plugin.installationId &&
                    it.event == "enable" && it.status in setOf("unknown", "fail") } == true
            }.toSet()
            replacementReceiptBlock(admissionHistory(MIUI_RETENTION_ID).filter {
                it.key != receipt.key && it.key != b.predecessorKey && it.key !in resumable
            }, true, true)?.let { error(it) }
            pin
        }
        val root = synchronized(lock) {
            requireAdmission()
            db.execSQL("PRAGMA synchronous=FULL")
            journal.reserve(b) { java.util.UUID.randomUUID().toString() }
        }
        check(codeRepairRootReady()) { "Previously authorized root is unavailable." }
        // Revoke only registered fixed-shape files in this app's canonical cache. FD8/9 still fence live workers.
        synchronized(lock) {
            db.rawQuery("SELECT permit FROM local_miui_ordered_attempts WHERE generation=?", arrayOf(plugin.installationId)).use { rows ->
                while (rows.moveToNext()) {
                    val old = File(rows.getString(0))
                    check(old.parentFile == cache && old.name.matches(Regex("miui-ordered-[0-9a-f-]{36}\\.permit")))
                    java.nio.file.Files.deleteIfExists(old.toPath())
                }
            }
        }
        fun invoke(record: LocalMiuiOrderedEnableReservation, continuation: LocalMiuiOrderedContinuation? = null,
                   inspectRetired: Boolean = false): OrderedReply {
            val pin = requireAdmission()
            val attempt = java.util.UUID.randomUUID().toString()
            val permit = File(cache, "miui-ordered-$attempt.permit")
            synchronized(lock) {
                db.insertOrThrow("local_miui_ordered_attempts", null, ContentValues().apply {
                    put("attempt_id", attempt); put("key", receipt.key); put("transaction_id", record.transactionId)
                    put("generation", plugin.installationId); put("permit", permit.absolutePath); put("applied", 0)
                })
            }
            val stderr = File.createTempFile("miui-ordered-diagnostic-", ".log", cache)
            try {
                val bytes = localMiuiOrderedPermit(record, attempt, continuation)
                java.nio.file.Files.newOutputStream(permit.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE).use { it.write(bytes) }
                java.io.RandomAccessFile(permit, "rw").use { it.fd.sync() }
                java.nio.file.Files.setPosixFilePermissions(permit.toPath(), setOf(java.nio.file.attribute.PosixFilePermission.OWNER_READ))
                val builder = ProcessBuilder("su", "-c", localMiuiOrderedScript(plugin, pin, record, attempt, permit, continuation, inspectRetired))
                val output = collectCodeRepair(builder, stderr) { process ->
                    requireAdmission()
                    requireCommand(receipt.key)
                    process.start()
                }
                val diagnostics = stderr.inputStream().use { it.readPrefixBytes(1024 * 1024) }.toString(Charsets.UTF_8)
                requireAdmission()
                return OrderedReply(output.code, output.text, output.text + diagnostics, attempt)
            } finally {
                java.nio.file.Files.deleteIfExists(permit.toPath())
                stderr.delete()
            }
        }
        fun suffix(record: LocalMiuiOrderedEnableReservation, attempt: String) =
            "$attempt ${b.boot} ${b.generation} ${b.predecessorOperationId} ${record.transactionId} ${b.journalSha256} ${b.migrationSha256}"
        fun isApplied(record: LocalMiuiOrderedEnableReservation, reply: OrderedReply) =
            reply.code == 0 && reply.stdout == "ORDERED_ENABLE_APPLIED1 ${suffix(record, reply.attempt)}\n"
        fun isRetired(record: LocalMiuiOrderedEnableReservation, reply: OrderedReply) =
            reply.code == 76 && reply.stdout == "ORDERED_ENABLE_RETIRED1 ${suffix(record, reply.attempt)}\n"
        fun unknown(log: String): Nothing = throw PluginUnknown("Ordered Enable did not return a bound verified result.", log.toByteArray(Charsets.UTF_8))
        var members = synchronized(lock) { journal.lineage(root) }
        var active = members.last()
        val storedPhase = if (members.size == 1) null else journal.child(members[members.lastIndex - 1])
        var reply = invoke(active, storedPhase)
        var retained = reply.log
        if (isRetired(active, reply)) {
            // One new continuation per explicit ON. Never classify an uncertain child or fall back after ordinary dispatch.
            val observation = invoke(active, inspectRetired = true)
            retained += observation.log
            val prefix = "ORDERED_ENABLE_DISPOSITION1 ${suffix(active, observation.attempt)} "
            if (observation.code != 0 || !observation.stdout.startsWith(prefix) ||
                !observation.stdout.endsWith("\n") || observation.stdout.count { it == '\n' } != 1) unknown(retained)
            val fields = observation.stdout.removePrefix(prefix).dropLast(1).split(' ')
            val disposition = runCatching {
                require(fields.size == 3)
                LocalMiuiRetiredDisposition(LocalMiuiRetiredPhase.valueOf(fields[0]), fields[1], fields[2])
            }.getOrElse { unknown(retained) }
            val continuation = synchronized(lock) {
                requireAdmission()
                journal.reserveChild(active, disposition) { java.util.UUID.randomUUID().toString() }
            }
            active = continuation.child
            reply = invoke(active, continuation)
            retained += reply.log
            if (isRetired(active, reply)) throw MiuiOrderedRetired(retained)
        }
        if (!isApplied(active, reply)) unknown(retained)
        requireAdmission()
        synchronized(lock) {
            check(db.update("local_miui_ordered_attempts", ContentValues().apply { put("applied", 1) },
                "attempt_id=? AND key=? AND transaction_id=?", arrayOf(reply.attempt, receipt.key, active.transactionId)) == 1)
            store.setEnabled(MIUI_RETENTION_ID, true)
            store.resumeRefresh(plugin)
            PluginJobService.interval(app, requireNotNull(store.get(MIUI_RETENTION_ID)))
        }
        throw MiuiOrderedApplied(retained)
    }

    private fun perform(plugin: InstalledPlugin, receipt: PluginReceipt, foregroundActivity: WeakReference<Activity>? = null,
                        recovery: DesiredSession? = null,
                        nativeStart: CompletableFuture<ScreenAwakeCapability.Event>? = null,
                        explicitEnable: Boolean,
                        stopped: () -> Boolean,
                        recoveryForeground: RecoveryForeground? = null,
                        miuiEnableReview: MiuiEnableReview? = null,
                        capture: (String) -> Unit) {
        val event = receipt.event
        val m = plugin.manifest
        if (event == "enable" && performLocalMiuiOrderedEnable(plugin, receipt, explicitEnable, stopped)) return
        if (recoveryForeground != null) synchronized(lock) {
            requireRecoveryDispatch(plugin, requireNotNull(recovery), receipt, recoveryForeground)
        }
        if (event == "run" && m.liveUpdate != null && (m.triggers.boot || m.triggers.intervalMinutes != null))
            check(store.allowsRefresh(plugin, plugin.installationId)) { "Enable the plugin before refreshing it." }
        val reconcileMiuiEnable = miuiEnableReview?.let { requireMiuiEnableReview(plugin, receipt, it) } == true
        if (event == "enable" && plugin.enabled && !store.refreshSuppressed(plugin) && !reconcileMiuiEnable &&
            !(m.inspectsSessionlessSettings && tileHasUnknown(m.id))) {
            if (m.runtime != "native") { PluginJobService.interval(app, plugin); return }
            if (nativeStart == null) synchronized(lock) {
                synchronized(PluginRecovery) {
                    val active = ScreenAwakeCapability.snapshot(plugin.installationId)
                    // Record this Enable against the existing lease so a later end uses its newest receipt.
                    if (active != null) {
                        ScreenAwakeCapability.requireConfirmedOwner(plugin.installationId, active.sessionId)
                        if (PluginRecovery.reuseNative(app, receipt.key, active)) return
                    }
                }
            }
        }
        if (event == "disable") {
            synchronized(lock) {
                val waitingOnly = !plugin.enabled && pendingEnable(m.id) != null
                cancelWaitingTriggers(m.id)
                PluginJobService.cancel(app, m.id)
                if (waitingOnly && !(m.inspectsSessionlessSettings && tileHasUnknown(m.id))) return
            }
        }
        val hook = when (event) {
            "enable" -> m.hooks.enable
            "disable" -> m.hooks.disable
            else -> requireNotNull(m.hooks.run) { "No run hook declared" }
        }
        if (hook != null && m.runtime == "native") {
            val action = PluginNativeAction.read(plugin.directory, m, hook, event)
            val result = if (action.operation == "release") {
                ScreenAwakeCapability.release(plugin.installationId) { requireCommand(receipt.key) }.get()
            } else {
                val acquired = nativeStart ?: run {
                    val inputs = PluginInputs.loadValues(plugin)
                    val duration = recovery?.nativeDuration ?: if (recovery?.deadline == 0L) "indefinite"
                        else inputs.getValue(requireNotNull(action.durationInput)) as String
                    val behavior = recovery?.screenOffBehavior ?: action.screenOffBehavior(inputs)
                    val beforeDispatch = Runnable {
                        requireCommand(receipt.key)
                        val activity = foregroundActivity?.get()
                        if (recoveryForeground != null) {
                            // Main-thread callback must not wait for the runtime lock. Admission
                            // was checked on the worker and is checked again before publication.
                            check(recoveryForeground.active && PluginRecovery.get(app, plugin.installationId) == recovery &&
                                store.get(m.id)?.installationId == plugin.installationId && isApproved(plugin)) {
                                "Recovery admission changed."
                            }
                        } else if (recovery == null) {
                            checkSessionWindow(activity, requireResumed = false)
                        } else if (activity?.isSessionWindowUsable(requireResumed = true) != true) {
                            throw ScreenAwakeCapability.StartDeferred("Open injector to start this session.")
                        }
                    }
                    if (recoveryForeground != null && recovery != null)
                        ScreenAwakeCapability.recover(app, plugin.installationId, recovery.owner, duration, recovery.deadline,
                            behavior, recovery.pausedRemainingMs ?: -1, beforeDispatch)
                    else ScreenAwakeCapability.acquire(app, plugin.installationId, duration, recovery?.deadline ?: 0L,
                        behavior, recovery?.pausedRemainingMs ?: -1, beforeDispatch)
                }
                acquired.get()
            }
            if (result.active) {
                ScreenAwakeCapability.commitAcquisition(app, result) {
                    synchronized(lock) {
                        if (recoveryForeground != null)
                            requireRecoveryDispatch(plugin, requireNotNull(recovery), receipt, recoveryForeground)
                        val disabled = listReceipts(m.id).any { it.event == "disable" && it.revision > receipt.revision }
                        PluginRecovery.publishSuccessor(app, recovery, recoveryForeground, result.sessionId, receipt.key,
                            stop = { ScreenAwakeCapability.releaseOwned(plugin.installationId, result.sessionId); Unit }) {
                            ScreenAwakeCapability.requireConfirmedOwner(result.installationId, result.sessionId)
                            val active = ScreenAwakeCapability.snapshot(plugin.installationId)
                            if (active == null || active.sessionId != result.sessionId) {
                                result.endReason()?.let(capture)
                                error("Screen-awake session ended before acquisition completed.")
                            }
                            check(!disabled) { "Screen-awake start cancelled by Disable." }
                            PluginRecovery.rememberNative(app, receipt.key, active)
                            store.setEnabled(m.id, true)
                        }
                    }
                }
            } else {
                synchronized(lock) { store.setEnabled(m.id, false) }
            }
            return
        }
        if (hook != null) {
            var enteredMiuiDispatch = false
            val beforeDispatch: (() -> Unit)? = if (reconcileMiuiEnable) ({
                checkMiuiEnableAdmission(!stopped()) { "Enable stopped before dispatch." }
                checkMiuiEnableAdmission(requireMiuiEnableReview(plugin, receipt, requireNotNull(miuiEnableReview))) {
                    "MIUI controller history no longer requires reconciliation."
                }
                enteredMiuiDispatch = true
            }) else null
            val output = try {
                runHook(plugin, hook, event, PluginInputs.load(plugin).toString(), receipt.key, explicitEnable, stopped, beforeDispatch)
            } catch (error: Exception) {
                // Retain the actual controller cause across a failed predispatch attempt.
                // After staged entry, existing failures/unknowns keep their original meaning.
                if (reconcileMiuiEnable && !enteredMiuiDispatch && error !is PluginUnknown && error !is MiuiEnableNotDispatched)
                    throw MiuiEnableNotDispatched(error.message ?: error.javaClass.simpleName)
                if (enteredMiuiDispatch && error !is PluginUnknown && error.message?.startsWith(MIUI_ENABLE_NOT_DISPATCHED) == true)
                    throw IllegalStateException("Controller dispatch failed: ${error.message}", error)
                throw error
            }
            capture(output.text)
            check(output.code == 0) { "Hook exited with code ${output.code}. Side effects may have occurred." }
        }
        if (event == "disable") store.setEnabled(m.id, false)
        if (event == "enable") {
            store.setEnabled(m.id, true)
            store.resumeRefresh(plugin)
            PluginJobService.interval(app, plugin)
        }
    }

    private fun runHook(plugin: InstalledPlugin, hook: String, event: String, inputs: String, key: String,
                        explicitEnable: Boolean = false, stopped: () -> Boolean = { false },
                        beforeDispatch: (() -> Unit)? = null): PluginOutput {
        val m = plugin.manifest
        val gatedRefresh = usesPackageRefreshBarrier(plugin, event, key)
        fun validate() {
            check(!stopped()) { "Refresh job stopped before dispatch." }
            synchronized(lock) { requireAutomaticRefresh(plugin, key) }
        }
        fun dispatch(): PluginOutput {
            requireCommand(key)
            if (gatedRefresh) validate()
            if (codeRepairIo != null && m.id == MIUI_RETENTION_ID && m.backend == "root" && m.runtime == "shell" &&
                codeOnlyPackages.any { it.sha256 == plugin.localProvenance?.sha256 &&
                    it.sourceCommit == plugin.localProvenance?.sourceCommit }) {
                beforeDispatch?.invoke()
                return codeRepairIo.ordinaryHook(plugin, hook, event, key)
            }
            if (m.backend == "app")
                return PluginProcess.app(plugin.directory, plugin.stateDirectory, hook, m.runtime, event, inputs)
            val archive = File.createTempFile("plugin-", ".zip", app.cacheDir)
            try {
                PluginProcess.archive(plugin.directory, archive)
                if (gatedRefresh) validate()
                val token = plugin.stateDirectory.name
                return if (m.backend == "root") withControllerPermit(plugin, key) { permit ->
                    val enableId = if (explicitEnable) miuiRecoveryEnableId(plugin, key) else null
                    val challenge = if (acceptsMiuiInventoryProtocol(plugin, event, key))
                        java.util.UUID.randomUUID().toString() else null
                    requireCommand(key)
                    beforeDispatch?.invoke()
                    val output = PluginProcess.staged(archive, plugin.installationId, token, hook, m.runtime, event, true, inputs, permit,
                        lockStaged = m.inspectsSessionlessSettings, explicitEnableId = enableId, refreshChallenge = challenge,
                        localMiuiPackage = plugin.localProvenance?.reviewedPackage().takeIf { plugin.isReviewedLocalMiui() })
                    if (challenge != null && !stopped() && verifiedMiuiInventoryDeferral(output, challenge, plugin.installationId)) {
                        throw MiuiInventoryDeferred(output.text)
                    }
                    output
                } else {
                    requireCommand(key)
                    PluginProcess.shizuku(app, archive, plugin.installationId, token, hook, m.runtime, event, inputs)
                }
            } finally { archive.delete() }
        }
        if (gatedRefresh) return dispatchPackageRefresh(
            validate = ::validate,
            rootReady = {
                when {
                    m.backend != "root" -> true
                    isPackageRefresh(key, plugin.installationId) -> CapabilityAccess.existingRootReady(app)
                    else -> CapabilityAccess.pluginRootReady(app)
                }
            },
            dispatch = ::dispatch,
        )
        if (m.backend == "root") check(CapabilityAccess.pluginRootReady(app)) { "Root access is unavailable." }
        return dispatch()
    }

    internal fun resumeDeferredInventory(plugin: InstalledPlugin): Boolean = synchronized(lock) {
        if (plugin.manifest.id != MIUI_RETENTION_ID) return@synchronized false
        val generation = plugin.installationId
        val key = db.rawQuery(PENDING_MIUI_INVENTORY_RETRY, arrayOf(MIUI_RETENTION_ID, generation)).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return@synchronized false
        if (!acceptsMiuiInventoryProtocol(plugin, "interval", key) || !automaticRefreshEligible(plugin, key))
            return@synchronized false
        try {
            PluginJobService.inventoryDeferred(app, plugin, key)
        } catch (error: Exception) {
            android.util.Log.w("PluginRuntime", "Could not schedule deferred package inventory", error)
            false // A pending interval can still perform its normal reconciliation.
        }
    }

    private fun requireAutomaticRefresh(plugin: InstalledPlugin, key: String) {
        if (!automaticRefreshEligible(plugin, key)) throw RefreshAdmissionBlocked()
    }

    private fun cancelBlockedRefreshProbe(plugin: InstalledPlugin, receipt: PluginReceipt): Boolean {
        if (!usesPackageRefreshBarrier(plugin, receipt.event, receipt.key) || automaticRefreshEligible(plugin, receipt.key))
            return false
        complete(receipt, "cancelled", REFRESH_BLOCKED)
        return true
    }

    private fun automaticRefreshEligible(plugin: InstalledPlugin, key: String): Boolean {
        val current = store.get(plugin.manifest.id)
        val blocked = localMiuiRecoveryKey(plugin.manifest.id).let { it != null && it != key } ||
            pendingUpdate(plugin.manifest.id) != null ||
            PluginRecovery.get(app, plugin.installationId) != null ||
            db.rawQuery(PACKAGE_REFRESH_ACTIVE_WORK, arrayOf(plugin.manifest.id, plugin.installationId, key)).use { it.moveToFirst() } ||
            pendingCodePublicationKey(plugin.manifest.id) != null ||
            db.rawQuery(PACKAGE_REFRESH_UNRESTORED, arrayOf(plugin.manifest.id, plugin.installationId)).use { rows ->
                val covered = orderedCoveredKeys(plugin.manifest.id)
                var unresolved = false
                while (rows.moveToNext()) if (rows.getString(0) !in covered) unresolved = true
                unresolved
            }
        return packageRefreshEligible(current, plugin.installationId, current?.let(::isApproved) == true, blocked)
    }

    // Called with the installation claim held, immediately before the root dispatch.
    private fun miuiRecoveryEnableId(plugin: InstalledPlugin, key: String): String? {
        val manifest = plugin.manifest
        if (manifest.id != "miui-activity-retention" || manifest.backend != "root" || manifest.runtime != "shell" ||
            manifest.session != null || manifest.liveUpdate == null || !plugin.enabled || !plugin.refreshSuppressed) return null
        return synchronized(lock) {
            val boot = PluginJobService.bootCount(app)
            if (store.repairOrigin(plugin, boot) == null) return@synchronized null
            val current = requireNotNull(store.get(manifest.id))
            check(current.installationId == plugin.installationId && current.enabled && current.refreshSuppressed &&
                isApproved(current) && pendingUpdate(manifest.id) == null) { "MIUI recovery admission changed." }
            val admitted = db.rawQuery(MIUI_ENABLE_RECEIPT_ADMISSION, arrayOf(key, manifest.id, plugin.installationId))
                .use { it.moveToFirst() }
            check(admitted) { "MIUI recovery requires a fresh Enable and no other unconfirmed execution." }
            val receiptId = runCatching { java.util.UUID.fromString(key) }.getOrNull()
            if (receiptId?.toString() == key) key else java.util.UUID.randomUUID().toString()
        }
    }

    // Called under the installation claim. An orphan that passed the permit check still holds FD 8.
    private fun withControllerPermit(plugin: InstalledPlugin, key: String, dispatch: (File?) -> PluginOutput): PluginOutput {
        if (!plugin.manifest.inspectsSessionlessSettings) return dispatch(null)
        val boot = PluginJobService.bootCount(app)
        val generation = plugin.installationId
        check(store.get(plugin.manifest.id)?.installationId == generation && isApproved(plugin)) { "Settings admission changed." }
        db.rawQuery(CONTROLLER_ORPHANS, arrayOf(plugin.manifest.id, generation, boot.toString())).use { rows ->
            while (rows.moveToNext()) java.nio.file.Files.deleteIfExists(settingsPermit(rows.getString(0)).toPath())
        }
        check(db.update("receipts", ContentValues().apply { put("generation", generation); put("boot", boot) },
            "key=?", arrayOf(key)) == 1)
        val permit = settingsPermit(key)
        check(permit.createNewFile()) { "Controller dispatch permit already exists." }
        try {
            return dispatch(permit)
        } finally {
            try { java.nio.file.Files.deleteIfExists(permit.toPath()) }
            catch (e: java.io.IOException) { throw PluginUnknown("Could not retire the controller dispatch permit.") }
        }
    }

    private fun configureAwake(plugin: InstalledPlugin, owner: ScreenAwakeCapability.Event,
                               change: InputChange, values: Map<String, Any>, key: String) {
        val action = PluginNativeAction.read(plugin.directory, plugin.manifest,
            requireNotNull(plugin.manifest.hooks.enable), "enable")
        val durationId = requireNotNull(action.durationInput)
        val duration = if (change.reset || durationId in change.edits) values.getValue(durationId) as String else owner.duration
        val policy = if (change.reset || action.screenOffBehaviorInput in change.edits) action.screenOffBehavior(values)
            else owner.screenOffBehavior
        ScreenAwakeCapability.updateSettings(plugin.installationId, owner.sessionId, duration, policy) { requireCommand(key) }.get()
    }

    companion object {
        private val lock = Any()
        private var journal: PluginJournal? = null
        private var recovered = false
        private var nativeObservation: java.io.Closeable? = null
        private var nativeFaultObservation: java.io.Closeable? = null
        private val main by lazy { Handler(Looper.getMainLooper()) }
        private val events = PluginRuntimeEvents { action -> main.post { action() } }
        /** The predecessor never joins this future during a restart; only the successor does. */
        private class SettingsRun {
            val settled = CompletableFuture<Unit>()
            var owner: SessionRun? = null
            fun attach(session: SessionRun) {
                check(owner == null)
                owner = session
                session.settings = settled
            }
            fun finish() {
                settled.complete(Unit)
                owner?.let { if (it.settings === settled) it.settings = null }
            }
        }
        private class SessionRun(val plugin: InstalledPlugin, receipt: PluginReceipt,
                                 val activity: WeakReference<Activity>?, val claim: java.io.Closeable,
                                 val previous: SessionRun?, val inspectNonce: String?, val recoveryRootChecked: Boolean,
                                 val settingsInputs: String? = null, val settingsStarted: CompletableFuture<Unit>? = null,
                                 val recoveryIntent: DesiredSession? = null, val recoveryForeground: RecoveryForeground? = null) {
            val nonce = java.util.UUID.randomUUID().toString()
            val startRequests = SessionStartRequests(receipt, settingsStarted)
            val requestKey get() = startRequests.requestKey
            val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
            val starts get() = startRequests.ordinary
            val stops = mutableListOf<PluginReceipt>()
            var dispatched = false
            var ready = false
            var supervisor: PluginSessionSupervisor? = null
            var settings: CompletableFuture<Unit>? = null
            val terminal = CompletableFuture<PluginSessionSupervisor.End>()
        }
        private val sessions = mutableMapOf<String, SessionRun>()
        private val verifyingRestorations = mutableSetOf<String>()

        /** Observe the session slot without initializing the runtime or reconciling receipts. */
        internal fun <T> readSessionStatus(id: String, read: (Boolean) -> T): T =
            synchronized(lock) { read(sessions.containsKey(id)) }

        private var sessionsRecovered = false
        private val sessionWorkers = Executors.newCachedThreadPool()
        private val worker = Executors.newFixedThreadPool(2)
    }
}

/** Check root before stopping a working owner, then revalidate admission with the stop request. */
internal fun <T> restartRootSessionSettings(lock: Any, rootReady: () -> Boolean, requireForeground: () -> Unit,
    requestStop: () -> Unit, awaitRestoration: () -> PluginSessionSupervisor.End, start: () -> T): T {
    check(rootReady()) { "Previously authorized root is unavailable." }
    requireForeground()
    return restartConfirmedSession(stop = {
        synchronized(lock) { requestStop() }
        awaitRestoration()
    }, start = start)
}

/** A newer failed request must not hide an earlier unconfirmed side effect. */
internal fun replacementReceiptBlock(receipts: List<PluginReceipt>, restorationManaged: Boolean,
    hasDisableHook: Boolean = true): String? {
    if (receipts.any { it.status in setOf("running", "waiting") }) return "Wait for the pending plugin action before replacing it."
    if (!restorationManaged && !hasDisableHook && receipts.any {
            it.event in setOf("enable", "run") && it.status in setOf("success", "fail", "unknown")
        }) return "This plugin has no restore hook; restoration cannot be confirmed."
    val restoredAt = receipts.filter { it.event == "disable" && it.status == "success" }.maxOfOrNull { it.revision } ?: Long.MIN_VALUE
    val unresolved = receipts.filter { it.revision > restoredAt }
    if (unresolved.any { it.status == "unknown" }) return "Execution is unconfirmed. Inspect Logs before replacing it."
    // Session owners retain a durable restoration record until restoration is confirmed; checkReplacement checks it.
    if (!restorationManaged && unresolved.any { it.event !in setOf("configure", "inspect-repair") && it.status in setOf("success", "fail") })
        return "Disable the plugin to confirm restoration before replacing it."
    return null
}

internal fun matchesCpuMonitorInstallation(plugin: InstalledPlugin?, expected: String, approved: String?): Boolean =
    plugin != null && plugin.installationId == expected && plugin.approvedBy(approved) &&
        plugin.enabled && plugin.manifest.backend == "root" && plugin.manifest.hooks.enable != null

internal fun isConfirmedCpuEnable(expected: String, recorded: String?, event: String, status: String): Boolean =
    expected == recorded && event == "enable" && status == "success"
