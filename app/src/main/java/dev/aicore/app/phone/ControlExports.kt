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
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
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
    enum class Kind(val title: String, val archive: String, val disclosure: String) {
        BROWSER(
            "Export browser profile", "Control-browser-profile.zip",
            "This closes Control's open browser tabs and saves an unencrypted ZIP of its WebView profile. " +
                "It can include browsing data, cookies, site storage, and active sign-ins. Anyone with the ZIP may be able " +
                "to use those sign-ins. Android Keystore keys cannot be exported, and some private or live data may be " +
                "missing. Keep the ZIP somewhere private.",
        ),
        SETTINGS(
            "Export app settings", "Control-app-settings.zip",
            "This saves an unencrypted ZIP of Control's settings and configured credentials, including controller and " +
                "tunnel tokens. Anyone with the ZIP may be able to use those credentials. Keep the ZIP somewhere private.",
        ),
    }

    private var confirmation: NativeFloatingDialog? = null
    private var pending = Kind.entries.firstOrNull { it.name == savedState?.getString(pendingKey) }
    private var localStatus = savedState?.getString(statusKey).orEmpty()
    private var operation = savedState?.getString(operationKey)
    val busy get() = pending != null || active != null
    val status: String
        get() = when {
            pending != null -> "Waiting for a save location."
            active != null -> "Saving export..."
            operation != null && operation == lastOperation -> lastResult
            operation != null -> "Export interrupted. Check the selected location before trying again."
            else -> localStatus
        }

    init {
        observers.add(WeakReference(this))
    }

    fun saveState(state: Bundle) {
        state.putString(pendingKey, pending?.name)
        val complete = operation != null && operation == lastOperation
        state.putString(statusKey, if (complete) lastResult else localStatus)
        state.putString(operationKey, operation.takeUnless { complete })
    }

    fun dismissConfirmation() {
        val current = confirmation
        confirmation = null
        current?.dismiss()
    }

    fun close() {
        dismissConfirmation()
        observers.removeAll { it.get() == null || it.get() === this }
    }

    fun confirm(anchor: View, kind: Kind, stillAllowed: () -> Boolean) {
        if (confirmation != null || busy || !stillAllowed() || !isUnlocked(activity)) return
        lateinit var dialog: NativeFloatingDialog
        dialog = NativeFloatingDialog(anchor, anchor.resources.displayMetrics.density, ::dismissConfirmation) { context, _, _ ->
            val style = PhoneStyle(context)
            val padding = style.dp(16)
            val palette = style.componentPalette
            val cancel = style.button("Cancel", action = ::dismissConfirmation)
            val next = style.button("Choose location", primary = true) {
                if (confirmation === dialog) {
                    dismissConfirmation()
                    if (!busy && stillAllowed() && isUnlocked(activity)) chooseDocument(kind)
                }
            }.apply { filterTouchesWhenObscured = true }
            val disclosure = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, padding, padding, padding)
                addView(style.text(kind.title, heading = true))
                addView(style.text(kind.disclosure).apply { setPadding(0, style.dp(8), 0, style.dp(12)) })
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
                ViewCompat.setAccessibilityPaneTitle(surface, kind.title)
            }, { cancel.close(); next.close() })
        }
        confirmation = dialog
        dialog.setTitle(kind.title)
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            setLayout(MATCH_PARENT, MATCH_PARENT)
        }
        dialog.setCanceledOnTouchOutside(false)
        dialog.onBackPressedDispatcher.addCallback(dialog, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = dismissConfirmation()
        })
        dialog.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_ESCAPE) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dismissConfirmation()
            true
        }
        dialog.setOnDismissListener { if (confirmation === dialog) confirmation = null }
        dialog.show()
    }

    @Suppress("DEPRECATION")
    private fun chooseDocument(kind: Kind) {
        pending = kind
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
            localStatus = "Android's document picker could not be opened."
        }
        announce()
    }

    fun onActivityResult(request: Int, result: Int, data: Intent?): Boolean {
        if (request != requestCode) return false
        val kind = pending ?: return true
        pending = null
        val uri = data?.data
        if (result != Activity.RESULT_OK) {
            localStatus = "Export cancelled."
            announce()
            return true
        }
        if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT ||
            !DocumentsContract.isDocumentUri(activity, uri) || !isUnlocked(activity) || active != null
        ) {
            localStatus = "Export could not start. Check the selected location and try again."
            announce()
            return true
        }
        val context = activity.applicationContext
        val transientBearer = if (kind == Kind.SETTINGS) preparedBearer() else null
        val id = UUID.randomUUID().toString()
        operation = id
        active = kind
        if (kind == Kind.BROWSER) observers.mapNotNull { it.get() }.forEach { it.closeBrowser() }
        updateObservers()
        worker.execute {
            val message = writeArchive(context, uri, kind, transientBearer)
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
        private const val pendingKey = "control.export.pending"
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

        private fun writeArchive(context: Context, uri: Uri, kind: Kind, transientBearer: String?): String {
            val resolver = context.contentResolver
            return try {
                check(isUnlocked(context))
                val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("Document unavailable")
                val complete = ZipOutputStream(output.buffered()).use { zip ->
                    when (kind) {
                        Kind.BROWSER -> writeBrowser(context, zip)
                        Kind.SETTINGS -> writeSettings(context, zip, transientBearer)
                    }
                }
                when {
                    kind == Kind.BROWSER && !complete -> "Browser export saved. Some profile data could not be flushed or read."
                    kind == Kind.BROWSER -> "Browser export saved. Some private or live data may be missing."
                    else -> "App settings export saved. Keep the ZIP private."
                }
            } catch (_: Exception) {
                val removed = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
                if (removed) "Export failed. The incomplete file was removed."
                else "Export failed. Check the selected location for an incomplete file."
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
            zip.writeJson("browser-settings.json", JSONObject()
                .put("schemaVersion", 1)
                .put("webViewProfilePresent", hasProfile)
                .put("blockAds", preferences.getBoolean("block_ads", true))
                .put("limitations", "Some WebView state may be changing, private, or bound to this device."))
            return flushed && copied
        }

        private fun copyProfile(parent: File, path: File, zip: ZipOutputStream, entry: String): Boolean {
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
                it.copyTo(zip)
                zip.closeEntry()
            }
            return true
        }

        private fun writeSettings(context: Context, zip: ZipOutputStream, transientBearer: String?): Boolean {
            val selection = context.getSharedPreferences("rc.target-selection", Context.MODE_PRIVATE)
            val provisioning = deviceStorage(context).getSharedPreferences("control.provisioning", Context.MODE_PRIVATE)
            val settings = JSONObject()
                .put("schemaVersion", 1)
                .put("theme", PhoneTheme.mode(context).name)
                .put("selectedTargets", selection.getStringSet("rc.setup.selectedTargets", null)?.sorted()?.let { JSONArray(it) })
                .put("rootSelected", selection.getBoolean("rc.rootSelected", false))
                .put("backgroundAvailability", BridgeAvailabilityService.profileId(context) != null)
                .put("controllerForgotten", provisioning.getBoolean("controllerForgotten", false))
                .put("tunnelProvider", PhoneTunnel.provider(context).name)
                .put("browserBlockAds", context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)
                    .getBoolean("block_ads", true))
            val store = RememberedControllerStore(context)
            when (val current = store.peek()) {
                is RememberedControllerRead.Ready -> {
                    val credential = store.loadForStart(current.value) { isUnlocked(context) }
                    check(credential is RememberedControllerRead.Ready)
                    val profile = credential.value.profile
                    settings.put("controller", JSONObject().put("id", profile.id).put("label", profile.label)
                        .put("kind", profile.kind.name).put("origin", profile.origin).put("bearer", credential.value.bearer))
                }
                RememberedControllerRead.Missing -> Unit
                else -> throw IOException("Controller storage unavailable")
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
