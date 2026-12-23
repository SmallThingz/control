package dev.aicore.app.phone

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.provider.DocumentsContract
import android.view.View
import android.webkit.CookieManager
import dev.aicore.app.R
import dev.aicore.app.phone.browser.BrowserAppStore
import dev.aicore.app.phone.browser.BrowserAddress
import dev.aicore.app.phone.browser.BrowserHistory
import dev.aicore.app.phone.browser.BrowserProtectedMedia
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.reverb.ReverbConfirmationSheet
import smallthingz.ui.reverb.ReverbTransferAction
import smallthingz.ui.reverb.ReverbTransferDirection
import smallthingz.ui.reverb.ReverbTransferProgress
import smallthingz.ui.reverb.ReverbTransferSettings
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeFeedbackTone
import java.util.concurrent.ExecutorService
import java.io.File
import java.io.OutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class ControlExports(
    private val activity: Activity,
    savedState: Bundle?,
    private val closeBrowser: () -> Unit,
    private val preparedBearer: () -> String?,
    private val announce: () -> Unit,
    private val showFeedback: (Int, NativeFeedbackTone) -> Unit,
    private val dismissFeedback: (Int) -> Unit,
) {
    private var confirmation: ReverbConfirmationSheet? = null
    // An old picker was authorized for a narrower archive. Retire its returned document.
    private var pendingScope = savedState?.getString(pendingKey)
    private val pending get() = pendingScope != null
    private var pendingPreparedBearer = pending && savedState?.getBoolean(preparedKey) == true
    private var operation = savedState?.getString(operationKey)
    private var importInPicker = savedState?.getBoolean(importPickerKey) == true
    private var importReading = false
    private var importRead: ControlImportRead? = null
    @Volatile private var importGeneration = 0
    private var importDraft: ControlImport? = null
    private enum class TransferAction { IMPORT, EXPORT }
    private lateinit var transfers: ReverbTransferSettings<TransferAction>
    private val importRow get() = transfers.anchor(TransferAction.IMPORT)
    private lateinit var stillAllowed: () -> Boolean
    private lateinit var refreshSettings: () -> Unit
    // A refresh callback requests Activity recreation. Its current feedback owner must not
    // consume results intended for the replacement, even if it renders again before onDestroy.
    private var feedbackRetiring = false
    val documentPickerInFlight get() = pending || importInPicker
    val busy get() = !launchChecked || settingsQueued || documentPickerInFlight || active || importReading || importDraft != null
    private val progress: ReverbTransferProgress<TransferAction>?
        get() {
            val current = when {
                pending -> TransferAction.EXPORT to R.string.rc_transfer_waiting_location
                active -> if (restoring) TransferAction.IMPORT to R.string.rc_transfer_restoring
                    else TransferAction.EXPORT to R.string.rc_transfer_saving
                importInPicker -> TransferAction.IMPORT to R.string.rc_transfer_waiting_backup
                importReading -> TransferAction.IMPORT to R.string.rc_transfer_reading
                importDraft != null -> TransferAction.IMPORT to R.string.rc_transfer_review
                unifiedAwaitingRestart -> TransferAction.IMPORT to R.string.rc_unified_import_ready
                settingsQueued -> TransferAction.IMPORT to R.string.rc_transfer_import_recovery
                browserQueued -> TransferAction.IMPORT to R.string.rc_transfer_import_restart
                else -> return null
            }
            return ReverbTransferProgress(current.first, activity.getString(current.second))
        }

    init {
        // Only public resource IDs and delivery sequence numbers enter saved state.
        val newerOutcome = savedState?.containsKey(feedbackSequenceKey) == true &&
            terminalFeedback.checkpoint().sequence > savedState.getLong(feedbackSequenceKey)
        if (savedState?.containsKey(feedbackSequenceKey) == true) {
            val sequences = savedState.getLongArray(feedbackPendingKey) ?: longArrayOf()
            val messages = savedState.getIntArray(feedbackMessagesKey) ?: intArrayOf()
            terminalFeedback.restore(ControlTransferFeedback.Checkpoint(
                savedState.getLong(feedbackSequenceKey), savedState.getLong(feedbackConsumedKey),
                sequences.zip(messages.toList()).map { (sequence, message) -> ControlTransferFeedback.Notice(sequence, message) },
                savedState.getLong(feedbackImportSelectionRetiredKey),
            ))
        } else {
            // Upgrade an older Activity snapshot without keeping its permanent result row.
            terminalFeedback.offer(savedState?.getInt(statusKey) ?: 0)
        }
        // A pre-pause Bundle can outlive the cancellation/completion that followed it.
        if (!newerOutcome && savedState?.getBoolean(importReviewKey) == true)
            terminalFeedback.offer(R.string.rc_transfer_import_interrupted)
        if (operation != null && !active) {
            if (!newerOutcome && operation != lastOperation) terminalFeedback.offer(R.string.rc_transfer_interrupted)
            operation = null
        }
        observers.add(WeakReference(this))
        recoverAtLaunch(activity.applicationContext)
    }

    fun saveState(state: Bundle) {
        state.putString(pendingKey, pendingScope)
        state.putBoolean(importPickerKey, importInPicker)
        state.putBoolean(importReviewKey, importReading || importDraft != null)
        state.putBoolean(preparedKey, pendingPreparedBearer)
        state.putString(operationKey, operation)
        val feedback = terminalFeedback.checkpoint()
        state.putLong(feedbackSequenceKey, feedback.sequence)
        state.putLong(feedbackConsumedKey, feedback.consumedThrough)
        state.putLong(feedbackImportSelectionRetiredKey, feedback.importSelectionErrorsRetiredThrough)
        state.putLongArray(feedbackPendingKey, feedback.pending.map { it.sequence }.toLongArray())
        state.putIntArray(feedbackMessagesKey, feedback.pending.map { it.message }.toIntArray())
    }

    private fun dismissDialog() {
        val current = confirmation
        confirmation = null
        current?.close()
    }

    fun dismissConfirmation() {
        dismissDialog()
        if (importDraft != null || importReading) {
            importGeneration++
            importRead?.cancel()
            importRead = null
            discard(importDraft)
            importDraft = null
            importReading = false
            terminalFeedback.offer(R.string.rc_transfer_import_cancelled)
        }
    }

    fun onResume() = recoverAtLaunch(activity.applicationContext)

    fun close() {
        dismissConfirmation()
        if (::transfers.isInitialized) transfers.close()
        observers.removeAll { it.get() == null || it.get() === this }
    }

    fun buildSettings(
        group: NativeGroupLayout,
        style: PhoneStyle,
        stillAllowed: () -> Boolean,
        refreshSettings: () -> Unit,
    ) {
        this.stillAllowed = stillAllowed
        this.refreshSettings = refreshSettings
        if (::transfers.isInitialized) transfers.close()
        transfers = ReverbTransferSettings(group, style.reverbTheme, transferActions(false)) { action ->
            if (activity.hasWindowFocus()) {
                if (action == TransferAction.IMPORT) chooseImport()
                else confirm(transfers.anchor(action), stillAllowed)
            }
        }
    }

    private fun transferActions(enabled: Boolean): List<ReverbTransferAction<TransferAction>> = buildList {
        add(ReverbTransferAction(TransferAction.IMPORT, activity.getString(R.string.rc_transfer_import_backup),
            activity.getString(R.string.rc_unified_import_detail), ReverbTransferDirection.IMPORT,
            enabled && !browserQueued))
        add(ReverbTransferAction(TransferAction.EXPORT, activity.getString(R.string.rc_unified_export),
            activity.getString(R.string.rc_unified_export_detail), ReverbTransferDirection.EXPORT,
            enabled && !browserQueued))
    }

    fun renderSettings() {
        if (!::transfers.isInitialized) return
        if (importDraft != null && confirmation == null && activity.hasWindowFocus() &&
            (!stillAllowed() || !isUnlocked(activity))
        ) dismissConfirmation()
        transfers.bind(transferActions(stillAllowed() && !busy), progress)
        if (importDraft != null && confirmation == null && activity.hasWindowFocus()) reviewImport()
        terminalFeedback.deliver(
            allowed = { !feedbackRetiring && !activity.isFinishing && !activity.isDestroyed && isUnlocked(activity) &&
                importRow.isAttachedToWindow && importRow.isShown && importRow.hasWindowFocus() && confirmation == null },
            show = { message -> showFeedback(message, transferFeedbackTone(message)) },
        )
    }

    private fun confirm(anchor: View, stillAllowed: () -> Boolean) {
        if (confirmation != null || busy || !stillAllowed() || !isUnlocked(activity)) return
        val warning = activity.getString(R.string.rc_unified_export_warning) + "\n\n" +
            activity.getString(R.string.rc_personal_apps_export_coverage)
        showConfirmation(anchor, activity.getString(R.string.rc_unified_export), warning, activity.getString(R.string.rc_transfer_choose_location),
            onCancel = {}) {
            if (!busy && stillAllowed() && isUnlocked(activity)) chooseDocument()
        }
    }

    private fun showConfirmation(anchor: View, title: String, message: String, action: String,
                                 onCancel: () -> Unit, onConfirm: () -> Unit) {
        lateinit var sheet: ReverbConfirmationSheet
        sheet = ReverbConfirmationSheet(anchor, PhoneStyle(anchor.context).reverbTheme,
            title, message, activity.getString(R.string.rc_transfer_cancel), action,
            onCancel = {
                if (confirmation === sheet) {
                    confirmation = null
                    onCancel()
                }
            }, onConfirm = {
                if (confirmation === sheet) {
                    confirmation = null
                    onConfirm()
                }
            })
        confirmation = sheet
        try { sheet.show() } catch (failure: RuntimeException) {
            dismissDialog()
            throw failure
        }
    }

    @Suppress("DEPRECATION")
    private fun chooseImport() {
        if (confirmation != null || busy || !stillAllowed() || !isUnlocked(activity)) return
        importInPicker = true
        operation = null
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "application/zip", "application/x-zip-compressed",
                    "application/octet-stream", "text/plain"))
            }, importRequestCode)
        } catch (_: Exception) {
            importInPicker = false
            terminalFeedback.offer(R.string.rc_transfer_import_picker_failed)
        }
        announce()
    }

    private fun receiveImport(result: Int, data: Intent?) {
        if (!importInPicker) return
        importInPicker = false
        val uri = data?.data
        if (result != Activity.RESULT_OK || uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT ||
            !runCatching { DocumentsContract.isDocumentUri(activity, uri) }.getOrDefault(false) ||
            !isUnlocked(activity) || activity.isFinishing || activity.isDestroyed
        ) {
            if (result == Activity.RESULT_OK) terminalFeedback.offer(R.string.rc_transfer_backup_unavailable)
            announce()
            return
        }
        terminalFeedback.retireImportSelectionErrors()
        importSelectionErrors.forEach(dismissFeedback)
        val context = activity.applicationContext
        val owner = WeakReference(this)
        val generation = ++importGeneration
        val signal = CancellationSignal()
        val read = ControlImportRead(signal::cancel, importCancellationWorker, importCloseWorker)
        importRead = read
        importReading = true
        announce()
        worker.execute {
            val draft = try {
                check(isUnlocked(context))
                readControlImportFile(
                    open = { read.open {
                        openControlImportDocument(context.contentResolver, uri, signal)
                    } },
                    discard = { draft: ControlImport -> draft.directoryOrNull()?.let(::removeControlTree) },
                ) { input ->
                    readControlImport(context, input) {
                        check(owner.get()?.importGeneration == generation && isUnlocked(context))
                        checkControlExportInterrupted()
                    }
                }
            } catch (_: Exception) { null }
            main.post {
                val current = owner.get()
                if (current == null || current.importGeneration != generation || current.activity.isDestroyed) {
                    discard(draft)
                    return@post
                }
                current.importRead = null
                current.importReading = false
                current.importDraft = draft
                if (draft == null) terminalFeedback.offer(R.string.rc_transfer_backup_invalid)
                current.announce()
            }
        }
    }

    private fun reviewImport() {
        val draft = importDraft ?: return
        val unified = draft is ControlImport.Unified
        val browser = unified || draft is ControlImport.Browser
        val appData = unified || draft is ControlImport.AppData
        if (appData && !controlToolDataRestoreAllowed(activity)) {
            discard(draft)
            importDraft = null
            terminalFeedback.offer(R.string.rc_transfer_import_stop)
            announce()
            return
        }
        val title = when {
            unified -> activity.getString(R.string.rc_unified_import_title)
            browser -> activity.getString(R.string.rc_transfer_import_browser_title)
            appData -> activity.getString(R.string.rc_transfer_import_app_title)
            else -> activity.getString(R.string.rc_transfer_import_settings_title)
        }
        val detail = if (unified) activity.getString(R.string.rc_unified_import_warning) else if (browser) {
            activity.getString(R.string.rc_transfer_import_browser_warning)
        } else if (appData) {
            activity.getString(R.string.rc_transfer_import_app_warning)
        } else {
            activity.getString(R.string.rc_transfer_import_settings_warning)
        }
        val warning = if (appData) detail + "\n\n" + activity.getString(R.string.rc_personal_apps_import_coverage) else detail
        showConfirmation(importRow, title, warning, activity.getString(R.string.rc_transfer_import), onCancel = {
            discard(draft)
            importDraft = null
            announce()
        }) {
            importDraft = null
            val appDataBlocked = appData && !controlToolDataRestoreAllowed(activity)
            if (active || settingsQueued || browserQueued || !stillAllowed() || !isUnlocked(activity) || appDataBlocked) {
                discard(draft)
                terminalFeedback.offer(when {
                    appDataBlocked -> R.string.rc_transfer_import_stop
                    browser && browserQueued -> R.string.rc_transfer_import_restart
                    else -> R.string.rc_transfer_import_cancelled
                })
                announce()
            } else {
                val context = activity.applicationContext
                val id = UUID.randomUUID().toString()
                operation = id
                active = true
                restoring = true
                val restoreNow = browser && !browserStarted
                val closed = !browser || runCatching { observers.mapNotNull { it.get() }.forEach { it.closeBrowser() } }.isSuccess
                updateObservers()
                worker.execute {
                    var prepared: String? = null
                    val success = try {
                        check(closed && isUnlocked(context))
                        when (draft) {
                            is ControlImport.Settings -> {
                                stageSettingsImport(context, draft.data)
                                prepared = activateSettingsImport(context)
                            }
                            is ControlImport.AppData -> {
                                stageAppDataImport(context, draft.directory)
                                prepared = activateSettingsImport(context)
                            }
                            is ControlImport.Unified -> {
                                stageAppDataImport(context, draft.directory)
                                if (restoreNow) prepared = activateSettingsImport(context)
                            }
                            is ControlImport.Browser -> {
                                val pending = pendingBrowserImport(context)
                                check(!pending.exists())
                                Files.move(draft.directory.toPath(), pending.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                                if (restoreNow) activateControlBrowserImport(context)
                            }
                        }
                        true
                    } catch (_: Exception) { false }
                    draft.directoryOrNull()?.let { runCatching { removeControlTree(it) } }
                    val retrySettings = pendingSettingsImport(context).exists()
                    val retryBrowser = pendingBrowserImport(context).exists()
                    val message = when {
                        !success && (retrySettings || retryBrowser) -> R.string.rc_transfer_import_recovery
                        !success && appData -> R.string.rc_transfer_import_app_failed
                        !success && !browser -> R.string.rc_transfer_import_settings_failed
                        !success -> R.string.rc_transfer_import_browser_failed
                        unified && restoreNow -> R.string.rc_transfer_restore_success
                        unified -> R.string.rc_unified_import_ready
                        restoreNow -> R.string.rc_transfer_import_browser_success
                        browser -> R.string.rc_transfer_import_browser_ready
                        appData -> R.string.rc_transfer_import_app_success
                        else -> R.string.rc_transfer_import_settings_success
                    }
                    main.post {
                        unifiedAwaitingRestart = unified && success && !restoreNow && retrySettings
                        settingsQueued = retrySettings
                        if ((!browser || unified && restoreNow) && success) importedPrepared = prepared
                        if (browser) browserQueued = retryBrowser || unified && retrySettings
                        finish(id, message, refresh = (!browser || unified && restoreNow) && success)
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun chooseDocument() {
        pendingScope = "EXPORT"
        pendingPreparedBearer = preparedBearer() != null
        operation = null
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/zip"
                putExtra(Intent.EXTRA_TITLE, "control-data.zip")
            }, requestCode)
        } catch (_: Exception) {
            pendingScope = null
            pendingPreparedBearer = false
            terminalFeedback.offer(R.string.rc_transfer_picker_failed)
        }
        announce()
    }

    fun onActivityResult(request: Int, result: Int, data: Intent?): Boolean {
        if (request == importRequestCode) {
            receiveImport(result, data)
            return true
        }
        if (request != requestCode) return false
        if (!pending) return true
        val unifiedDestination = pendingScope == "EXPORT"
        val needsPreparedBearer = pendingPreparedBearer
        pendingScope = null
        pendingPreparedBearer = false
        val uri = data?.data
        if (result != Activity.RESULT_OK) {
            announce()
            return true
        }
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT ||
            !runCatching { DocumentsContract.isDocumentUri(activity, uri) }.getOrDefault(false)
        ) {
            terminalFeedback.offer(R.string.rc_transfer_export_start_failed)
            announce()
            return true
        }
        val context = activity.applicationContext
        if (!unifiedDestination || !isUnlocked(context) || browserBusy || activity.isFinishing || activity.isDestroyed) {
            terminalFeedback.offer(R.string.rc_transfer_export_start_failed)
            worker.execute { removeDocument(context, uri) }
            announce()
            return true
        }
        val transientBearer = if (needsPreparedBearer) preparedBearer() else null
        val preparedBearerMissing = needsPreparedBearer && transientBearer == null
        val id = UUID.randomUUID().toString()
        operation = id
        active = true
        markBrowserStarted()
        val browserClosed = runCatching {
            observers.mapNotNull { it.get() }.forEach { it.closeBrowser() }
        }.isSuccess
        updateObservers()
        worker.execute {
            val message = if (preparedBearerMissing) {
                val removed = removeDocument(context, uri)
                if (removed) R.string.rc_transfer_prepared_missing
                else R.string.rc_transfer_prepared_missing_empty
            } else writeArchive(context, uri, transientBearer, browserClosed)
            main.post {
                finish(id, message, refresh = false)
            }
        }
        return true
    }

    companion object {
        private const val requestCode = 42
        private const val importRequestCode = 43
        private const val pendingKey = "control.export.pending"
        private const val importPickerKey = "control.import.picker"
        private const val importReviewKey = "control.import.reviewInterrupted"
        private const val preparedKey = "control.export.preparedBearerPresent"
        private const val statusKey = "control.export.status"
        private const val operationKey = "control.export.operation"
        private const val feedbackSequenceKey = "control.export.feedback.sequence"
        private const val feedbackConsumedKey = "control.export.feedback.consumed"
        private const val feedbackImportSelectionRetiredKey = "control.export.feedback.importSelectionRetired"
        private const val feedbackPendingKey = "control.export.feedback.pending"
        private const val feedbackMessagesKey = "control.export.feedback.messages"
        private val main = Handler(Looper.getMainLooper())
        private val worker: ExecutorService = newIdleSerialWorker()
        // Separate bounded thread lanes: a blocked provider cancel must not queue ahead of close.
        // Either lane can still stall on its own provider call; neither imposes a provider deadline.
        private val importCancellationWorker: ExecutorService = newIdleSerialWorker()
        private val importCloseWorker: ExecutorService = newIdleSerialWorker()
        // Main-thread state shared across activity recreation.
        private var active = false
        private var lastOperation: String? = null
        private val terminalFeedback = ControlTransferFeedback()
        private val observers = mutableListOf<WeakReference<ControlExports>>()
        private var restoring = false
        private var launchChecked = false
        private var importedPrepared: String? = null
        fun takeImportedPreparedBearer() = importedPrepared.also { importedPrepared = null }
        private var browserStarted = false
        fun markBrowserStarted() { browserStarted = true }
        private var unifiedAwaitingRestart = false
        private var settingsQueued = false
        private var browserQueued = false
        val browserBusy get() = !launchChecked || settingsQueued || active || browserQueued

        private fun recoverAtLaunch(context: Context) {
            if (launchChecked || !isUnlocked(context)) return
            launchChecked = true
            val browserPending = pendingBrowserImport(context).exists()
            browserQueued = browserPending || isPendingUnifiedImport(context)
            val settingsPending = pendingSettingsImport(context).exists()
            val settingsEdit = isPendingPhoneSettingsEdit(context)
            settingsQueued = settingsPending
            if (browserQueued || settingsPending) {
                active = true
                restoring = true
            }
            worker.execute {
                runCatching { removeControlTree(File(context.cacheDir, "control-import")) }
                if (!browserPending && !settingsPending) return@execute
                val settings = runCatching { if (settingsPending) activateSettingsImport(context) else null }
                val browserOk = !browserPending || runCatching { activateControlBrowserImport(context) }.isSuccess
                val retrySettings = pendingSettingsImport(context).exists()
                main.post {
                    settingsQueued = retrySettings
                    if (settings.isSuccess && settingsPending) importedPrepared = settings.getOrNull()
                    browserQueued = !browserOk || retrySettings && isPendingUnifiedImport(context)
                    val launchStatus = when {
                        settingsEdit && !browserPending && retrySettings -> R.string.rc_tunnel_apply_failed
                        settingsEdit && !browserPending && settings.isFailure -> R.string.rc_settings_interrupted
                        settingsEdit && !browserPending -> 0
                        !browserOk || retrySettings -> R.string.rc_transfer_restore_failed
                        settings.isFailure -> R.string.rc_transfer_restore_app_interrupted
                        else -> R.string.rc_transfer_restore_success
                    }
                    finish(null, launchStatus, refresh = settingsPending)
                }
            }
        }

        private fun discard(draft: ControlImport?) {
            draft?.directoryOrNull()?.let { directory ->
                worker.execute { runCatching { removeControlTree(directory) } }
            }
        }

        private fun finish(id: String?, message: Int, refresh: Boolean) {
            active = false
            restoring = false
            lastOperation = id
            val refreshOwners = if (refresh) observers.mapNotNull { it.get() }.filter {
                it::refreshSettings.isInitialized && !it.activity.isFinishing && !it.activity.isDestroyed
            } else emptyList()
            // Mark every retiring presentation before any observer render can deliver the result.
            // The process queue and saved checkpoint retain it for the fresh ControlExports owner.
            refreshOwners.forEach { it.feedbackRetiring = true }
            // One outcome per operation, not one per observer/rebind/recreation.
            terminalFeedback.offer(message)
            for (observer in observers.mapNotNull { it.get() }) {
                if (id == null || observer.operation == id || refresh) {
                    observer.operation = null
                }
            }
            updateObservers()
            refreshOwners.forEach { it.refreshSettings() }
        }

        private fun updateObservers() {
            observers.removeAll { it.get() == null }
            observers.mapNotNull { it.get() }.forEach { it.announce() }
        }

        private fun isUnlocked(context: Context) = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true

        private fun removeDocument(context: Context, uri: Uri) = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)

        private fun writeArchive(context: Context, uri: Uri, transientBearer: String?, browserClosed: Boolean): Int {
            val open = {
                check(isUnlocked(context) && browserClosed)
                context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Document unavailable")
            }
            val remove = { removeDocument(context, uri) }
            val result = writeControlExportFile(open, remove) { output ->
                val cache = File(context.cacheDir.canonicalFile, "control-import")
                check(cache.isDirectory || cache.mkdir())
                val stage = Files.createTempDirectory(cache.toPath(), "full-export-").toFile()
                try {
                    val archive = File(stage, "control-data.zip")
                    val complete = writeUnifiedArchive(archive, stage, context.filesDir.canonicalFile,
                        context.dataDir.canonicalFile, BrowserAppStore(context), browserContentPreferences(context),
                        settingsBackup = { controlSettingsBackup(context, transientBearer) },
                        snapshotTopics = PhoneAppTools::snapshotTopics,
                        repository = PersonalAppsRepository(context),
                        flushCookies = { CookieManager.getInstance().flush() })
                    archive.inputStream().use {
                        copyControlBytes(it, output, maxProfileBytes + 80L * 1024 * 1024, ::checkControlExportInterrupted)
                    }
                    complete
                } finally {
                    runCatching { removeControlTree(stage) }
                }
            }
            return when (result) {
                is ControlExportArchiveResult.Saved -> if (result.value) R.string.rc_unified_export_saved
                    else R.string.rc_unified_export_partial
                is ControlExportArchiveResult.Failed -> {
                    when {
                        result.interrupted && result.removed -> R.string.rc_transfer_export_interrupted_removed
                        result.interrupted -> R.string.rc_transfer_export_interrupted_incomplete
                        result.removed -> R.string.rc_transfer_export_failed_removed
                        else -> R.string.rc_transfer_export_failed_incomplete
                    }
                }
            }
        }

        internal fun writeUnifiedArchive(
            archive: File, stage: File, files: File, data: File, apps: BrowserAppStore,
            preferences: SharedPreferences, settingsBackup: () -> JSONObject,
            snapshotTopics: (File, File) -> Unit, flushCookies: () -> Unit,
            repository: PersonalAppsRepository? = null,
        ): Boolean = ControlUnifiedZip(archive.outputStream().buffered()).use { zip ->
            PhoneAppTools.withExclusiveData {
                CommittedPhoneSettings.access {
                    val settings = settingsBackup().toString(2).toByteArray(Charsets.UTF_8)
                    try {
                        apps.withFullRestoreLock {
                            writeControlToolDataArchive(files, File(stage, topicsDatabase), zip, settings,
                                exportLegacyApps = apps::exportLegacyApps, repository = repository, snapshotTopics = snapshotTopics)
                        }
                    } finally {
                        settings.fill(0)
                    }
                }
            }
            writeBrowser(data, preferences, zip, flushCookies)
        }

        private fun writeBrowser(data: File, preferences: SharedPreferences, zip: ZipOutputStream,
                                 flushCookies: () -> Unit): Boolean {
            val origins = exportBrowserAdExceptions(preferences.getStringSet("unblocked_origins", null).orEmpty())
            val root = File(data, "app_webview")
            check(root.canonicalFile == root && !Files.isSymbolicLink(root.toPath()))
            val hasProfile = root.isDirectory
            check(!root.exists() || hasProfile)
            val flushed = !hasProfile || runCatching(flushCookies).isSuccess
            val copied = !hasProfile || copyProfile(data, root, zip, "app_webview", ProfileBudget())
            val rawVisits = preferences.getString("recent_visits", null)
            val visitsReadable = (rawVisits?.length ?: 0) <= maxBrowserHistoryChars
            val visits = JSONArray()
            if (visitsReadable) BrowserHistory(preferences).recent().forEach { entry ->
                visits.put(JSONObject().put("url", entry.url).put("title", entry.title))
            }
            val protectedMedia = browserExportOrigins(preferences.getStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, null).orEmpty())
            val browserSettings = JSONObject()
                .put("schemaVersion", browserSettingsSchemaVersion)
                .put("webViewProfilePresent", hasProfile)
                .also { writeBrowserContentBackup(it, readBrowserContentPreferences(preferences)) }
                .put("unblockedOrigins", JSONArray(origins))
                .put("protectedMediaOrigins", JSONArray(protectedMedia.take(maxBrowserExportOrigins)))
                .put("recentVisits", visits)
                .put(browserSitePermissionsField, exportBrowserSitePermissions(preferences.all))
                .put("limitations", "Some WebView state may be changing, private, or bound to this device.")
            zip.writeJson("browser-settings.json", browserSettings, maxBrowserSettingsBytes)
            val historyComplete = visitsReadable && (rawVisits == null ||
                runCatching { JSONArray(rawVisits).length() == visits.length() }.getOrDefault(false))
            return flushed && copied && historyComplete &&
                origins.size == preferences.getStringSet("unblocked_origins", null).orEmpty().size &&
                protectedMedia.size <= maxBrowserExportOrigins &&
                protectedMedia.size == preferences.getStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, null).orEmpty().size
        }

        private class ProfileBudget(var count: Int = 1, var remaining: Long = maxProfileBytes - maxBrowserSettingsBytes)

        private fun copyProfile(parent: File, path: File, zip: ZipOutputStream, entry: String, budget: ProfileBudget): Boolean {
            checkControlExportInterrupted()
            if (entry != "app_webview" && !safeProfileEntry(entry)) return false
            val canonical = path.canonicalFile
            if (canonical.parentFile != parent || Files.isSymbolicLink(path.toPath()) || '\\' in path.name) return false
            if (canonical.isDirectory) {
                val children = canonical.listFiles() ?: return false
                var complete = true
                for (child in children) {
                    if (!copyProfile(canonical, child, zip, "$entry/${child.name}", budget)) complete = false
                }
                return complete
            }
            if (!canonical.isFile) return false
            val length = canonical.length()
            val modified = canonical.lastModified()
            require(++budget.count <= maxProfileEntries && length <= budget.remaining)
            val input = try { Files.newInputStream(canonical.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) } catch (_: IOException) { return false }
            input.use {
                zip.putNextEntry(ZipEntry(entry))
                val copied = copyControlBytes(it, zip, budget.remaining, ::checkControlExportInterrupted)
                budget.remaining -= copied
                zip.closeEntry()
                return copied == length && canonical.isFile && canonical.length() == length && canonical.lastModified() == modified
            }
        }

        private fun ZipOutputStream.writeJson(name: String, json: JSONObject, limit: Int) {
            val bytes = json.toString(2).toByteArray(Charsets.UTF_8)
            try {
                require(bytes.size <= limit)
                putNextEntry(ZipEntry(name))
                write(bytes)
                closeEntry()
            } finally {
                bytes.fill(0)
            }
        }
    }
}

