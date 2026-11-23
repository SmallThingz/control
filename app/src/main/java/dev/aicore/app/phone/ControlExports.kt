package dev.aicore.app.phone

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.provider.DocumentsContract
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.webkit.CookieManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.browser.BrowserAddress
import dev.aicore.app.phone.browser.BrowserHistory
import dev.aicore.app.phone.browser.BrowserProtectedMedia
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.createNativeDialogDragHandle
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class ControlExports(
    private val activity: Activity,
    savedState: Bundle?,
    private val closeBrowser: () -> Unit,
    private val preparedBearer: () -> String?,
    private val announce: () -> Unit,
) {
    enum class Kind(val title: Int, val detail: Int, val filename: String, val mimeType: String, val disclosure: Int) {
        SETTINGS(R.string.rc_transfer_export_app, R.string.rc_transfer_export_app_detail, "control-data.zip", "application/zip", R.string.rc_transfer_export_app_warning),
        BROWSER(R.string.rc_transfer_export_browser, R.string.rc_transfer_export_browser_detail, "control-browser.zip", "application/zip", R.string.rc_transfer_export_browser_warning),
    }

    private var confirmation: NativeFloatingDialog? = null
    private var pending = Kind.entries.firstOrNull { it.name == savedState?.getString(pendingKey) }
    private var pendingPreparedBearer = pending != null && pending != Kind.BROWSER && savedState?.getBoolean(preparedKey) == true
    // Keep resource IDs across recreation so a system-language change also updates transfer feedback.
    private var localStatus = if (savedState?.getBoolean(importReviewKey) == true) {
        R.string.rc_transfer_import_interrupted
    } else savedState?.getInt(statusKey) ?: 0
    private var operation = savedState?.getString(operationKey)
    private var importInPicker = savedState?.getBoolean(importPickerKey) == true
    private var importReading = false
    @Volatile private var importGeneration = 0
    private var importDraft: ControlImport? = null
    private val importIcon by lazy { activity.getDrawable(R.drawable.rc_material_file_download)?.mutate() }
    private val exportIcons by lazy {
        Kind.entries.associateWith { activity.getDrawable(R.drawable.rc_material_file_upload)?.mutate() }
    }
    private lateinit var importRow: NativeSettingsRow
    private lateinit var exportRows: Map<Kind, NativeSettingsRow>
    private lateinit var transferStatus: TextView
    private lateinit var stillAllowed: () -> Boolean
    private lateinit var refreshSettings: () -> Unit
    val documentPickerInFlight get() = pending != null || importInPicker
    val busy get() = !launchChecked || settingsQueued || documentPickerInFlight || active != null || importReading || importDraft != null
    val status: String
        get() = when {
            pending != null -> R.string.rc_transfer_waiting_location
            active != null -> if (restoring) R.string.rc_transfer_restoring else R.string.rc_transfer_saving
            importInPicker -> R.string.rc_transfer_waiting_backup
            importReading -> R.string.rc_transfer_reading
            importDraft != null -> R.string.rc_transfer_review
            operation != null && operation == lastOperation -> lastResult
            operation != null -> R.string.rc_transfer_interrupted
            else -> localStatus.takeIf { it != 0 } ?: launchStatus
        }.let { if (it == 0) "" else activity.getString(it) }

    init {
        observers.add(WeakReference(this))
        recoverAtLaunch(activity.applicationContext)
    }

    fun saveState(state: Bundle) {
        state.putString(pendingKey, pending?.name)
        state.putBoolean(importPickerKey, importInPicker)
        state.putBoolean(importReviewKey, importReading || importDraft != null)
        state.putBoolean(preparedKey, pendingPreparedBearer)
        val complete = operation != null && operation == lastOperation
        state.putInt(statusKey, if (complete) lastResult else localStatus)
        state.putString(operationKey, operation.takeUnless { complete })
    }

    private fun dismissDialog() {
        val current = confirmation
        confirmation = null
        current?.dismiss()
    }

    fun dismissConfirmation() {
        dismissDialog()
        if (importDraft != null || importReading) {
            importGeneration++
            discard(importDraft)
            importDraft = null
            importReading = false
            localStatus = R.string.rc_transfer_import_cancelled
        }
    }

    fun onResume() = recoverAtLaunch(activity.applicationContext)

    fun close() {
        dismissConfirmation()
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
        fun row(divider: Boolean) = NativeSettingsRow(activity, style.componentPalette).apply {
            filterTouchesWhenObscured = true
            group.addRow(this, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = divider })
        }
        importRow = row(false)
        exportRows = Kind.entries.associateWith { row(true) }
        transferStatus = style.text(secondary = true).apply {
            setPaddingRelative(style.dp(16), style.dp(8), style.dp(16), style.dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        group.addRow(transferStatus, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun renderSettings() {
        if (!::importRow.isInitialized) return
        if (importDraft != null && confirmation == null && activity.hasWindowFocus() &&
            (!stillAllowed() || !isUnlocked(activity))
        ) dismissConfirmation()
        val enabled = stillAllowed() && !busy
        importRow.bind(activity.getString(R.string.rc_transfer_import_backup), activity.getString(R.string.rc_transfer_import_backup_detail), icon = importIcon, onClick = if (enabled && !browserQueued) ({
            if (activity.hasWindowFocus()) chooseImport()
        }) else null)
        exportRows.forEach { (kind, row) ->
            val available = kind != Kind.BROWSER || !browserQueued
            row.bind(activity.getString(kind.title), activity.getString(kind.detail), icon = exportIcons.getValue(kind), onClick = if (enabled && available) ({
                if (activity.hasWindowFocus()) confirm(row, kind, stillAllowed)
            }) else null)
        }
        transferStatus.text = status
        transferStatus.visibility = if (status.isNotEmpty()) View.VISIBLE else View.GONE
        if (importDraft != null && confirmation == null && activity.hasWindowFocus()) reviewImport()
    }

    fun confirm(anchor: View, kind: Kind, stillAllowed: () -> Boolean) {
        if (confirmation != null || busy || !stillAllowed() || !isUnlocked(activity)) return
        showConfirmation(anchor, activity.getString(kind.title), activity.getString(kind.disclosure), activity.getString(R.string.rc_transfer_choose_location),
            entryEdge = NativeDialogEdge.fromTrigger(anchor), onCancel = {}) {
            if (!busy && stillAllowed() && isUnlocked(activity)) chooseDocument(kind)
        }
    }

    private fun showConfirmation(anchor: View, title: String, message: String, action: String,
                                 entryEdge: NativeDialogEdge = NativeDialogEdge.BOTTOM,
                                 onCancel: () -> Unit, onConfirm: () -> Unit) {
        lateinit var dialog: NativeFloatingDialog
        fun cancel() {
            if (confirmation !== dialog) return
            dismissDialog()
            onCancel()
        }
        dialog = NativeFloatingDialog(anchor, anchor.resources.displayMetrics.density, ::cancel, entryEdge) { context, runtime, dismiss ->
            val style = PhoneStyle(context)
            val panel = style.appearance.modals.floating
            val cancel = style.button(context.getString(R.string.rc_transfer_cancel), action = ::cancel)
            val next = style.button(action, primary = true) {
                if (confirmation === dialog) {
                    dismissDialog()
                    onConfirm()
                }
            }.apply { filterTouchesWhenObscured = true }
            val disclosure = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val horizontal = style.dp(panel.horizontalPaddingDp)
                setPaddingRelative(horizontal, 0, horizontal, style.dp(panel.bottomPaddingDp))
                addView(
                    createNativeDialogDragHandle(context, style.colors, style.appearance, runtime, dismiss),
                    LinearLayout.LayoutParams(-2, -2).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL },
                )
                addView(style.text(title, heading = true, role = panel.titleRole))
                addView(style.text(message).apply { setPadding(0, style.dp(8), 0, style.dp(12)) })
                addView(style.actionPair(cancel, next), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            val surface = style.floatingPanel(disclosure)
            NativeFloatingDialogContent(surface, surface, {
                ViewCompat.setAccessibilityPaneTitle(surface, title)
            }, { cancel.close(); next.close() })
        }
        confirmation = dialog
        dialog.setTitle(title)
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setLayout(MATCH_PARENT, MATCH_PARENT)
        }
        dialog.setCanceledOnTouchOutside(false)
        dialog.onBackPressedDispatcher.addCallback(dialog, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = cancel()
        })
        dialog.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_ESCAPE) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) cancel()
            true
        }
        dialog.setOnDismissListener {
            if (confirmation === dialog) {
                confirmation = null
                onCancel()
            }
        }
        dialog.show()
    }

    @Suppress("DEPRECATION")
    private fun chooseImport() {
        if (confirmation != null || busy || !stillAllowed() || !isUnlocked(activity)) return
        importInPicker = true
        operation = null
        localStatus = 0
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "application/zip", "application/x-zip-compressed",
                    "application/octet-stream", "text/plain"))
            }, importRequestCode)
        } catch (_: Exception) {
            importInPicker = false
            localStatus = R.string.rc_transfer_picker_failed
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
            localStatus = if (result != Activity.RESULT_OK) R.string.rc_transfer_import_cancelled
            else R.string.rc_transfer_backup_unavailable
            announce()
            return
        }
        val context = activity.applicationContext
        val owner = WeakReference(this)
        val generation = ++importGeneration
        importReading = true
        announce()
        worker.execute {
            val draft = try {
                check(isUnlocked(context))
                requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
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
                current.importReading = false
                current.importDraft = draft
                if (draft == null) current.localStatus = R.string.rc_transfer_backup_invalid
                current.announce()
            }
        }
    }

    private fun reviewImport() {
        val draft = importDraft ?: return
        val browser = draft is ControlImport.Browser
        val appData = draft is ControlImport.AppData
        if (appData && !controlToolDataRestoreAllowed(activity)) {
            discard(draft)
            importDraft = null
            localStatus = R.string.rc_transfer_import_stop
            announce()
            return
        }
        val title = when {
            browser -> activity.getString(R.string.rc_transfer_import_browser_title)
            appData -> activity.getString(R.string.rc_transfer_import_app_title)
            else -> activity.getString(R.string.rc_transfer_import_settings_title)
        }
        val detail = if (browser) {
            activity.getString(R.string.rc_transfer_import_browser_warning)
        } else if (appData) {
            activity.getString(R.string.rc_transfer_import_app_warning)
        } else {
            activity.getString(R.string.rc_transfer_import_settings_warning)
        }
        showConfirmation(importRow, title, detail, activity.getString(R.string.rc_transfer_import), onCancel = {
            discard(draft)
            importDraft = null
            localStatus = R.string.rc_transfer_import_cancelled
            announce()
        }) {
            importDraft = null
            val appDataBlocked = appData && !controlToolDataRestoreAllowed(activity)
            if (active != null || settingsQueued || browserQueued || !stillAllowed() || !isUnlocked(activity) || appDataBlocked) {
                discard(draft)
                localStatus = when {
                    appDataBlocked -> R.string.rc_transfer_import_stop
                    browser && browserQueued -> R.string.rc_transfer_import_restart
                    else -> R.string.rc_transfer_import_cancelled
                }
                announce()
            } else {
                val context = activity.applicationContext
                val id = UUID.randomUUID().toString()
                operation = id
                active = if (browser) Kind.BROWSER else Kind.SETTINGS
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
                        restoreNow -> R.string.rc_transfer_import_browser_success
                        browser -> R.string.rc_transfer_import_browser_ready
                        appData -> R.string.rc_transfer_import_app_success
                        else -> R.string.rc_transfer_import_settings_success
                    }
                    main.post {
                        settingsQueued = retrySettings
                        if (!browser && success) importedPrepared = prepared
                        if (browser) browserQueued = retryBrowser
                        finish(id, message, refresh = !browser && success)
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun chooseDocument(kind: Kind) {
        pending = kind
        pendingPreparedBearer = kind != Kind.BROWSER && preparedBearer() != null
        operation = null
        localStatus = 0
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = kind.mimeType
                putExtra(Intent.EXTRA_TITLE, kind.filename)
            }, requestCode)
        } catch (_: Exception) {
            pending = null
            pendingPreparedBearer = false
            localStatus = R.string.rc_transfer_picker_failed
        }
        announce()
    }

    fun onActivityResult(request: Int, result: Int, data: Intent?): Boolean {
        if (request == importRequestCode) {
            receiveImport(result, data)
            return true
        }
        if (request != requestCode) return false
        val kind = pending ?: return true
        val needsPreparedBearer = pendingPreparedBearer
        pending = null
        pendingPreparedBearer = false
        val uri = data?.data
        if (result != Activity.RESULT_OK) {
            localStatus = R.string.rc_transfer_export_cancelled
            announce()
            return true
        }
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT ||
            !runCatching { DocumentsContract.isDocumentUri(activity, uri) }.getOrDefault(false)
        ) {
            localStatus = R.string.rc_transfer_export_start_failed
            announce()
            return true
        }
        val context = activity.applicationContext
        if (!isUnlocked(context) || active != null || (kind == Kind.BROWSER && browserBusy) || activity.isFinishing || activity.isDestroyed) {
            localStatus = R.string.rc_transfer_export_start_failed
            worker.execute { removeDocument(context, uri) }
            announce()
            return true
        }
        val transientBearer = if (needsPreparedBearer) preparedBearer() else null
        val preparedBearerMissing = needsPreparedBearer && transientBearer == null
        val id = UUID.randomUUID().toString()
        operation = id
        active = kind
        if (kind == Kind.BROWSER) markBrowserStarted()
        val browserClosed = kind != Kind.BROWSER || runCatching {
            observers.mapNotNull { it.get() }.forEach { it.closeBrowser() }
        }.isSuccess
        updateObservers()
        worker.execute {
            val message = if (preparedBearerMissing) {
                val removed = removeDocument(context, uri)
                if (removed) R.string.rc_transfer_prepared_missing
                else R.string.rc_transfer_prepared_missing_empty
            } else writeArchive(context, uri, kind, transientBearer, browserClosed)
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
        private val main = Handler(Looper.getMainLooper())
        private val worker = Executors.newSingleThreadExecutor()
        // Main-thread state shared across activity recreation.
        private var active: Kind? = null
        private var lastOperation: String? = null
        private var lastResult = 0
        private val observers = mutableListOf<WeakReference<ControlExports>>()
        private var restoring = false
        private var launchChecked = false
        private var importedPrepared: String? = null
        fun takeImportedPreparedBearer() = importedPrepared.also { importedPrepared = null }
        private var browserStarted = false
        fun markBrowserStarted() { browserStarted = true }
        private var settingsQueued = false
        private var browserQueued = false
        private var launchStatus = 0
        val browserBusy get() = !launchChecked || restoring || settingsQueued || active == Kind.BROWSER || browserQueued

        private fun recoverAtLaunch(context: Context) {
            if (launchChecked || !isUnlocked(context)) return
            launchChecked = true
            browserQueued = pendingBrowserImport(context).exists()
            val settingsPending = pendingSettingsImport(context).exists()
            val settingsEdit = isPendingPhoneSettingsEdit(context)
            settingsQueued = settingsPending
            if (browserQueued || settingsPending) {
                active = if (browserQueued) Kind.BROWSER else Kind.SETTINGS
                restoring = true
            }
            val browserPending = browserQueued
            worker.execute {
                runCatching { removeControlTree(File(context.cacheDir, "control-import")) }
                if (!browserPending && !settingsPending) return@execute
                val settings = runCatching { if (settingsPending) activateSettingsImport(context) else null }
                val browserOk = !browserPending || runCatching { activateControlBrowserImport(context) }.isSuccess
                val retrySettings = pendingSettingsImport(context).exists()
                main.post {
                    settingsQueued = retrySettings
                    if (settings.isSuccess && settingsPending) importedPrepared = settings.getOrNull()
                    browserQueued = !browserOk
                    launchStatus = when {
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
            active = null
            restoring = false
            lastOperation = id
            lastResult = message
            for (observer in observers.mapNotNull { it.get() }) {
                if (id == null || observer.operation == id || refresh) {
                    observer.operation = null
                    observer.localStatus = message
                }
            }
            updateObservers()
            if (refresh) observers.mapNotNull { it.get() }.forEach {
                if (it::refreshSettings.isInitialized && !it.activity.isFinishing && !it.activity.isDestroyed) it.refreshSettings()
            }
        }

        private fun updateObservers() {
            observers.removeAll { it.get() == null }
            observers.mapNotNull { it.get() }.forEach { it.announce() }
        }

        private fun isUnlocked(context: Context) = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true

        private fun removeDocument(context: Context, uri: Uri) = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)

        private fun writeArchive(context: Context, uri: Uri, kind: Kind, transientBearer: String?, browserClosed: Boolean): Int {
            val open = {
                check(isUnlocked(context) && browserClosed)
                context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Document unavailable")
            }
            val remove = { removeDocument(context, uri) }
            val result = when (kind) {
                Kind.BROWSER -> writeControlExportArchive(open, remove) { writeBrowser(context, it) }
                Kind.SETTINGS -> writeControlExportFile(open, remove) { output ->
                    val cache = File(context.cacheDir.canonicalFile, "control-import")
                    check(cache.isDirectory || cache.mkdir())
                    val stage = Files.createTempDirectory(cache.toPath(), "app-export-").toFile()
                    try {
                        val archive = File(stage, "app-data.zip")
                        val settings = controlSettingsBackup(context, transientBearer).toString(2).toByteArray(Charsets.UTF_8)
                        try {
                            PhoneAppTools.withExclusiveData {
                                ZipOutputStream(archive.outputStream().buffered()).use { zip ->
                                    writeControlToolDataArchive(
                                        context.filesDir.canonicalFile, File(stage, topicsDatabase), zip,
                                        settings, PhoneAppTools::snapshotTopics,
                                    )
                                }
                            }
                        } finally {
                            settings.fill(0)
                        }
                        archive.inputStream().use {
                            copyControlBytes(it, output, maxProfileBytes + 80L * 1024 * 1024, ::checkControlExportInterrupted)
                        }
                    } finally {
                        runCatching { removeControlTree(stage) }
                    }
                    true
                }
            }
            return when (result) {
                is ControlExportArchiveResult.Saved -> when {
                    kind == Kind.SETTINGS -> R.string.rc_transfer_export_app_success
                    result.value -> R.string.rc_transfer_export_browser_success
                    else -> R.string.rc_transfer_export_browser_partial
                }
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

        private fun writeBrowser(context: Context, zip: ZipOutputStream): Boolean {
            val preferences = browserContentPreferences(context)
            val origins = exportBrowserAdExceptions(preferences.getStringSet("unblocked_origins", null).orEmpty())
            val data = context.dataDir.canonicalFile
            val root = File(data, "app_webview")
            check(root.canonicalFile == root && !Files.isSymbolicLink(root.toPath()))
            val hasProfile = root.isDirectory
            check(!root.exists() || hasProfile)
            val flushed = !hasProfile || runCatching { CookieManager.getInstance().flush() }.isSuccess
            val copied = !hasProfile || copyProfile(data, root, zip, "app_webview", ProfileBudget())
            val visitsReadable = (preferences.getString("recent_visits", null)?.length ?: 0) <= maxBrowserHistoryChars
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
            return flushed && copied && visitsReadable && protectedMedia.size <= maxBrowserExportOrigins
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
            require(++budget.count <= maxProfileEntries && canonical.length() <= budget.remaining)
            val input = try { canonical.inputStream() } catch (_: IOException) { return false }
            input.use {
                zip.putNextEntry(ZipEntry(entry))
                budget.remaining -= copyControlBytes(it, zip, budget.remaining, ::checkControlExportInterrupted)
                zip.closeEntry()
            }
            return true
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
