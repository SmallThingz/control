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
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.R
import dev.aicore.app.phone.browser.BrowserAddress
import dev.aicore.app.phone.browser.BrowserHistory
import dev.aicore.app.phone.browser.BrowserProtectedMedia
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeSurfaceStyle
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
    enum class Kind(val title: String, val detail: String, val filename: String, val mimeType: String, val disclosure: String) {
        SETTINGS("Export app data", "Save settings, credentials, skills, memory and messages", "control-data.zip", "application/zip",
            "This saves your settings, controller credentials, tunnel tokens, skills, memory and local messages in an unencrypted ZIP. " +
                "Anyone with the ZIP may be able to use those credentials. Keep it somewhere private."),
        BROWSER("Export browser data", "Save browser data, including cookies", "control-browser.zip", "application/zip",
            "This closes open tabs and saves an unencrypted WebView profile, including recent visits, site settings, " +
                "cookies, storage and active sign-ins. Anyone with the ZIP may be able to use those sign-ins. " +
                "Some live or device-bound data may be missing. Keep the ZIP somewhere private."),
    }

    private var confirmation: NativeFloatingDialog? = null
    private var pending = Kind.entries.firstOrNull { it.name == savedState?.getString(pendingKey) }
    private var pendingPreparedBearer = pending != null && pending != Kind.BROWSER && savedState?.getBoolean(preparedKey) == true
    private var localStatus = if (savedState?.getBoolean(importReviewKey) == true) {
        "Import interrupted. Choose the file again."
    } else savedState?.getString(statusKey).orEmpty()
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
            pending != null -> "Waiting for a save location."
            active != null -> if (restoring) "Restoring backup…" else "Saving export…"
            importInPicker -> "Waiting for a backup file."
            importReading -> "Reading backup…"
            importDraft != null -> "Review the import."
            operation != null && operation == lastOperation -> lastResult
            operation != null -> "Transfer interrupted. Check the selected location before trying again."
            else -> localStatus.ifEmpty { launchStatus }
        }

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
        state.putString(statusKey, if (complete) lastResult else localStatus)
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
            localStatus = "Import cancelled."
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
        importRow.bind("Import backup", "Choose an app or browser backup", icon = importIcon, onClick = if (enabled && !browserQueued) ({
            if (activity.hasWindowFocus()) chooseImport()
        }) else null)
        exportRows.forEach { (kind, row) ->
            val available = kind != Kind.BROWSER || !browserQueued
            row.bind(kind.title, kind.detail, icon = exportIcons.getValue(kind), onClick = if (enabled && available) ({
                if (activity.hasWindowFocus()) confirm(row, kind, stillAllowed)
            }) else null)
        }
        transferStatus.text = status
        transferStatus.visibility = if (status.isNotEmpty()) View.VISIBLE else View.GONE
        if (importDraft != null && confirmation == null && activity.hasWindowFocus()) reviewImport()
    }

    fun confirm(anchor: View, kind: Kind, stillAllowed: () -> Boolean) {
        if (confirmation != null || busy || !stillAllowed() || !isUnlocked(activity)) return
        showConfirmation(anchor, kind.title, kind.disclosure, "Choose location", onCancel = {}) {
            if (!busy && stillAllowed() && isUnlocked(activity)) chooseDocument(kind)
        }
    }

    private fun showConfirmation(anchor: View, title: String, message: String, action: String,
                                 onCancel: () -> Unit, onConfirm: () -> Unit) {
        lateinit var dialog: NativeFloatingDialog
        fun cancel() {
            if (confirmation !== dialog) return
            dismissDialog()
            onCancel()
        }
        dialog = NativeFloatingDialog(anchor, anchor.resources.displayMetrics.density, ::cancel) { context, _, _ ->
            val style = PhoneStyle(context)
            val padding = style.dp(16)
            val palette = style.componentPalette
            val cancel = style.button("Cancel", action = ::cancel)
            val next = style.button(action, primary = true) {
                if (confirmation === dialog) {
                    dismissDialog()
                    onConfirm()
                }
            }.apply { filterTouchesWhenObscured = true }
            val disclosure = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, padding, padding, padding)
                addView(style.text(title, heading = true))
                addView(style.text(message).apply { setPadding(0, style.dp(8), 0, style.dp(12)) })
                addView(style.actionPair(cancel, next), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            val surface = NativeSurface(context, NativeSurfaceStyle(palette.raised, outlineColor = palette.outline)).apply {
                addView(ScrollView(context).apply { addView(disclosure) }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            val root = FrameLayout(context).apply {
                setPadding(padding, padding, padding, padding)
                ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                    val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    view.setPadding(edges.left + padding, edges.top + padding, edges.right + padding, edges.bottom + padding)
                    insets
                }
                addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            NativeFloatingDialogContent(root, surface, {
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
        localStatus = ""
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "application/zip", "application/x-zip-compressed",
                    "application/octet-stream", "text/plain"))
            }, importRequestCode)
        } catch (_: Exception) {
            importInPicker = false
            localStatus = "Android's document picker could not be opened."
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
            localStatus = if (result != Activity.RESULT_OK) "Import cancelled."
            else "The selected backup could not be opened."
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
                if (draft == null) current.localStatus = "Choose a complete Control app or browser backup within the backup limits."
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
            localStatus = "Fully stop the connection before importing app data."
            announce()
            return
        }
        val title = when {
            browser -> "Import browser data?"
            appData -> "Import app data?"
            else -> "Import settings and credentials?"
        }
        val detail = if (browser) {
            "This closes open tabs and replaces browser history, site settings, cookies and saved sign-ins. " +
                "If the browser has run since Control started, fully stop and reopen Control to finish. Only import a backup you trust."
        } else if (appData) {
            "This restores settings and credentials, and replaces your local skills, memory and messages. Only import a backup you trust."
        } else {
            "This restores appearance, command target selections and tunnel provider, and replaces credentials included in the file. " +
                "It stops background connection for the previous controller. Press Start to connect again."
        }
        showConfirmation(importRow, title, detail, "Import", onCancel = {
            discard(draft)
            importDraft = null
            localStatus = "Import cancelled."
            announce()
        }) {
            importDraft = null
            val appDataBlocked = appData && !controlToolDataRestoreAllowed(activity)
            if (active != null || settingsQueued || browserQueued || !stillAllowed() || !isUnlocked(activity) || appDataBlocked) {
                discard(draft)
                localStatus = when {
                    appDataBlocked -> "Fully stop the connection before importing app data."
                    browser && browserQueued -> "Restart Control to finish the pending browser import."
                    else -> "Import cancelled."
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
                        !success && (retrySettings || retryBrowser) -> "Import could not finish. Free storage if needed, then fully stop and reopen Control to recover."
                        !success && appData -> "App data import failed. Previous app data was kept."
                        !success && !browser -> "Import failed. Previous settings and credentials were kept."
                        !success -> "Browser import failed. Check available storage and retry."
                        restoreNow -> "Browser data imported."
                        browser -> "Browser backup ready. Fully stop and reopen Control to finish the import."
                        appData -> "App data imported."
                        else -> "Settings and credentials imported."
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
        localStatus = ""
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = kind.mimeType
                putExtra(Intent.EXTRA_TITLE, kind.filename)
            }, requestCode)
        } catch (_: Exception) {
            pending = null
            pendingPreparedBearer = false
            localStatus = "Android's document picker could not be opened."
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
            localStatus = "Export cancelled."
            announce()
            return true
        }
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT ||
            !runCatching { DocumentsContract.isDocumentUri(activity, uri) }.getOrDefault(false)
        ) {
            localStatus = "Export could not start. Check the selected location and try again."
            announce()
            return true
        }
        val context = activity.applicationContext
        if (!isUnlocked(context) || active != null || (kind == Kind.BROWSER && browserBusy) || activity.isFinishing || activity.isDestroyed) {
            localStatus = "Export could not start. Check the selected location and try again."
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
                "The prepared controller credential is no longer available. Prepare it again and retry export." +
                    if (removed) "" else " Check the selected location for an empty file."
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
        private var lastResult = ""
        private val observers = mutableListOf<WeakReference<ControlExports>>()
        private var restoring = false
        private var launchChecked = false
        private var importedPrepared: String? = null
        fun takeImportedPreparedBearer() = importedPrepared.also { importedPrepared = null }
        private var browserStarted = false
        fun markBrowserStarted() { browserStarted = true }
        private var settingsQueued = false
        private var browserQueued = false
        private var launchStatus = ""
        val browserBusy get() = !launchChecked || active == Kind.BROWSER || browserQueued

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
                        settingsEdit && !browserPending && retrySettings -> context.getString(R.string.rc_tunnel_apply_failed)
                        settingsEdit && !browserPending && settings.isFailure -> context.getString(R.string.rc_settings_interrupted)
                        settingsEdit && !browserPending -> context.getString(R.string.rc_tunnel_applied)
                        !browserOk || retrySettings -> "Restore could not finish. Check storage and restart Control."
                        settings.isFailure -> "App import interrupted. Previous app data was kept."
                        else -> "Backup restored."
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

        private fun finish(id: String?, message: String, refresh: Boolean) {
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

        private fun writeArchive(context: Context, uri: Uri, kind: Kind, transientBearer: String?, browserClosed: Boolean): String {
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
                    kind == Kind.SETTINGS -> "App data saved. Keep the ZIP private."
                    result.value -> "Browser export saved. Some private or live data may be missing."
                    else -> "Browser export saved. Some browser data could not be included."
                }
                is ControlExportArchiveResult.Failed -> {
                    val outcome = if (result.interrupted) "Export interrupted." else "Export failed."
                    outcome + if (result.removed) " The incomplete file was removed."
                    else " Check the selected location for an incomplete file."
                }
            }
        }

        private fun writeBrowser(context: Context, zip: ZipOutputStream): Boolean {
            val preferences = context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)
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
                .put("blockAds", preferences.getBoolean("block_ads", true))
                .put("cookiesAllowed", preferences.getBoolean("cookies_allowed", true))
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
