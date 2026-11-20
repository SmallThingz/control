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
    enum class Kind(val title: String, val detail: String, val archive: String, val disclosure: String) {
        CONTROLLER(
            "Export controller", "Save a copy of the on-device controller credential", "control-controller.zip",
            "The ZIP contains an unencrypted on-device controller credential. Anyone with the ZIP may be able to " +
                "use that credential. Keep it somewhere private.",
        ),
        BROWSER(
            "Export browser profile", "Save browser data, including cookies", "control-browser-profile.zip",
            "This closes control's open browser tabs and saves an unencrypted ZIP of its WebView profile. " +
                "It can include recent visits, site settings, cookies, site storage, and active sign-ins. Anyone with " +
                "the ZIP may be able to use those sign-ins. Android Keystore keys cannot be exported, and some private " +
                "or live data may be missing. Keep the ZIP somewhere private.",
        ),
        SETTINGS(
            "Export app settings", "Save settings and configured credentials", "control-app-settings.zip",
            "This saves an unencrypted ZIP of control's settings and configured credentials, including controller and " +
                "tunnel tokens. Anyone with the ZIP may be able to use those credentials. Keep the ZIP somewhere private.",
        ),
    }

    private var confirmation: NativeFloatingDialog? = null
    private var pending = Kind.entries.firstOrNull { it.name == savedState?.getString(pendingKey) }
    private var pendingPreparedBearer = pending != null && pending != Kind.BROWSER && savedState?.getBoolean(preparedKey) == true
    private var localStatus = if (savedState?.getBoolean(importReviewKey) == true) {
        "Controller import interrupted. Choose the file again."
    } else savedState?.getString(statusKey).orEmpty()
    private var operation = savedState?.getString(operationKey)
    private var importInPicker = savedState?.getBoolean(importPickerKey) == true
    private var importReading = false
    private var importApplying = false
    private var importGeneration = 0
    private var importDraft: String? = null
    private lateinit var importRow: NativeSettingsRow
    private lateinit var exportRows: Map<Kind, NativeSettingsRow>
    private lateinit var transferStatus: TextView
    private lateinit var stillAllowed: () -> Boolean
    private lateinit var applyController: (String, (Boolean) -> Unit) -> Unit
    private lateinit var hasLocalController: () -> Boolean
    val busy get() = pending != null || active != null || importInPicker || importReading || importApplying || importDraft != null
    val status: String
        get() = when {
            pending != null -> "Waiting for a save location."
            active != null -> "Saving export..."
            importInPicker -> "Waiting for a controller file."
            importReading -> "Reading controller file..."
            importDraft != null -> "Review the controller import."
            importApplying -> "Saving controller credential..."
            operation != null && operation == lastOperation -> lastResult
            operation != null -> "Export interrupted. Check the selected location before trying again."
            else -> localStatus
        }

    init {
        observers.add(WeakReference(this))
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
            importDraft = null
            importReading = false
            localStatus = "Controller import cancelled."
        }
    }

    fun close() {
        dismissConfirmation()
        observers.removeAll { it.get() == null || it.get() === this }
    }

    fun buildSettings(
        group: NativeGroupLayout,
        style: PhoneStyle,
        stillAllowed: () -> Boolean,
        applyController: (String, (Boolean) -> Unit) -> Unit,
        hasLocalController: () -> Boolean = { true },
    ) {
        this.stillAllowed = stillAllowed
        this.applyController = applyController
        this.hasLocalController = hasLocalController
        fun row(divider: Boolean) = NativeSettingsRow(activity, style.componentPalette).apply {
            filterTouchesWhenObscured = true
            group.addRow(this, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = divider })
        }
        importRow = row(false)
        exportRows = listOf(Kind.CONTROLLER, Kind.SETTINGS, Kind.BROWSER).associateWith { row(true) }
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
        importRow.bind("Import controller", "Choose a control JSON or ZIP file", onClick = if (enabled) ({
            if (activity.hasWindowFocus()) chooseImport()
        }) else null)
        exportRows.forEach { (kind, row) ->
            val available = kind != Kind.CONTROLLER || hasLocalController()
            val detail = if (available) kind.detail else "Prepare or save a controller credential first"
            row.bind(kind.title, detail, onClick = if (enabled && available) ({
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
            localStatus = if (result != Activity.RESULT_OK) "Controller import cancelled."
            else "The selected controller file could not be opened."
            announce()
            return
        }
        val context = activity.applicationContext
        val owner = WeakReference(this)
        val generation = ++importGeneration
        importReading = true
        announce()
        worker.execute {
            val bearer = runCatching {
                check(isUnlocked(context))
                requireNotNull(context.contentResolver.openInputStream(uri)).use(::readControlControllerImport)
            }.getOrNull()
            main.post {
                val current = owner.get() ?: return@post
                if (current.importGeneration != generation || current.activity.isDestroyed) return@post
                current.importReading = false
                current.importDraft = bearer
                if (bearer == null) current.localStatus = "Select a valid control JSON or ZIP with an on-device controller credential."
                current.announce()
            }
        }
    }

    private fun reviewImport() {
        showConfirmation(importRow, "Import controller?",
            "This replaces the saved controller credential and turns off background connection for the previous controller. " +
                "Control waits for you to press Start before connecting.", "Import controller", onCancel = {
                importDraft = null
                localStatus = "Controller import cancelled."
                announce()
            }) {
                val bearer = importDraft
                importDraft = null
                if (bearer == null || active != null || !stillAllowed() || !isUnlocked(activity)) {
                    localStatus = "Controller import cancelled."
                    announce()
                } else {
                    importApplying = true
                    announce()
                    applyController(bearer) { saved ->
                        importApplying = false
                        localStatus = if (saved) "Controller credential imported." else "Controller credential could not be saved."
                        if (!activity.isDestroyed) announce()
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
                type = "application/zip"
                putExtra(Intent.EXTRA_TITLE, kind.archive)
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
        if (!isUnlocked(context) || active != null || activity.isFinishing || activity.isDestroyed) {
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
                active = null
                lastOperation = id
                lastResult = message
                for (observer in observers.mapNotNull { it.get() }) {
                    if (observer.operation == id) {
                        observer.operation = null
                        observer.localStatus = message
                    }
                }
                updateObservers()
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
        val browserBusy get() = active == Kind.BROWSER

        private fun updateObservers() {
            observers.removeAll { it.get() == null }
            observers.mapNotNull { it.get() }.forEach { it.announce() }
        }

        private fun isUnlocked(context: Context) = context.getSystemService(UserManager::class.java)?.isUserUnlocked == true

        private fun removeDocument(context: Context, uri: Uri) = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)

        private fun writeArchive(context: Context, uri: Uri, kind: Kind, transientBearer: String?, browserClosed: Boolean): String {
            val result = writeControlExportArchive(
                open = {
                    check(isUnlocked(context) && browserClosed)
                    context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Document unavailable")
                },
                removeIncomplete = { removeDocument(context, uri) },
            ) { zip ->
                when (kind) {
                    Kind.BROWSER -> writeBrowser(context, zip)
                    Kind.SETTINGS -> writeSettings(context, zip, transientBearer)
                    Kind.CONTROLLER -> writeController(context, zip, transientBearer)
                }
            }
            return when (result) {
                is ControlExportArchiveResult.Saved -> when {
                    kind == Kind.CONTROLLER -> "Controller export saved. Keep the ZIP private."
                    kind != Kind.BROWSER -> "App settings export saved. Keep the ZIP private."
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
            val data = context.dataDir.canonicalFile
            val root = File(data, "app_webview")
            check(root.canonicalFile == root && !Files.isSymbolicLink(root.toPath()))
            val hasProfile = root.isDirectory
            check(!root.exists() || hasProfile)
            val flushed = !hasProfile || runCatching { CookieManager.getInstance().flush() }.isSuccess
            val copied = !hasProfile || copyProfile(data, root, zip, "app_webview")
            val preferences = context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)
            val visitsReadable = (preferences.getString("recent_visits", null)?.length ?: 0) <= maxBrowserHistoryChars
            val visits = JSONArray()
            if (visitsReadable) BrowserHistory(preferences).recent().forEach { entry ->
                visits.put(JSONObject().put("url", entry.url).put("title", entry.title))
            }
            val origins = browserExportOrigins(preferences.getStringSet("unblocked_origins", null).orEmpty())
            val protectedMedia = browserExportOrigins(preferences.getStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, null).orEmpty())
            zip.writeJson("browser-settings.json", JSONObject()
                .put("schemaVersion", 1)
                .put("webViewProfilePresent", hasProfile)
                .put("blockAds", preferences.getBoolean("block_ads", true))
                .put("cookiesAllowed", preferences.getBoolean("cookies_allowed", true))
                .put("unblockedOrigins", JSONArray(origins.take(maxBrowserExportOrigins)))
                .put("protectedMediaOrigins", JSONArray(protectedMedia.take(maxBrowserExportOrigins)))
                .put("recentVisits", visits)
                .put("limitations", "Some WebView state may be changing, private, or bound to this device."))
            return flushed && copied && visitsReadable && origins.size <= maxBrowserExportOrigins &&
                protectedMedia.size <= maxBrowserExportOrigins
        }

        private fun copyProfile(parent: File, path: File, zip: ZipOutputStream, entry: String): Boolean {
            checkControlExportInterrupted()
            val canonical = path.canonicalFile
            if (canonical.parentFile != parent || Files.isSymbolicLink(path.toPath()) || '\\' in path.name) return false
            if (canonical.isDirectory) {
                val children = canonical.listFiles() ?: return false
                var complete = true
                for (child in children) {
                    if (!copyProfile(canonical, child, zip, "$entry/${child.name}")) complete = false
                }
                return complete
            }
            if (!canonical.isFile) return false
            val input = try { canonical.inputStream() } catch (_: IOException) { return false }
            input.use {
                zip.putNextEntry(ZipEntry(entry))
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                try {
                    while (true) {
                        checkControlExportInterrupted()
                        val count = it.read(buffer)
                        if (count == -1) break
                        zip.write(buffer, 0, count)
                    }
                } finally {
                    buffer.fill(0)
                }
                zip.closeEntry()
            }
            return true
        }

        private fun writeController(context: Context, zip: ZipOutputStream, transientBearer: String?): Boolean {
            val bearer = transientBearer ?: readSavedController(context)
                ?.takeIf { it.profile.kind == RememberedControllerKind.ON_DEVICE_MCP }?.bearer
            zip.writeJson("controller.json", JSONObject().put("schemaVersion", 1)
                .put("kind", RememberedControllerKind.ON_DEVICE_MCP.name).put("bearer", requireNotNull(bearer)))
            return true
        }

        private fun readSavedController(context: Context): RememberedControllerCredentials? {
            val store = RememberedControllerStore(context)
            return when (val current = store.peek()) {
                is RememberedControllerRead.Ready -> {
                    val credential = store.loadForStart(current.value) { isUnlocked(context) }
                    check(credential is RememberedControllerRead.Ready)
                    credential.value
                }
                RememberedControllerRead.Missing -> null
                else -> throw IOException("Controller storage unavailable")
            }
        }

        private fun writeSettings(context: Context, zip: ZipOutputStream, transientBearer: String?): Boolean {
            val selection = context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE)
            val provisioning = deviceStorage(context).getSharedPreferences("control.provisioning", Context.MODE_PRIVATE)
            val settings = JSONObject()
                .put("schemaVersion", 1)
                .put("theme", PhoneTheme.mode(context).name)
                .put("selectedTargets", selection.getStringSet("rc.setup.selectedTargets", null)?.sorted()?.let { JSONArray(it) })
                .put("rootSelected", selection.getBoolean("rc.rootSelected", false))
                .put("backgroundAvailability", BridgeAvailabilityService.keepSessionsInBackground(context))
                .put("controllerForgotten", provisioning.getBoolean("controllerForgotten", false))
                .put("tunnelProvider", PhoneTunnel.provider(context).name)
                .put("browserBlockAds", context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)
                    .getBoolean("block_ads", true))
            readSavedController(context)?.let { credential ->
                val profile = credential.profile
                settings.put("controller", JSONObject().put("id", profile.id).put("label", profile.label)
                    .put("kind", profile.kind.name).put("origin", profile.origin).put("bearer", credential.bearer))
            }
            transientBearer?.let { settings.put("preparedControllerBearer", it) }
            val tunnel = TunnelConfigStore(context)
            tunnel.chatGptForExport()?.let { config ->
                settings.put("chatgpt", JSONObject().put("tunnelId", config.tunnelId).put("apiKey", config.apiKey)
                    .put("organizationId", config.organizationId))
            }
            tunnel.cloudflareTokenForExport()?.let { settings.put("cloudflareToken", it) }
            zip.writeJson("app-settings.json", settings)
            return true
        }

        private fun ZipOutputStream.writeJson(name: String, json: JSONObject) {
            val bytes = json.toString(2).toByteArray(Charsets.UTF_8)
            try {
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

internal fun browserExportOrigins(origins: Set<String>): List<String> = origins.asSequence()
    .filter { it.length <= 512 && BrowserAddress.httpsOrigin(it) == it }
    .take(maxBrowserExportOrigins + 1)
    .sorted()
    .toList()