private val importSelectionErrors = setOf(
    R.string.rc_transfer_import_picker_failed,
    R.string.rc_transfer_backup_unavailable,
    R.string.rc_transfer_backup_invalid,
)

/** Main-thread delivery facts only. Consumed results never retain Activity or credential data. */
internal class ControlTransferFeedback {
    data class Notice(val sequence: Long, val message: Int)
    data class Checkpoint(
        val sequence: Long,
        val consumedThrough: Long,
        val pending: List<Notice>,
        val importSelectionErrorsRetiredThrough: Long = 0,
    )

    private var sequence = 0L
    private var consumedThrough = 0L
    private var importSelectionErrorsRetiredThrough = 0L
    private val pending = sortedMapOf<Long, Int>()
    private var delivering = false

    fun offer(message: Int) {
        if (message != 0) pending[++sequence] = message
    }

    // A newly admitted document supersedes only earlier errors selecting an import.
    fun retireImportSelectionErrors() {
        importSelectionErrorsRetiredThrough = sequence
        pending.entries.removeAll { it.value in importSelectionErrors }
    }

    fun checkpoint() = Checkpoint(
        sequence, consumedThrough, pending.map { Notice(it.key, it.value) }, importSelectionErrorsRetiredThrough,
    )

    fun restore(saved: Checkpoint) {
        sequence = maxOf(sequence, saved.sequence)
        consumedThrough = maxOf(consumedThrough, saved.consumedThrough)
        importSelectionErrorsRetiredThrough = maxOf(importSelectionErrorsRetiredThrough,
            minOf(saved.importSelectionErrorsRetiredThrough, saved.sequence))
        pending.entries.removeAll { (id, message) -> isRetired(id, message) }
        for (notice in saved.pending) {
            if (notice.sequence <= sequence && notice.message != 0 && !isRetired(notice.sequence, notice.message)) {
                pending.putIfAbsent(notice.sequence, notice.message)
            }
        }
    }

