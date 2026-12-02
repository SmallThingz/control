package dev.aicore.app.phone.browser

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.R
import dev.aicore.app.phone.LocalApps
import dev.aicore.app.phone.PhoneStyle
import dev.aicore.app.phone.TermuxWorkspace
import dev.aicore.app.phone.PhoneTheme
import dev.aicore.app.phone.newIdleSerialWorker
import dev.aicore.app.phone.phoneActionUnlocked
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.reverb.ReverbBrowserPanelSetting
import smallthingz.ui.reverb.ReverbBrowserPanelSettings
import smallthingz.ui.reverb.ReverbBrowserPanelSettingsAction
import smallthingz.ui.reverb.ReverbTitledTopBarLayout
import smallthingz.ui.text.view.ParagraphView
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/** Native Apps list and disposable isolated viewer, within the launching browser's task. */
class BrowserAppsActivity : Activity() {
    private val worker by lazy { newIdleSerialWorker() }
    private val store by lazy { BrowserAppStore(this) }
    private val observer by lazy { BrowserAppFolderObserver(this, worker) { if (resumed) readVisibleRoute() } }
    private var backend: LocalBackendSession? = null
    private var backendReady = false
    private var backendError: String? = null
    private lateinit var style: PhoneStyle
    private lateinit var host: FrameLayout
    private var list: ReverbBrowserPanelSettings? = null
    private var selectedId: String? = null
    private var returningId: String? = null
    private var listNotice: Int? = null
    private var expectedInstallation: String? = null
    private class Viewer(val pane: View, val heading: ParagraphView, val host: FrameLayout)
    private class Displayed(var snapshot: BrowserAppSnapshot, val page: WebView, val admitted: AtomicBoolean, val viewer: Viewer)
    private var displayed: Displayed? = null
    private var failedRevision: String? = null
    private var externalDialog: NativePermissionDialog? = null
    private var generation = 0L
    private var resumed = false
    private var back: OnBackInvokedCallback? = null
    private var observingStore = false
    private val storeChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (resumed && intent.action == BrowserAppStore.ACTION_CHANGED) readVisibleRoute()
        }
    }

    private var observingGate = false
    private val gateChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == LocalApps.ACTION_CHANGED &&
                (!intent.getBooleanExtra(LocalApps.EXTRA_ENABLED, true) || !LocalApps.isEnabled(context))) {
                exitApps()
            }
        }
    }

    private fun exitApps() {
        resumed = false
        generation++
        closeBackend()
        if (::host.isInitialized) {
            observer.close()
            clearContent()
        }
        finish()
    }

    private fun appsAvailable(): Boolean {
        if (isFinishing || isDestroyed) return false
        if (LocalApps.isEnabled(this)) return true
        exitApps()
        return false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Application.getProcessName() != "$packageName:browser_apps") {
            finish()
            return
        }
        ContextCompat.registerReceiver(this, gateChanges, IntentFilter(LocalApps.ACTION_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        observingGate = true
        if (!appsAvailable()) return
        val mode = NativeThemeMode.entries.firstOrNull { it.name == intent.getStringExtra(THEME) } ?: NativeThemeMode.SYSTEM
        style = PhoneStyle(this, mode)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        host = FrameLayout(this)
        window.setBackgroundDrawable(style.background())
        setContentView(host)
        WindowCompat.getInsetsController(window, host).apply {
            isAppearanceLightStatusBars = !style.dark
            isAppearanceLightNavigationBars = !style.dark
        }
        ViewCompat.setOnApplyWindowInsetsListener(host) { layout, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime())
            layout.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
        if (Build.VERSION.SDK_INT >= 33) {
            back = OnBackInvokedCallback { navigateBack() }.also {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        }
        selectedId = savedInstanceState?.getString(SELECTED_APP)
        expectedInstallation = savedInstanceState?.getString(SELECTED_INSTALLATION)
        failedRevision = savedInstanceState?.getString(FAILED_REVISION)
        if (selectedId == null) showListStatus(R.string.browser_apps_loading)
        else showViewerStatus(getString(R.string.browser_apps_title), R.string.browser_apps_loading_site)
    }

    override fun onResume() {
        super.onResume()
        if (!::host.isInitialized || !appsAvailable()) return
        resumed = true
        ContextCompat.registerReceiver(this, storeChanges, IntentFilter(BrowserAppStore.ACTION_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        observingStore = true
        // Subscribe before reading so a concurrent committed change invalidates the read.
        readVisibleRoute()
    }

    private fun readVisibleRoute() {
        if (!appsAvailable()) return
        val id = selectedId
        if (id == null) reloadList() else readApp(id)
    }

    override fun onPause() {
        resumed = false
        if (::host.isInitialized) observer.close()
        if (!backendReady) closeBackend()
        generation++
        if (observingStore) {
            observingStore = false
            unregisterReceiver(storeChanges)
        }
        suspendDocument()
        super.onPause()
    }

    private fun suspendDocument() {
        closeExternalDialog()
        displayed?.let { current ->
            if (current.admitted.getAndSet(false)) {
                current.page.visibility = View.INVISIBLE
                current.page.onPause()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(SELECTED_APP, selectedId)
        outState.putString(SELECTED_INSTALLATION, expectedInstallation)
        outState.putString(FAILED_REVISION, failedRevision)
        super.onSaveInstanceState(outState)
    }

    // API 33+ uses the window callback when enabled. Legacy Back also covers platform opt-out.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = navigateBack()

    private fun navigateBack() {
        val id = selectedId
        if (id == null) {
            finish()
        } else {
            selectedId = null
            expectedInstallation = null
            failedRevision = null
            returningId = id
            showListStatus(R.string.browser_apps_loading)
            reloadList()
        }
    }

    private fun reloadList() {
        if (!resumed || !appsAvailable()) return
        observer.show(null)
        closeBackend()
        val ticket = ++generation
        if (list == null) showListStatus(R.string.browser_apps_loading)
        worker.execute {
            val result = runCatching { store.list() }
            runOnUiThread {
                if (generation != ticket || selectedId != null || !appsAvailable()) return@runOnUiThread
                result.fold(::showList) { showListStatus(R.string.browser_apps_unavailable, reload = true) }
            }
        }
    }

    private fun newList(title: String = getString(R.string.browser_apps_title),
        @StringRes backLabel: Int = R.string.rc_back_to_control) =
        ReverbBrowserPanelSettings(this, style.reverbTheme, title, getString(backLabel),
            getString(R.string.rc_settings_undo), getString(R.string.rc_settings_apply))
        .apply { onPanelAction = { if (it == ReverbBrowserPanelSettingsAction.BACK) navigateBack() } }

    private fun showList(apps: List<BrowserAppSummary>) {
        if (apps.isEmpty()) {
            showListStatus(R.string.browser_apps_empty, R.string.browser_apps_empty_detail, reload = true,
                notice = listNotice)
            return
        }
        val panel = newList()
        val rows = apps.map { app ->
            panel.createSetting(ReverbBrowserPanelSetting(app.title, icon = getDrawable(R.drawable.rc_browser_apps), actionId = app.id)) {
                if (list === panel && resumed && hasWindowFocus() && phoneActionUnlocked()) openApp(app)
            }
        }
        val notice = listNotice?.let { listOf(listNoticeRow(panel, it)) }.orEmpty()
        panel.addGroup(null, notice + rows)
        replaceList(panel)
        val index = apps.indexOfFirst { it.id == returningId }
        returningId = null
        if (index >= 0 && !panel.isInTouchMode) rows[index].view.post { if (list === panel) rows[index].view.requestFocus() }
    }

    private fun listNoticeRow(panel: ReverbBrowserPanelSettings, @StringRes notice: Int) =
        panel.createSetting(ReverbBrowserPanelSetting(getString(notice))).apply {
            view.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

    private fun showListStatus(@StringRes text: Int, @StringRes detail: Int? = null,
        reload: Boolean = false, @StringRes notice: Int? = null) {
        val panel = newList()
        val rows = mutableListOf(panel.createSetting(ReverbBrowserPanelSetting(getString(text), detail?.let(::getString))))
        if (notice != null) rows.add(0, listNoticeRow(panel, notice))
        if (reload) {
            rows += panel.createSetting(ReverbBrowserPanelSetting(getString(R.string.browser_apps_reload_list),
                icon = getDrawable(BrowserSymbol.REFRESH.drawable), actionId = "reload")) {
                if (list === panel && resumed && hasWindowFocus() && phoneActionUnlocked()) {
                    listNotice = null
                    reloadList()
                }
            }
        }
        panel.addGroup(null, rows)
        replaceList(panel)
    }

    private fun replaceList(panel: ReverbBrowserPanelSettings) {
        clearContent()
        list = panel
        host.addView(panel)
    }

    private fun openApp(entry: BrowserAppSummary) {
        selectedId = entry.id
        expectedInstallation = entry.originId
        failedRevision = null
        listNotice = null
        showViewerStatus(entry.title, R.string.browser_apps_loading_site)
        readApp(entry.id, explicitOpen = true)
    }

    private fun readApp(id: String, explicitOpen: Boolean = false, confirmed: BrowserAppSnapshot? = null) {
        if (!resumed || !appsAvailable()) return
        observer.show(id)
        suspendDocument()
        val ticket = ++generation
        worker.execute {
            val result = runCatching { store.read(id)?.let(::BrowserAppSnapshot) }
            runOnUiThread {
                if (!resumed || generation != ticket || selectedId != id || !appsAvailable()) return@runOnUiThread
                result.fold({ record ->
                    val app = record?.app
                    val script = app?.startScript
                    if ((explicitOpen || confirmed != null) && app != null && script != null &&
                        app.originId == expectedInstallation && hasWindowFocus() && phoneActionUnlocked()) {
                        val approvals = getSharedPreferences("browser_app_backend_approvals", MODE_PRIVATE)
                        val digest = backendApproval(script, app.backendPort)
                        when {
                            confirmed != null && confirmed.revision != record.revision -> Unit
                            confirmed == null && approvals.getString(app.originId, null) != digest -> {
                                confirmBackend(checkNotNull(record))
                                return@runOnUiThread
                            }
                            else -> {
                                if (confirmed != null) approvals.edit().putString(app.originId, digest).apply()
                                startBackend(record)
                                return@runOnUiThread
                            }
                        }
                    }
                    publishApp(record)
                }) {
                    closeBackend()
                    showViewerStatus(getString(R.string.browser_apps_title), R.string.browser_apps_unavailable) { readApp(id) }
                }
            }
        }
    }

    private fun confirmBackend(snapshot: BrowserAppSnapshot) {
        if (!appsAvailable()) return
        val app = snapshot.app
        lateinit var dialog: NativePermissionDialog
        fun choose(allow: Boolean) {
            if (externalDialog !== dialog) return
            closeExternalDialog()
            if (!resumed || !appsAvailable() || !phoneActionUnlocked()) return
            if (allow) readApp(app.id, confirmed = snapshot) else publishApp(snapshot)
        }
        dialog = NativePermissionDialog(this, style.reverbTheme.controlTheme, null,
            app.title, getString(R.string.browser_app_backend_title),
            getString(R.string.rc_main_cancel), getString(R.string.browser_app_backend_run),
            scopeBody = android.widget.ScrollView(this).apply {
                val port = app.backendPort?.toString() ?: getString(R.string.browser_app_backend_no_port)
                addView(style.text(getString(R.string.browser_app_backend_scope, port, app.startScript)))
            }, onDeny = { choose(false) }, onCancel = { choose(false) }, onAllow = { choose(true) })
        externalDialog = dialog
        dialog.showAtEdge(NativeDialogEdge.BOTTOM)
    }

    private fun closeBackend() {
        val old = backend
        backend = null
        backendReady = false
        backendError = null
        old?.close()
    }

    private fun startBackend(snapshot: BrowserAppSnapshot) {
        if (!appsAvailable()) return
        closeBackend()
        val session = runCatching { LocalBackendSession(snapshot.revision) }.getOrNull()
        if (session == null || !TermuxWorkspace.startBrowserBackend(this, session.command(snapshot.app))) {
            session?.close()
            backendError = snapshot.revision
            showViewerStatus(snapshot.app.title, R.string.browser_app_backend_unavailable)
            return
        }
        backend = session
        session.observe(ready = { runOnUiThread {
            if (backend === session) {
                backendReady = true
                if (resumed) readVisibleRoute()
            }
        } }, ended = { completed -> runOnUiThread {
            if (backend === session) {
                closeBackend()
                if (!completed) backendError = snapshot.revision
                displayed?.let { clearContent() }
                if (resumed) readVisibleRoute()
            }
        } })
    }

    private fun publishApp(record: BrowserAppSnapshot?) {
        if (!appsAvailable()) return
        if (backend != null && backend?.revision != record?.revision) closeBackend()
        if (record != null && record.app.originId == expectedInstallation) {
            if (backendError == record.revision) {
                showViewerStatus(record.app.title, R.string.browser_app_backend_unavailable)
                return
            }
            if (backend != null && !backendReady) return
        }
        when (resolveBrowserApp(expectedInstallation, displayed?.snapshot, failedRevision, record)) {
            BrowserAppResolution.RETURN_TO_LIST -> {
                selectedId = null
                expectedInstallation = null
                failedRevision = null
                listNotice = R.string.browser_apps_missing
                showListStatus(R.string.browser_apps_loading)
                reloadList()
            }
            BrowserAppResolution.KEEP_VIEW -> displayed?.apply {
                val current = checkNotNull(record)
                if (this.snapshot.app.title != current.app.title) {
                    viewer.heading.setText(current.app.title)
                    ViewCompat.setAccessibilityPaneTitle(viewer.pane, current.app.title)
                }
                this.snapshot = current
                admitted.set(true)
                page.onResume()
                page.visibility = View.VISIBLE
            }
            BrowserAppResolution.WAIT_FOR_RETRY -> showFailedApp(checkNotNull(record))
            BrowserAppResolution.LOAD -> {
                val current = checkNotNull(record)
                expectedInstallation = current.app.originId
                failedRevision = null
                showApp(current)
            }
        }
    }

    private fun showApp(snapshot: BrowserAppSnapshot) {
        clearContent()
        val app = snapshot.app
        val admitted = AtomicBoolean(true)
        val origin = runCatching { BrowserAppOrigin(app.originId) }.getOrNull()
        val page = origin?.let { site ->
            runCatching {
                browserAppPage(this, app, site, admitted::get, ::confirmExternalLink, backendApproved = backendReady) { failed ->
                    displayed?.takeIf { it.page === failed }?.let { showFailedApp(it.snapshot) }
                }
            }.getOrNull()
        }
        if (page == null || origin == null) {
            showFailedApp(snapshot)
            return
        }
        val viewer = viewer(app.title)
        displayed = Displayed(snapshot, page, admitted, viewer)
        viewer.host.addView(page)
        page.loadUrl(origin.entry)
    }

    private fun showFailedApp(snapshot: BrowserAppSnapshot) {
        failedRevision = snapshot.revision
        showViewerStatus(snapshot.app.title, R.string.rc_browser_page_load_failed) {
            failedRevision = null
            readApp(snapshot.app.id)
        }
    }

    private fun showViewerStatus(title: String, @StringRes text: Int, retry: (() -> Unit)? = null) {
        val panel = newList(title, R.string.browser_apps_back_to_list)
        val rows = mutableListOf(listNoticeRow(panel, text))
        if (retry != null) {
            rows += panel.createSetting(ReverbBrowserPanelSetting(getString(R.string.rc_browser_reload),
                icon = getDrawable(BrowserSymbol.REFRESH.drawable), actionId = "reload")) {
                if (list === panel && resumed && hasWindowFocus() && phoneActionUnlocked()) retry()
            }
        }
        panel.addGroup(null, rows)
        replaceList(panel)
    }

    private fun viewer(title: String): Viewer {
        val theme = style.reverbTheme
        val backButton = style.toolbarIcon(BrowserSymbol.BACK.drawable, getString(R.string.browser_apps_back_to_list)) {
            navigateBack()
        }
        val heading = theme.paragraph(this, title, style.appearance.toolbars.centeredTitleRole).apply {
            ViewCompat.setAccessibilityHeading(this, true)
        }
        val pane = layoutInflater.inflate(R.layout.browser_app_viewer, host, false)
        ViewCompat.setAccessibilityPaneTitle(pane, title)
        pane.findViewById<FrameLayout>(R.id.browser_app_viewer_header).addView(
            ReverbTitledTopBarLayout(this, theme.density.density, theme.palette, backButton, heading,
                View(this).apply { visibility = View.GONE }),
        )
        host.addView(pane)
        return Viewer(pane, heading, pane.findViewById(R.id.browser_app_viewer_page))
    }

    private fun confirmExternalLink(source: WebView, address: URI) {
        if (displayed?.page !== source || displayed?.admitted?.get() != true || externalDialog != null || !resumed || !hasWindowFocus() || !phoneActionUnlocked()) return
        lateinit var dialog: NativePermissionDialog
        fun dismiss() {
            if (externalDialog === dialog) {
                externalDialog = null
                dialog.dismiss()
            }
        }
        dialog = NativePermissionDialog(this, style.reverbTheme.controlTheme, null,
            getString(R.string.browser_apps_title), getString(R.string.browser_external_link_title),
            getString(R.string.rc_main_cancel), getString(R.string.browser_open_in_another_browser),
            scopeBody = style.text("${address.scheme}://${address.rawAuthority}"), onDeny = ::dismiss, onCancel = ::dismiss,
            onAllow = {
                val current = externalDialog === dialog && displayed?.page === source &&
                    displayed?.admitted?.get() == true && resumed && phoneActionUnlocked()
                dismiss()
                if (current && !openInExternalBrowser(this, address.toASCIIString())) {
                    // Keep the user on the isolated page and show the existing localized error.
                    android.widget.Toast.makeText(this, R.string.browser_external_browser_unavailable, android.widget.Toast.LENGTH_SHORT).show()
                }
            })
        externalDialog = dialog
        dialog.show()
    }

    private fun closeExternalDialog() {
        val old = externalDialog
        externalDialog = null
        old?.dismiss()
    }

    private fun clearContent() {
        closeExternalDialog()
        list?.close()
        list = null
        val old = displayed
        displayed = null
        if (old != null) {
            old.admitted.set(false)
            (old.page.parent as? ViewGroup)?.removeView(old.page)
            old.page.destroy()
        }
        host.removeAllViews()
    }

    override fun onDestroy() {
        generation++
        if (observingGate) unregisterReceiver(gateChanges)
        closeBackend()
        if (Build.VERSION.SDK_INT >= 33) back?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
        if (::host.isInitialized) {
            clearContent()
            worker.shutdownNow()
        }
        super.onDestroy()
    }

    companion object {
        private const val THEME = "browser_apps_theme"
        private const val SELECTED_APP = "browser_apps_selected"
        private const val SELECTED_INSTALLATION = "browser_apps_installation"
        private const val FAILED_REVISION = "browser_apps_failed_revision"

        internal fun open(context: Context): Boolean {
            val parent = context as? Activity ?: return false
            if (!LocalApps.isEnabled(parent)) return false
            return try {
                parent.startActivity(Intent(parent, BrowserAppsActivity::class.java)
                    .putExtra(THEME, PhoneTheme.windowMode(parent).name))
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
    }
}
