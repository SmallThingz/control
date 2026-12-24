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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.R
import dev.aicore.app.phone.LocalApps
import dev.aicore.app.phone.PersonalAppsRepository
import dev.aicore.app.phone.PersonalAppsNative
import dev.aicore.app.phone.PersonalAppsNativeSource
import app.smallthingz.injector.InstalledPlugin
import app.smallthingz.injector.PluginDetailActivity
import app.smallthingz.injector.PluginIncidentsActivity
import app.smallthingz.injector.hasStoredIncidentAlert
import smallthingz.ui.components.NativeToolbarActionTone
import smallthingz.ui.reverb.ReverbIcon
import smallthingz.ui.reverb.ReverbIconDrawable
import smallthingz.ui.reverb.ReverbToolbarActionView
import app.smallthingz.injector.PluginStore
import app.smallthingz.injector.PluginToggleActivity
import app.smallthingz.injector.pluginIcon
import dev.aicore.app.phone.PhoneBackTarget
import dev.aicore.app.phone.PhonePredictiveBack
import dev.aicore.app.phone.PhoneStyle
import dev.aicore.app.phone.TermuxWorkspace
import dev.aicore.app.phone.PhoneTheme
import dev.aicore.app.phone.newIdleSerialWorker
import dev.aicore.app.phone.phoneActionUnlocked
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeProgressSwitch
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativePageTransition
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeScreenTransition
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.reverb.ReverbBrowserPanelSetting
import smallthingz.ui.reverb.ReverbBrowserPanelLayout
import smallthingz.ui.reverb.ReverbBrowserPanelSettingRow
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
    private var bootAttachment: LocalAppBootLink.Attachment? = null
    private var bootRevision: String? = null
    private var backendReady = false
    private var backendError: String? = null
    private var bootApprovalFailedRevision: String? = null
    private lateinit var style: PhoneStyle
    private lateinit var host: NativePageTransition.InputRoot
    private var list: AppsPanel? = null
    private var incidentAlert = false
    private var selectedId: String? = null
    private var selectedRepositoryGeneration: String? = null
    private var repositoryViewerLease: String? = null
    private var nativeReviewLease: String? = null
    private var nativeReviewLaunched = false
    private class NativeFocusReturn(val slug: String, var handedOff: Boolean = false) {
        var target: View? = null
        var fallback: View? = null
        var sawWindow = false
    }
    private var nativeFocusReturn: NativeFocusReturn? = null
    private var nativeFocusObserver: ViewTreeObserver? = null
    private val nativeFocusChanged = ViewTreeObserver.OnGlobalFocusChangeListener { _, next ->
        if (hasWindowFocus() && nativeFocusReturn?.fallback !== next) clearNativeFocusReturn()
    }
    private var returningId: String? = null
    private var listNotice: Int? = null
    private var toggling = false
    private var expectedInstallation: String? = null
    // A refresh invalidates a read, not the user's still-current launch. Once reviewed,
    // the launch is bound to that exact snapshot until dispatch or cancellation.
    private class BackendLaunch(val id: String, val origin: String) {
        var snapshot: BrowserAppSnapshot? = null
        var confirmed = false
        var savingApproval = false
        var savedApproval = false
        var waitingForFocus = false
        var dialog: NativePermissionDialog? = null
    }
    private var pendingBackendLaunch: BackendLaunch? = null
    private class Viewer(val pane: View, val heading: ParagraphView, val host: FrameLayout)
    private class Displayed(var snapshot: BrowserAppSnapshot, val page: WebView?, val admitted: AtomicBoolean,
        val viewer: Viewer, val drawing: DrawingAppPage? = null)
    private var displayed: Displayed? = null
    private var failedRevision: String? = null
    private var restoredDrawingRevision: String? = null
    private var restoredDrawingDraft: Bundle? = null
    private var externalDialog: NativePermissionDialog? = null
    private var generation = 0L
    private var resumed = false
    private var imeVisible = false
    private var clearingContent = false
    private var back: OnBackInvokedCallback? = null
    private var observingStore = false
    private val storeChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (resumed && intent.action == BrowserAppStore.ACTION_CHANGED &&
                (selectedId == null || selectedRepositoryGeneration == null)) readVisibleRoute()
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
        retireViewerBack()
        releaseRepositoryViewer()
        clearBackendLaunch()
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
        host = NativePageTransition.InputRoot(this)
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
            val visible = insets.isVisible(WindowInsetsCompat.Type.ime())
            if (imeVisible != visible) {
                imeVisible = visible
                retireViewerBack()
                updateViewerBack()
            }
            WindowInsetsCompat.CONSUMED
        }
        selectedId = savedInstanceState?.getString(SELECTED_APP)
        savedInstanceState?.getString(NATIVE_REVIEW_LEASE)?.let { lease ->
            if (runCatching { PersonalAppsRepository(this).reviewArchive(lease) }.isSuccess) {
                nativeReviewLease = lease
                nativeReviewLaunched = true
            }
        }
        savedInstanceState?.getString(NATIVE_RETURN_SLUG)?.takeIf {
            it.length <= BrowserAppStore.MAX_ID_LENGTH && it.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*"))
        }?.let { nativeFocusReturn = NativeFocusReturn(it, handedOff = true) }
        selectedRepositoryGeneration = savedInstanceState?.getString(REPOSITORY_GENERATION)
        if (selectedId != null && selectedRepositoryGeneration != null) {
            repositoryViewerLease = runCatching {
                PersonalAppsRepository(this).pin(checkNotNull(selectedRepositoryGeneration),
                    savedInstanceState?.getString(REPOSITORY_VIEWER_LEASE), taskId)
            }.getOrElse {
                selectedId = null
                selectedRepositoryGeneration = null
                null
            }
        }
        expectedInstallation = savedInstanceState?.getString(SELECTED_INSTALLATION)
        failedRevision = savedInstanceState?.getString(FAILED_REVISION)
        restoredDrawingRevision = savedInstanceState?.getString(DRAWING_REVISION)
        restoredDrawingDraft = savedInstanceState?.getBundle(DRAWING_DRAFT)
        if (selectedId == null) {
            showListStatus(R.string.browser_apps_loading)
            // Keep the previous window visible until the initial list replaces its placeholder.
            // Slow storage must still be able to present the loading and recovery UI.
            val placeholder = list
            val deadline = android.os.SystemClock.uptimeMillis() + 350
            host.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (list === placeholder && android.os.SystemClock.uptimeMillis() < deadline) return false
                    host.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            })
        } else showViewerStatus(getString(R.string.browser_apps_title), R.string.browser_apps_loading_site)
    }

    override fun onResume() {
        super.onResume()
        if (!::host.isInitialized || !appsAvailable()) return
        resumed = true
        ContextCompat.registerReceiver(this, storeChanges, IntentFilter(BrowserAppStore.ACTION_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        observingStore = true
        armNativeFocusReturn()
        // Subscribe before reading so a concurrent committed change invalidates the read.
        readVisibleRoute()
        updateViewerBack()
    }

    private fun readVisibleRoute() {
        if (!appsAvailable()) return
        val id = selectedId
        if (id == null) reloadList() else readApp(id)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) retireViewerBack()
        if (hasFocus) {
            armNativeFocusReturn()
            restoreNativeFocusReturn()
        } else if (!nativeReviewLaunched && nativeFocusReturn?.sawWindow == true) {
            clearNativeFocusReturn()
        }
        if (hasFocus && resumed && pendingBackendLaunch?.waitingForFocus == true) {
            pendingBackendLaunch?.waitingForFocus = false
            readVisibleRoute()
        }
        if (hasFocus) updateViewerBack()
    }

    override fun onPause() {
        resumed = false
        retireViewerBack()
        stopNativeFocusObservation()
        if (!nativeReviewLaunched) clearNativeFocusReturn()
        clearBackendLaunch()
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

    private fun suspendDocument(keepBackendConfirmation: Boolean = false) {
        if (!keepBackendConfirmation || externalDialog !== pendingBackendLaunch?.dialog) closeExternalDialog()
        displayed?.let { current ->
            if (current.admitted.getAndSet(false)) {
                current.page?.visibility = View.INVISIBLE
                current.page?.onPause()
                current.drawing?.setSubmissionEnabled(false)
                current.drawing?.view?.visibility = View.INVISIBLE
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(SELECTED_APP, selectedId)
        outState.putString(REPOSITORY_GENERATION, selectedRepositoryGeneration)
        outState.putString(REPOSITORY_VIEWER_LEASE, repositoryViewerLease)
        outState.putString(NATIVE_REVIEW_LEASE, nativeReviewLease?.takeIf { nativeReviewLaunched })
        outState.putString(NATIVE_RETURN_SLUG, nativeFocusReturn?.takeIf { it.handedOff }?.slug)
        outState.putString(SELECTED_INSTALLATION, expectedInstallation)
        outState.putString(FAILED_REVISION, failedRevision)
        val current = displayed
        val drawing = current?.drawing
        outState.putString(DRAWING_REVISION, if (drawing != null) current.snapshot.revision else restoredDrawingRevision)
        outState.putBundle(DRAWING_DRAFT, drawing?.snapshotDraft() ?: restoredDrawingDraft)
        super.onSaveInstanceState(outState)
    }

    // API 33+ uses the window callback when enabled. Legacy Back also covers platform opt-out.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = navigateBack()

    private fun viewerBackEligible() = resumed && hasWindowFocus() && !isFinishing && !isDestroyed &&
        !clearingContent && externalDialog == null

    private fun retireViewerBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val callback = back ?: return
        back = null
        if (Build.VERSION.SDK_INT >= 34) (callback as? PhonePredictiveBack)?.invalidate()
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
    }

    private fun updateViewerBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val id = selectedId
        // The Apps list leaves cross-activity Back in the launching task to Android.
        if (id == null || !viewerBackEligible()) {
            retireViewerBack()
            return
        }
        if (back != null) return
        val repositoryGeneration = selectedRepositoryGeneration
        val pane = host.getChildAt(0)
        val owner = pane ?: host
        lateinit var callback: OnBackInvokedCallback
        fun ownsBack() = back === callback && viewerBackEligible() && selectedId == id &&
            selectedRepositoryGeneration == repositoryGeneration && host.getChildAt(0) === pane &&
            owner.isAttachedToWindow
        fun commit() {
            if (ownsBack()) navigateBack()
        }
        callback = if (Build.VERSION.SDK_INT >= 34) {
            // The IME has priority when it owns Back. Keep a semantic fallback during IME and backend handoffs.
            val target = PhoneBackTarget(owner, Any(), preview = pane.takeUnless { imeVisible })
            PhonePredictiveBack(
                resolveTarget = { target.takeIf { ownsBack() } },
                cancelEntry = {},
                releaseTarget = { view ->
                    NativeScreenTransition.seekEntry(view, 1f)
                },
                invokeBack = ::commit,
                renew = {
                    if (back === callback) {
                        retireViewerBack()
                        updateViewerBack()
                    }
                },
                isCurrent = { back === it && ownsBack() },
                blockInput = { NativePageTransition.InputRoot.blockFrom(it) },
            )
        } else OnBackInvokedCallback { commit() }
        back = callback
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
    }

    private fun toolbarBack() {
        if (host.admitsSurfaceInput(host)) navigateBack()
    }

    private fun navigateBack() {
        retireViewerBack()
        clearBackendLaunch()
        val id = selectedId
        if (id == null) {
            finish()
        } else {
            releaseRepositoryViewer()
            selectedId = null
            expectedInstallation = null
            failedRevision = null
            restoredDrawingRevision = null
            restoredDrawingDraft = null
            returningId = id
            showListStatus(R.string.browser_apps_loading)
            reloadList()
        }
    }

    private fun reloadList() {
        if (!resumed || !appsAvailable()) return
        clearBackendLaunch()
        bootApprovalFailedRevision = null
        observer.show(null)
        closeBackend()
        val ticket = ++generation
        if (list == null) showListStatus(R.string.browser_apps_loading)
        worker.execute {
            val browser = runCatching { store.list() }
            val sources = runCatching { PersonalAppsNative.list(this) }
            // Read the installed index off the UI thread. Only the main process runs sessions.
            val installed = runCatching { PluginStore(applicationContext).list() }
            val alert = runCatching { hasStoredIncidentAlert(applicationContext) }
            val bootApprovals = runCatching { LocalAppBootStore(this).approvals() }.getOrDefault(emptyList())
            runOnUiThread {
                if (generation != ticket || selectedId != null || !appsAvailable()) return@runOnUiThread
                alert.onSuccess { incidentAlert = it }
                showList(browser.getOrDefault(emptyList()), bootApprovals, sources.getOrDefault(emptyList()),
                    installed.getOrDefault(emptyList()), browser.isFailure || sources.isFailure || installed.isFailure)
            }
        }
    }

    private fun appsHeading(title: String) =
        style.reverbTheme.paragraph(this, title, style.appearance.toolbars.centeredTitleRole).apply {
            ViewCompat.setAccessibilityHeading(this, true)
        }

    private fun appsToolbar(heading: ParagraphView, @StringRes backLabel: Int, action: View): ReverbTitledTopBarLayout {
        val theme = style.reverbTheme
        val back = style.toolbarIcon(BrowserSymbol.BACK.drawable, getString(backLabel), ::toolbarBack)
        return ReverbTitledTopBarLayout(this, theme.density.density, theme.palette, back, heading, action,
            style = style.appearance.toolbars).apply { contentClipView.measureCompactActionsNaturally = true }
    }

    /** Apps owns both toolbar slots. No draft actions or dependency on a settings panel's view hierarchy. */
    private inner class AppsPanel(viewerTitle: String? = null) : ReverbBrowserPanelLayout(this@BrowserAppsActivity) {
        private val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(style.dp(16), style.dp(12), style.dp(16), style.dp(16))
        }
        private val owned = mutableListOf<AutoCloseable>()

        init {
            val title = viewerTitle ?: getString(R.string.browser_apps_title)
            val action = if (viewerTitle == null) {
                val label = getString(R.string.browser_apps_incidents)
                val theme = style.reverbTheme
                val density = theme.density.density
                ReverbToolbarActionView(context, density, theme.palette, { null }, label, rolePresent = true).apply {
                    accessibilityAction.tooltipText = label
                    accessibilityAction.filterTouchesWhenObscured = true
                    setGlyph(ReverbIconDrawable(ReverbIcon.Incidents, density, theme.palette.muted), theme.palette.muted)
                    val tone = if (incidentAlert) NativeToolbarActionTone.ALERT else NativeToolbarActionTone.MUTED
                    bindToolbarAction(density, theme.palette, true, tone) {
                        openNative(this@AppsPanel, Intent(context, PluginIncidentsActivity::class.java))
                    }
                }
            } else View(context).apply { visibility = View.GONE }
            val back = if (viewerTitle == null) R.string.rc_back_to_control else R.string.browser_apps_back_to_list
            ViewCompat.setAccessibilityPaneTitle(this, title)
            background = style.background()
            addView(appsToolbar(appsHeading(title), back, action), LinearLayout.LayoutParams(-1, -2))
            addView(ScrollView(context).apply {
                isFillViewport = true
                isVerticalScrollBarEnabled = false
                addView(content, FrameLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        fun createSetting(setting: ReverbBrowserPanelSetting, action: (String) -> Unit = {}) =
            ReverbBrowserPanelSettingRow(context, style.reverbTheme, setting, action).also { owned.add(it) }

        fun installedRow(app: InstalledPlugin): ReverbBrowserPanelSettingRow {
            val manifest = app.manifest
            val id = "installed:${manifest.id}"
            val checked = app.enabled && !app.refreshSuppressed
            val row = createSetting(ReverbBrowserPanelSetting(manifest.name,
                icon = getDrawable(pluginIcon(manifest)), actionId = id)) {
                openNative(this, PluginDetailActivity.installedIntent(context, app), id)
            }
            lateinit var toggle: NativeProgressSwitch
            toggle = NativeProgressSwitch(context, style.colors, manifest.name, { enabled ->
                if (list === this && resumed && hasWindowFocus() && !toggling && enabled != checked &&
                    appsAvailable() && phoneActionUnlocked()) {
                    toggling = true
                    returningId = id
                    toggle.bindProgress(enabled, false, getString(R.string.browser_apps_loading))
                    try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(PluginToggleActivity.intent(context, app, enabled), TOGGLE_REQUEST)
                    } catch (_: ActivityNotFoundException) {
                        toggling = false
                        listNotice = R.string.browser_apps_unavailable
                        reloadList()
                    }
                }
            })
            owned.add(toggle)
            toggle.bindProgress(checked, true, null)
            row.setAccessory(toggle, FrameLayout.LayoutParams(style.dp(64), style.dp(48)))
            return row
        }

        fun addGroup(@StringRes label: Int?, rows: List<ReverbBrowserPanelSettingRow>) {
            if (rows.isEmpty()) return
            if (label != null) content.addView(style.sectionLabel(label))
            val group = style.settingsGroup()
            rows.forEachIndexed { index, row ->
                group.addRow(row.view, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = index > 0 })
            }
            content.addView(group, LinearLayout.LayoutParams(-1, -2))
        }

        override fun close() {
            super.close()
            owned.forEach { it.close() }
            owned.clear()
        }
    }

    private fun showList(apps: List<BrowserAppSummary>, bootApprovals: List<LocalAppBootApproval>,
        native: List<PersonalAppsNativeSource>, installed: List<InstalledPlugin>, incomplete: Boolean) {
        if (apps.isEmpty() && bootApprovals.isEmpty() && native.isEmpty() && installed.isEmpty()) {
            clearNativeFocusReturn()
            if (incomplete) showListStatus(R.string.browser_apps_unavailable, reload = true)
            else showListStatus(R.string.browser_apps_empty, R.string.browser_apps_empty_detail, reload = true,
                notice = listNotice)
            return
        }
        val panel = AppsPanel()
        val browserRows = apps.map { app ->
            app.title to panel.createSetting(ReverbBrowserPanelSetting(app.title, icon = getDrawable(R.drawable.rc_browser_apps), actionId = app.id)) {
                if (list === panel && resumed && hasWindowFocus() && phoneActionUnlocked()) openApp(app)
            }
        }
        val installedRows = installed.map { it.manifest.name to panel.installedRow(it) }
        val rows = (browserRows + installedRows).sortedBy { it.first.lowercase() }.map { it.second }
        val notice = listNotice?.let { listOf(listNoticeRow(panel, it)) }.orEmpty()
        val retry = if (incomplete) listOf(reloadRow(panel, R.string.browser_apps_unavailable)) else emptyList()
        panel.addGroup(null, notice + rows + retry)
        val nativeRows = native.map { source ->
            lateinit var trigger: View
            panel.createSetting(ReverbBrowserPanelSetting(source.metadata.name,
                getString(R.string.browser_apps_native_import, source.metadata.version),
                icon = getDrawable(R.drawable.rc_browser_apps), actionId = "native-${source.slug}")) {
                if (list === panel && resumed && hasWindowFocus() && phoneActionUnlocked()) importNative(source, trigger)
            }.also { trigger = it.view }
        }
        if (nativeRows.isNotEmpty()) {
            panel.addGroup(R.string.browser_apps_native_sources, nativeRows)
        }
        if (bootApprovals.isNotEmpty()) {
            panel.addGroup(R.string.browser_app_backend_boot_approvals, bootApprovals.map { approval ->
                val name = apps.firstOrNull { it.originId == approval.origin }?.title ?: approval.id
                panel.createSetting(ReverbBrowserPanelSetting(
                    getString(R.string.browser_app_backend_boot_revoke, name), actionId = "revoke-boot-" + approval.origin,
                )) {
                    if (list === panel && resumed && hasWindowFocus() && phoneActionUnlocked()) {
                        worker.execute {
                            val revoked = runCatching { LocalAppBootStore(this).revoke(approval) }
                            if (revoked.getOrDefault(false)) sendBroadcast(Intent(LocalAppBootStore.ACTION_REVOKED).setPackage(packageName)
                                .putExtra(LocalAppBootStore.EXTRA_ORIGIN, approval.origin))
                            runOnUiThread {
                                if (list === panel && resumed) {
                                    listNotice = if (revoked.isFailure) R.string.browser_app_backend_boot_revoke_failed else null
                                    reloadList()
                                }
                            }
                        }
                    }
                }
            })
        }
        stopNativeFocusObservation()
        replaceList(panel)
        nativeFocusReturn?.let { pending ->
            pending.target = native.indexOfFirst { it.slug == pending.slug }.takeIf { it >= 0 }?.let { nativeRows[it].view }
            if (pending.target == null) clearNativeFocusReturn()
            else {
                armNativeFocusReturn()
                restoreNativeFocusReturn()
            }
        }
        val returning = browserRows.getOrNull(apps.indexOfFirst { it.id == returningId })
            ?: installedRows.getOrNull(installed.indexOfFirst { "installed:${it.manifest.id}" == returningId })
        returningId = null
        if (returning != null && !panel.isInTouchMode) returning.second.view.post {
            if (list === panel) returning.second.view.requestFocus()
        }
    }

    private fun listNoticeRow(panel: AppsPanel, @StringRes notice: Int) =
        panel.createSetting(ReverbBrowserPanelSetting(getString(notice))).apply {
            view.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

    private fun openNative(panel: AppsPanel, destination: Intent, id: String? = null) {
        if (list !== panel || !resumed || !hasWindowFocus() || !appsAvailable() || !phoneActionUnlocked()) return
        // Leave the list in the launching task. Back from a detail screen returns here directly.
        try {
            startActivity(destination)
            returningId = id
        } catch (_: ActivityNotFoundException) {
            listNotice = R.string.browser_apps_unavailable
            reloadList()
        }
    }

    @Suppress("DEPRECATION")
    private fun importNative(source: PersonalAppsNativeSource, trigger: View) {
        if (nativeReviewLease != null || !appsAvailable()) return
        val repository = PersonalAppsRepository(this)
        val lease = runCatching { repository.pinSelected(source.generation, taskId = taskId) }.getOrElse {
            listNotice = R.string.browser_apps_native_import_failed
            reloadList()
            return
        }
        nativeReviewLease = lease
        clearNativeFocusReturn()
        if (trigger.isFocused && !trigger.isInTouchMode) nativeFocusReturn = NativeFocusReturn(source.slug)
        val ticket = ++generation
        showListStatus(R.string.browser_apps_loading)
        armNativeFocusReturn()
        worker.execute {
            val prepared = runCatching { PersonalAppsNative.prepareImport(this, source, lease) }
            runOnUiThread {
                if (nativeReviewLease != lease || generation != ticket || !resumed ||
                    !hasWindowFocus() || !appsAvailable() || !phoneActionUnlocked() ||
                    !runCatching { repository.read()?.preview == source.generation }.getOrDefault(false)) {
                    runCatching { repository.release(lease) }
                    if (nativeReviewLease == lease) {
                        nativeReviewLease = null
                        clearNativeFocusReturn()
                        if (resumed && appsAvailable()) reloadList()
                    }
                    return@runOnUiThread
                }
                prepared.fold({ intent ->
                    try {
                        nativeReviewLaunched = true
                        nativeFocusReturn?.handedOff = true
                        stopNativeFocusObservation()
                        startActivityForResult(intent, NATIVE_REVIEW_REQUEST)
                    } catch (_: RuntimeException) {
                        nativeReviewLaunched = false
                        releaseNativeReview()
                        clearNativeFocusReturn()
                        listNotice = R.string.browser_apps_native_import_failed
                        reloadList()
                    }
                }, {
                    releaseNativeReview()
                    clearNativeFocusReturn()
                    listNotice = R.string.browser_apps_native_import_failed
                    reloadList()
                })
            }
        }
    }

    @Deprecated("Android Activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == TOGGLE_REQUEST) {
            toggling = false
            listNotice = if (resultCode == RESULT_OK) null else R.string.browser_apps_unavailable
            if (resumed && ::host.isInitialized) reloadList()
        }
        if (requestCode == NATIVE_REVIEW_REQUEST) {
            releaseNativeReview()
            if (resumed && ::host.isInitialized) reloadList()
        }
    }

    private fun releaseNativeReview() {
        nativeReviewLease?.let { runCatching { PersonalAppsRepository(this).release(it) } }
        nativeReviewLease = null
        nativeReviewLaunched = false
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The activation's trailing UP is retained; any later caller navigation owns focus.
        if (event.action == KeyEvent.ACTION_DOWN) clearNativeFocusReturn()
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) clearNativeFocusReturn()
        return super.dispatchTouchEvent(event)
    }

    private fun stopNativeFocusObservation() {
        nativeFocusObserver?.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(nativeFocusChanged)
        nativeFocusObserver = null
    }

    private fun clearNativeFocusReturn() {
        stopNativeFocusObservation()
        nativeFocusReturn = null
    }

    private fun armNativeFocusReturn() {
        val pending = nativeFocusReturn ?: return
        if (!resumed || nativeReviewLaunched || !hasWindowFocus() || !::host.isInitialized || nativeFocusObserver != null) return
        pending.fallback = host.findFocus()
        pending.sawWindow = true
        nativeFocusObserver = host.viewTreeObserver.also { it.addOnGlobalFocusChangeListener(nativeFocusChanged) }
    }

    private fun restoreNativeFocusReturn() {
        val pending = nativeFocusReturn ?: return
        val target = pending.target ?: return
        if (!pending.handedOff || nativeReviewLaunched || !resumed || !hasWindowFocus()) return
        target.post {
            if (nativeFocusReturn !== pending || nativeReviewLaunched || !resumed || !hasWindowFocus() ||
                !target.isAttachedToWindow || !target.isShown || !target.isEnabled || target.isInTouchMode ||
                !phoneActionUnlocked() || host.findFocus() !== pending.fallback) return@post
            clearNativeFocusReturn()
            target.requestFocus()
        }
    }

    private fun showListStatus(@StringRes text: Int, @StringRes detail: Int? = null,
        reload: Boolean = false, @StringRes notice: Int? = null) {
        val panel = AppsPanel()
        val rows = mutableListOf(panel.createSetting(ReverbBrowserPanelSetting(getString(text), detail?.let(::getString))))
        if (notice != null) rows.add(0, listNoticeRow(panel, notice))
        if (reload) rows += reloadRow(panel)
        panel.addGroup(null, rows)
        replaceList(panel)
    }

    private fun reloadRow(panel: AppsPanel, @StringRes reason: Int? = null) =
        panel.createSetting(ReverbBrowserPanelSetting(getString(R.string.browser_apps_reload_list), reason?.let(::getString),
            icon = getDrawable(BrowserSymbol.REFRESH.drawable), actionId = "reload")) {
            if (list === panel && resumed && hasWindowFocus() && phoneActionUnlocked()) {
                listNotice = null
                reloadList()
            }
        }

    private fun replaceList(panel: AppsPanel) {
        clearContent()
        list = panel
        host.addView(panel)
        updateViewerBack()
    }

    private fun openApp(entry: BrowserAppSummary) {
        val lease = entry.repositoryGeneration?.let { revision ->
            runCatching { PersonalAppsRepository(this).pinSelected(revision, taskId = taskId) }.getOrElse {
                listNotice = R.string.browser_apps_missing
                reloadList()
                return
            }
        }
        releaseRepositoryViewer()
        selectedRepositoryGeneration = entry.repositoryGeneration
        repositoryViewerLease = lease
        clearBackendLaunch()
        bootApprovalFailedRevision = null
        selectedId = entry.id
        expectedInstallation = entry.originId
        pendingBackendLaunch = BackendLaunch(entry.id, entry.originId)
        failedRevision = null
        listNotice = null
        showViewerStatus(entry.title, R.string.browser_apps_loading_site)
        readApp(entry.id)
    }

    private fun readApp(id: String) {
        if (!resumed || !appsAvailable()) return
        observer.show(id)
        suspendDocument(keepBackendConfirmation = true)
        updateViewerBack()
        val ticket = ++generation
        val canAttach = backend == null && bootAttachment == null
        val repositoryGeneration = selectedRepositoryGeneration
        worker.execute {
            val result = runCatching { store.read(id, repositoryGeneration)?.let(::BrowserAppSnapshot) }
            val snapshot = result.getOrNull()
            val bootApproval = snapshot?.app?.let { LocalAppBootApproval.from(it) }
            val bootApproved = bootApproval != null &&
                runCatching { bootApproval in LocalAppBootStore(this).approvals() }.getOrDefault(false)
            val attachment = if (canAttach && bootApproved && snapshot != null) {
                LocalAppBootLink.connect(this, snapshot)
            } else null
            runOnUiThread {
                if (!resumed || generation != ticket || selectedId != id || !appsAvailable()) {
                    attachment?.close()
                    return@runOnUiThread
                }
                result.fold({ record ->
                    val app = record?.app
                    val script = app?.startScript
                    val unlocked = phoneActionUnlocked()
                    if (!unlocked) clearBackendLaunch()
                    pendingBackendLaunch?.let { launch ->
                        if (launch.id != id || launch.origin != expectedInstallation ||
                            app?.originId != launch.origin || script == null ||
                            (launch.snapshot != null && launch.snapshot?.revision != record?.revision)) {
                            clearBackendLaunch()
                        } else if (launch.snapshot == null) {
                            launch.snapshot = record
                        }
                    }
                    if (attachment != null) {
                        if (record != null && app?.originId == expectedInstallation && unlocked) {
                            clearBackendLaunch()
                            attachBootBackend(record, attachment)
                            return@runOnUiThread
                        }
                        attachment.close()
                    }
                    val launch = pendingBackendLaunch
                    val confirming = launch?.dialog?.let { it === externalDialog } == true
                    if (bootAttachment == null && launch != null && app != null && script != null &&
                        app.originId == expectedInstallation && unlocked) {
                        if (launch.savingApproval) return@runOnUiThread
                        if (!hasWindowFocus() && !confirming) {
                            launch.waitingForFocus = true
                            return@runOnUiThread
                        }
                        launch.waitingForFocus = false
                        val approvals = getSharedPreferences("browser_app_backend_approvals", MODE_PRIVATE)
                        val digest = backendApproval(script, app.backendPort)
                        val approved = if (bootApproval == null) approvals.getString(app.originId, null) == digest
                        else bootApproved
                        when {
                            launch.savedApproval && !bootApproved -> clearBackendLaunch()
                            !launch.confirmed && (!approved || confirming) -> {
                                confirmBackend(launch, checkNotNull(record))
                                return@runOnUiThread
                            }
                            else -> {
                                if (launch.confirmed && bootApproval != null && !bootApproved) {
                                    launch.savingApproval = true
                                    worker.execute {
                                        val saved = runCatching {
                                            LocalApps.isEnabled(this) && LocalAppBootStore(this).approve(bootApproval)
                                        }.getOrDefault(false)
                                        runOnUiThread {
                                            launch.savingApproval = false
                                            if (pendingBackendLaunch !== launch) return@runOnUiThread
                                            if (!resumed || selectedId != id || expectedInstallation != launch.origin ||
                                                !appsAvailable() || !phoneActionUnlocked()) {
                                                clearBackendLaunch()
                                                return@runOnUiThread
                                            }
                                            if (saved) {
                                                launch.savedApproval = true
                                                // The save may outlive its read ticket. Revalidate the exact
                                                // reviewed snapshot before any handoff; never restart an old read.
                                                readApp(id)
                                            } else {
                                                clearBackendLaunch()
                                                bootApprovalFailedRevision = record.revision
                                                showViewerStatus(app.title, R.string.browser_app_backend_boot_not_saved)
                                            }
                                        }
                                    }
                                    return@runOnUiThread
                                }
                                if (launch.confirmed) approvals.edit().putString(app.originId, digest).apply()
                                clearBackendLaunch()
                                startBackend(record)
                                return@runOnUiThread
                            }
                        }
                    }
                    publishApp(record)
                }) {
                    clearBackendLaunch()
                    closeBackend()
                    showViewerStatus(getString(R.string.browser_apps_title), R.string.browser_apps_unavailable) { readApp(id) }
                }
            }
        }
    }

    private fun clearBackendLaunch() {
        val launch = pendingBackendLaunch
        pendingBackendLaunch = null
        if (launch?.dialog != null && externalDialog === launch.dialog) closeExternalDialog()
    }

    private fun confirmBackend(launch: BackendLaunch, snapshot: BrowserAppSnapshot) {
        if (!appsAvailable() || pendingBackendLaunch !== launch) return
        if (launch.dialog?.let { it === externalDialog } == true) return
        val app = snapshot.app
        lateinit var dialog: NativePermissionDialog
        fun choose(allow: Boolean) {
            if (externalDialog !== dialog || pendingBackendLaunch !== launch) return
            closeExternalDialog()
            updateViewerBack()
            if (!allow || !resumed || !appsAvailable() || !phoneActionUnlocked() ||
                selectedId != launch.id || expectedInstallation != launch.origin) {
                clearBackendLaunch()
                if (resumed && appsAvailable()) readVisibleRoute()
                return
            }
            launch.confirmed = true
            readApp(app.id)
        }
        dialog = NativePermissionDialog(this, style.reverbTheme.controlTheme, null,
            app.title, getString(R.string.browser_app_backend_title),
            getString(R.string.rc_main_cancel), getString(R.string.browser_app_backend_run),
            scopeBody = android.widget.ScrollView(this).apply {
                val port = app.backendPort?.toString() ?: getString(R.string.browser_app_backend_no_port)
                val scope = if (app.bootAutostart) R.string.browser_app_backend_boot_scope else R.string.browser_app_backend_scope
                addView(style.text(getString(scope, port, app.startScript)))
            }, onDeny = { choose(false) }, onCancel = { choose(false) }, onAllow = { choose(true) })
        externalDialog = dialog
        launch.dialog = dialog
        retireViewerBack()
        dialog.showAtEdge(NativeDialogEdge.BOTTOM)
    }

    private fun closeBackend() {
        val old = backend
        val attachment = bootAttachment
        backend = null
        bootAttachment = null
        bootRevision = null
        backendReady = false
        backendError = null
        old?.close()
        attachment?.close()
    }

    private fun attachBootBackend(snapshot: BrowserAppSnapshot, attachment: LocalAppBootLink.Attachment) {
        closeBackend()
        bootAttachment = attachment
        bootRevision = snapshot.revision
        attachment.observe(ready = { runOnUiThread {
            if (bootAttachment === attachment) {
                backendReady = attachment.isReady()
                if (backendReady && resumed) {
                    clearContent()
                    updateViewerBack()
                    readVisibleRoute()
                }
            }
        } }, ended = { completed -> runOnUiThread {
            if (bootAttachment === attachment) {
                closeBackend()
                if (!completed) backendError = snapshot.revision
                clearContent()
                updateViewerBack()
                if (resumed) readVisibleRoute()
            }
        } })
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
                displayed?.let {
                    clearContent()
                    updateViewerBack()
                }
                if (resumed) readVisibleRoute()
            }
        } })
    }

    private fun publishApp(record: BrowserAppSnapshot?) {
        if (!appsAvailable()) return
        if (bootApprovalFailedRevision != record?.revision) bootApprovalFailedRevision = null
        if (backend != null && backend?.revision != record?.revision) closeBackend()
        if (bootAttachment != null && bootRevision != record?.revision) closeBackend()
        if (record != null && record.app.originId == expectedInstallation) {
            if (bootApprovalFailedRevision == record.revision) {
                showViewerStatus(record.app.title, R.string.browser_app_backend_boot_not_saved)
                return
            }
            if (backendError == record.revision) {
                showViewerStatus(record.app.title, R.string.browser_app_backend_unavailable)
                return
            }
            if ((backend != null || bootAttachment != null) && !backendReady) return
        }
        when (resolveBrowserApp(expectedInstallation, displayed?.snapshot, failedRevision, record)) {
            BrowserAppResolution.RETURN_TO_LIST -> {
                releaseRepositoryViewer()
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
                page?.onResume()
                page?.visibility = View.VISIBLE
                drawing?.setSubmissionEnabled(backendReady && current.app.backendPort != null)
                drawing?.view?.visibility = View.VISIBLE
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
        if (app.drawing != null) {
            showDrawingApp(snapshot)
            return
        }
        val admitted = AtomicBoolean(true)
        val session = backend?.takeIf { it.revision == snapshot.revision }
        val attachment = bootAttachment?.takeIf { bootRevision == snapshot.revision }
        val origin = runCatching { BrowserAppOrigin(app.originId) }.getOrNull()
        val page = origin?.let { site ->
            runCatching {
                browserAppPage(this, app, site, {
                    admitted.get() && (session?.isReady() != false) && (attachment?.isReady() != false)
                },
                    ::confirmExternalLink, backendApproved = backendReady) { failed ->
                    displayed?.takeIf { it.page === failed }?.let { showFailedApp(it.snapshot) }
                }
            }.getOrNull()
        }
        if (page == null) {
            showFailedApp(snapshot)
            return
        }
        val viewer = viewer(app.title)
        displayed = Displayed(snapshot, page, admitted, viewer)
        viewer.host.addView(page)
        page.loadUrl(origin.entry)
    }

    private fun showDrawingApp(snapshot: BrowserAppSnapshot) {
        val app = snapshot.app
        val admitted = AtomicBoolean(true)
        val session = backend?.takeIf { it.revision == snapshot.revision }
        val attachment = bootAttachment?.takeIf { bootRevision == snapshot.revision }
        fun maySubmit() = admitted.get() && (session?.isReady() == true || attachment?.isReady() == true)
        val page = runCatching {
            DrawingAppPage(this, style, DrawingAppSpec.parse(checkNotNull(app.drawing)), ::maySubmit) { values, reply ->
                check(displayed?.admitted === admitted && resumed && hasWindowFocus() && phoneActionUnlocked())
                check(maySubmit())
                DrawingAppBackend(BrowserAppOrigin(app.originId), BrowserAppNetworkBackend(app.backendPort, true),
                    ::maySubmit).submit(values, reply)
            }
        }.getOrNull()
        if (page == null) {
            admitted.set(false)
            showFailedApp(snapshot)
            return
        }
        if (restoredDrawingRevision == snapshot.revision) {
            restoredDrawingDraft?.let(page::restoreDraft)
        }
        restoredDrawingRevision = null
        restoredDrawingDraft = null
        val viewer = viewer(app.title)
        displayed = Displayed(snapshot, null, admitted, viewer, page)
        viewer.host.addView(page.view)
        page.setSubmissionEnabled(backendReady && app.backendPort != null)
    }

    private fun showFailedApp(snapshot: BrowserAppSnapshot) {
        failedRevision = snapshot.revision
        showViewerStatus(snapshot.app.title, R.string.rc_browser_page_load_failed) {
            failedRevision = null
            readApp(snapshot.app.id)
        }
    }

    private fun showViewerStatus(title: String, @StringRes text: Int, retry: (() -> Unit)? = null) {
        val panel = AppsPanel(title)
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
        val pane = layoutInflater.inflate(R.layout.browser_app_viewer, host, false)
        val heading = appsHeading(title)
        ViewCompat.setAccessibilityPaneTitle(pane, title)
        pane.findViewById<FrameLayout>(R.id.browser_app_viewer_header).addView(
            appsToolbar(heading, R.string.browser_apps_back_to_list, View(this).apply { visibility = View.GONE }),
        )
        host.addView(pane)
        updateViewerBack()
        return Viewer(pane, heading, pane.findViewById(R.id.browser_app_viewer_page))
    }

    private fun confirmExternalLink(source: WebView, address: URI) {
        if (displayed?.page !== source || displayed?.admitted?.get() != true || externalDialog != null || !resumed || !hasWindowFocus() || !phoneActionUnlocked()) return
        lateinit var dialog: NativePermissionDialog
        fun dismiss() {
            if (externalDialog === dialog) {
                externalDialog = null
                dialog.dismiss()
                updateViewerBack()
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
        retireViewerBack()
        dialog.show()
    }

    private fun closeExternalDialog() {
        val old = externalDialog
        externalDialog = null
        if (pendingBackendLaunch?.dialog === old) pendingBackendLaunch?.dialog = null
        old?.dismiss()
    }

    private fun clearContent() {
        // Dismissing the dialog can return focus before the outgoing pane is detached.
        clearingContent = true
        try {
            retireViewerBack()
            closeExternalDialog()
            list?.close()
            list = null
            val old = displayed
            displayed = null
            if (old != null) {
                old.admitted.set(false)
                old.drawing?.close()
                old.page?.let { page ->
                    (page.parent as? ViewGroup)?.removeView(page)
                    page.destroy()
                }
            }
            host.removeAllViews()
        } finally {
            clearingContent = false
        }
    }

    override fun onDestroy() {
        retireViewerBack()
        clearNativeFocusReturn()
        if (isFinishing) releaseRepositoryViewer()
        // A launched native child owns the archive until its actual completion, even if this caller finishes.
        if (!nativeReviewLaunched) releaseNativeReview()
        generation++
        clearBackendLaunch()
        if (observingGate) unregisterReceiver(gateChanges)
        closeBackend()
        if (::host.isInitialized) {
            clearContent()
            worker.shutdownNow()
        }
        super.onDestroy()
    }

    private fun releaseRepositoryViewer() {
        repositoryViewerLease?.let { lease -> runCatching { PersonalAppsRepository(this).release(lease) } }
        repositoryViewerLease = null
        selectedRepositoryGeneration = null
    }

    companion object {
        private const val THEME = "browser_apps_theme"
        private const val SELECTED_APP = "browser_apps_selected"
        private const val REPOSITORY_GENERATION = "browser_apps_repository_generation"
        private const val REPOSITORY_VIEWER_LEASE = "browser_apps_repository_viewer_lease"
        private const val NATIVE_REVIEW_LEASE = "browser_apps_native_review_lease"
        private const val NATIVE_RETURN_SLUG = "browser_apps_native_return_slug"
        private const val NATIVE_REVIEW_REQUEST = 41
        private const val TOGGLE_REQUEST = 42
        private const val SELECTED_INSTALLATION = "browser_apps_installation"
        private const val FAILED_REVISION = "browser_apps_failed_revision"
        private const val DRAWING_REVISION = "browser_apps_drawing_revision"
        private const val DRAWING_DRAFT = "browser_apps_drawing_draft"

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