    private fun isRetired(id: Long, message: Int) = id <= consumedThrough ||
        (message in importSelectionErrors && id <= importSelectionErrorsRetiredThrough)

    /** Acknowledge only after the existing transient-feedback owner accepts the message. */
    fun deliver(allowed: () -> Boolean, show: (Int) -> Unit) {
        if (delivering) return
        delivering = true
        try {
            while (pending.isNotEmpty() && allowed()) {
                val notice = pending.entries.first()
                val id = notice.key
                show(notice.value)
                pending.remove(id)
                consumedThrough = maxOf(consumedThrough, id)
            }
        } finally {
            delivering = false
        }
    }
}

private fun transferFeedbackTone(message: Int): NativeFeedbackTone = when (message) {
    R.string.rc_transfer_import_browser_success, R.string.rc_transfer_import_app_success,
    R.string.rc_transfer_import_settings_success, R.string.rc_transfer_restore_success,
    R.string.rc_unified_export_saved, R.string.rc_transfer_export_app_success, R.string.rc_transfer_export_browser_success -> NativeFeedbackTone.SUCCESS
    R.string.rc_transfer_import_cancelled, R.string.rc_transfer_import_browser_ready,
    R.string.rc_unified_import_ready, R.string.rc_unified_export_partial, R.string.rc_transfer_import_restart, R.string.rc_transfer_export_browser_partial -> NativeFeedbackTone.INFO
    else -> NativeFeedbackTone.ERROR
}

private const val maxBrowserHistoryChars = 2 * 1024 * 1024
internal const val maxBrowserExportOrigins = 1024

internal fun validBrowserArchiveOrigin(origin: String): Boolean =
    origin.length <= 512 && BrowserAddress.httpsOrigin(origin) == origin

internal fun browserAdExceptionsAfterChange(
    origins: Set<String>, origin: String, blockAds: Boolean,
): Set<String>? = when {
    blockAds -> origins - origin
    origin in origins -> origins
    origins.size >= maxBrowserExportOrigins || !validBrowserArchiveOrigin(origin) -> null
    else -> origins + origin
}

internal fun exportBrowserAdExceptions(origins: Set<String>): List<String> = browserExportOrigins(origins).also {
    // A truncated archive would replace and drop saved exceptions when imported.
    require(it.size <= maxBrowserExportOrigins)
}

internal fun browserExportOrigins(origins: Set<String>): List<String> = origins.asSequence()
    .filter(::validBrowserArchiveOrigin)
    .take(maxBrowserExportOrigins + 1)
    .sorted()
    .toList()

private class ControlUnifiedZip(output: OutputStream) : ZipOutputStream(output) {
    private var entries = 0
    private var bytes = 0L

    override fun putNextEntry(entry: ZipEntry) {
        require(++entries <= maxProfileEntries)
        super.putNextEntry(entry)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        require(length <= maxProfileBytes - bytes)
        super.write(buffer, offset, length)
        bytes += length
    }
}
