package app.smallthingz.injector

import android.os.Bundle
import android.os.Build
import android.view.View
import android.view.Gravity
import smallthingz.ui.components.NativePageTransition
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.configureNativeFocusParking
import smallthingz.ui.reverb.onboarding.OnboardingFooterView
import smallthingz.ui.reverb.onboarding.OnboardingFooterPresentation
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

/** Two setup pages. Ordinary Settings visits never start automatic prompts or grants. */
class PermissionsActivity : InjectorActivity() {
    private var contentCreated = false
    private val catalogAdd by viewModels<CatalogAddModel>()
    private val ui by lazy { InjectorAppearance(this) }
    private val style by lazy { ControlStyle(this, ui.scheme.pageControls) }
    private val prefs by lazy { DeviceTweaks.prefs(this) }
    private val onboarding get() = intent.getBooleanExtra("onboarding", false)
    private var page = 0
    private lateinit var root: LinearLayout
    private var setupHost: FrameLayout? = null
    private var setupMotion: NativePageTransition.Panels? = null
    private var setupBackPreview: PageBackPreview? = null
    private val setupPages = mutableMapOf<Int, LinearLayout>()
    private var committingSetupPreview = false
    private lateinit var notice: ParagraphView
    private var pendingRecovery: Lazy<View>? = null
    private var settingsContent: SettingsContent? = null
    private var settingsDiagnostic: SettingsThemeDiagnostic.Phases? = null
    private var openCatalogs = false
    private var setupFooter: OnboardingFooterView? = null
    private val rows = linkedMapOf<Capability, CapabilityRow>()
    private val permissionResults = SettingsPermissionHost(this)
    private lateinit var permissionSession: SettingsPermissionSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!entryAdmitted) return
        contentCreated = true
        page = savedInstanceState?.getInt("page") ?: 0
        openCatalogs = !PluginHost.isHosted(this) && !onboarding && savedInstanceState == null &&
            intent.getStringExtra("section") == "catalogs"
        permissionResults.restoreState(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (!onboarding) configureNativeFocusParking()
            background = ui.defaults.backdrops.pageBackground(ui.scheme)
            if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val bottom = if (onboarding) bars.bottom else maxOf(bars.bottom, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
            view.setPadding(bars.left, bars.top, bars.right, bottom)
            insets
        }
        if (onboarding) {
            val host = FrameLayout(this)
            setupHost = host
            root.addView(host, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            val motion = NativePageTransition.Panels(host, Gravity.END, pager = true)
            setupMotion = motion
            setupBackPreview = PageBackPreview(host, motion, root)
        }
        if (BuildConfig.DEBUG && !onboarding) settingsDiagnostic = SettingsThemeDiagnostic.Phases()
        permissionSession = SettingsPermissionSession(this, root, permissionResults, onboarding, { page },
            savedInstanceState, ::renderPermissions, settingsDiagnostic)
        val diagnosticBuildStartNs = if (BuildConfig.DEBUG && !onboarding) System.nanoTime() else 0L
        var diagnosticBuildEndNs = 0L
        try {
            buildPage()
        } finally {
            if (BuildConfig.DEBUG && !onboarding) diagnosticBuildEndNs = System.nanoTime()
        }
        permissionSession.initialize()
        // Settings uses InjectorActivity's shared in-window predictive return motion.
        // Only onboarding has an internal page to consume Back before leaving the Activity.
        if (onboarding) onBackPressedDispatcher.addCallback(this, screenBackCallback(onBack = {
            if (setupBackPreview?.commit() != true) {
                if (canReturnToSetupStart()) navigateSetupPage(0)
                else finish()
            }
        }, beginInternal = {
            setupPages[page]?.let { current ->
                val owner = permissionSession
                setupBackPreview?.begin(setupPages[0], current, current = {
                    entryAdmitted && !isFinishing && !isDestroyed && hasWindowFocus() &&
                        permissionSession === owner && canReturnToSetupStart() && !owner.externalReview &&
                        setupPages[page] === current && current.parent === setupHost
                }) {
                    committingSetupPreview = true
                    try { navigateSetupPage(0) } finally { committingSetupPreview = false }
                }
            }
        }, progressInternal = { setupBackPreview?.progress(it) },
            cancelInternal = { setupBackPreview?.cancel() },
            pagePreview = setupBackPreview,
            exitsScreen = { !canReturnToSetupStart() }))
        refreshObservedStatus()
        if (BuildConfig.DEBUG && !onboarding) {
            SettingsThemeDiagnostic.install(this, root, ui.scheme, diagnosticBuildStartNs,
                diagnosticBuildEndNs, settingsDiagnostic)
        }
    }

    private fun canReturnToSetupStart() = page == 1 && !permissionSession.applyingGrants && permissionSession.pending == null

    private fun navigateSetupPage(destination: Int) {
        if (destination == page) return
        if (!committingSetupPreview) setupBackPreview?.stop()
        val outgoing = setupPages[page]
        val forward = destination > page
        page = destination
        buildPage()
        refresh()
        val incoming = setupPages[page] ?: return
        if (outgoing == null) return
        if (committingSetupPreview) {
            outgoing.visibility = View.GONE
            incoming.visibility = View.VISIBLE
        } else setupMotion?.show(incoming, outgoing,
            if (forward) NativePageTransition.Direction.FORWARD else NativePageTransition.Direction.BACK)
    }

    private fun buildPage() {
        if (BuildConfig.DEBUG) settingsDiagnostic?.markBuild(0)
        permissionSession.clearActionMessage()
        settingsContent?.close()
        settingsContent = null
        setupFooter?.close()
        setupFooter = null
        rows.clear()
        pendingRecovery = null
        if (!onboarding) {
            root.removeAllViews()
            title = "Settings"
            val dialog = if (PluginHost.isHosted(this)) null else catalogAdd.dialog
            settingsContent = SettingsContent(this, ui, root, dialog,
                SettingsPermissionSession.services, SettingsPermissionSession.androidPermissions,
                onBack = { finish() },
                onRecovery = permissionSession::recover,
                onRequest = permissionSession::requestManually,
                buildStep = { if (BuildConfig.DEBUG) settingsDiagnostic?.markBuild(it) })
            return
        }
        val pageRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.defaults.backdrops.pageBackground(ui.scheme)
        }.also { next ->
            setupPages.put(page, next)?.let { setupHost?.removeView(it) }
            setupHost?.addView(next, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val title = if (page == 0) "Privileged access" else "Permissions"
        this.title = title
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(style.dp(ui.spacing.HORIZONTAL_DP), style.dp(32), style.dp(ui.spacing.HORIZONTAL_DP), style.dp(ui.spacing.BOTTOM_DP))
        }
        if (BuildConfig.DEBUG) settingsDiagnostic?.markBuild(1)
        content.addView(ui.paragraph(title, NativeTypographyRole.HEADLINE_MEDIUM).apply {
            isAccessibilityHeading = true
        }, item(24))
        if (page == 0) {
            content.addView(capabilityGroup(SettingsPermissionSession.services), item(12))
        }
        if (page == 1) {
            content.addView(capabilityGroup(SettingsPermissionSession.androidPermissions), item(12))
        }
        if (BuildConfig.DEBUG) settingsDiagnostic?.markBuild(2)
        // Recovery may first become necessary after a later failed preference commit.
        // Keep its factory on the page, but construct the hidden subtree only when shown.
        pendingRecovery = lazy(LazyThreadSafetyMode.NONE) {
            val recovery = ui.settingsRow().apply {
                bind("Continue setup", "Previous request is unconfirmed. Check its provider before continuing.",
                    onClick = permissionSession::recover)
            }
            ui.group {
                addRow(recovery, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }.apply { visibility = View.GONE }.also {
                // The notice anchors the original position even after Theme is inserted first.
                content.addView(it, content.indexOfChild(notice), item(12))
            }
        }
        notice = ui.paragraph("", NativeTypographyRole.BODY_MEDIUM, ui.scheme.muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        content.addView(notice, item())
        if (BuildConfig.DEBUG) settingsDiagnostic?.markBuild(3)
        if (BuildConfig.DEBUG) settingsDiagnostic?.markBuild(4)
        pageRoot.addView(ScrollView(this).apply {
            ui.bindScrollAppearance(this)
            isFillViewport = true
            addView(content)
        },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        if (onboarding) {
            val footer = OnboardingFooterView(this, ui.controlTheme, pageCount = 2)
            setupFooter = footer
            footer.connect(onBack = {
                if (page > 0 && !permissionSession.applyingGrants && permissionSession.pending == null && !permissionSession.externalReview) {
                    navigateSetupPage(page - 1)
                }
            }, onContinueOrFinish = {
                if (!permissionSession.applyingGrants && permissionSession.pending == null) {
                    if (page == 0) {
                        navigateSetupPage(1)
                    } else {
                        prefs.edit().putBoolean("onboarding_done", true).apply()
                        finish()
                    }
                }
            })
            bindSetupFooter(permissionSession.pending != null || permissionSession.applyingGrants || permissionSession.externalReview)
            pageRoot.addView(footer, item(ui.spacing.BOTTOM_DP).apply {
                marginStart = style.dp(ui.spacing.HORIZONTAL_DP)
                marginEnd = style.dp(ui.spacing.HORIZONTAL_DP)
            })
        }
        if (BuildConfig.DEBUG) settingsDiagnostic?.markBuild(5)
    }

    private fun bindSetupFooter(blocked: Boolean) {
        setupFooter?.bind(OnboardingFooterPresentation(
            page = page,
            backLabel = "Back",
            continueLabel = if (page == 0) "Next" else "Finish",
            backEnabled = page > 0 && !blocked,
            continueEnabled = !blocked,
        ), ui.scheme)
    }

    private fun capabilityGroup(capabilities: List<Capability>) = ui.group {
        capabilities.forEachIndexed { index, capability ->
            val row = CapabilityRow(this@PermissionsActivity, ui, capability) { root }
            rows[capability] = row
            addRow(row, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = index > 0 })
        }
    }

    override fun onStart() {
        super.onStart()
        if (!contentCreated || !entryAdmitted) return
        permissionSession.onStart()
    }

    override fun onStop() {
        if (!contentCreated) { super.onStop(); return }
        permissionSession.onStop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (!contentCreated || !entryAdmitted) return
        permissionSession.onResume { root.post { dispatchControlPermission() } }
        settingsContent?.let { content ->
            content.refreshSections {
                if (openCatalogs) {
                    openCatalogs = false
                    content.scrollToCatalogs()
                }
            }
        }
        if (BuildConfig.DEBUG && !onboarding)
            SettingsThemeDiagnostic.observeContextsAfterResume(this, root, "settings")
    }

    override fun onPause() {
        if (!contentCreated) { super.onPause(); return }
        setupBackPreview?.stop()
        setupMotion?.cancel()
        permissionSession.onPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!contentCreated || !entryAdmitted) return
        if (::permissionSession.isInitialized && hasFocus) {
            permissionSession.onWindowFocusChanged(hasFocus)
            dispatchControlPermission()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (!contentCreated || !entryAdmitted) { super.onSaveInstanceState(outState); return }
        outState.putInt("page", page)
        permissionSession.saveState(outState)
        permissionResults.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!contentCreated || !entryAdmitted) return
        permissionResults.onRequestPermissionsResult(requestCode)
    }

    private fun refreshObservedStatus() = permissionSession.refreshObservedStatus()
    private fun refresh() = permissionSession.refresh()

    private fun dispatchControlPermission() {
        if (!contentCreated || !entryAdmitted || PluginHost.isHosted(this) ||
            !permissionSession.canDispatchControl) return
        val token = intent.getStringExtra("control_permission_request") ?: return
        intent.removeExtra("control_permission_request")
        ControlPermissionRequests.consume(this, token) { capability, beforeDispatch, finished ->
            permissionSession.requestManually(capability, beforeDispatch, finished)
        }
    }

    private fun renderPermissions(state: SettingsPermissionPresentation) {
        val content = settingsContent
        if (content != null) {
            content.showRecovery(state.recovery)
            state.rows.forEach { row ->
                content.bindCapability(row.capability, row.state, row.busy, row.enabled)
            }
            content.showNotice(state.notice)
        } else if (::notice.isInitialized) {
            pendingRecovery?.let { recovery ->
                if (state.recovery) recovery.value.visibility = View.VISIBLE
                else if (recovery.isInitialized()) recovery.value.visibility = View.GONE
            }
            state.rows.forEach { row ->
                rows[row.capability]?.bind(row.state, row.busy, row.enabled) {
                    permissionSession.requestManually(row.capability)
                }
            }
            bindSetupFooter(state.blocked)
            notice.setText(state.notice.orEmpty())
            notice.visibility = if (state.notice.isNullOrBlank()) View.GONE else View.VISIBLE
        }
    }
    private fun item(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = style.dp(bottom) }

    override fun onDestroy() {
        if (!contentCreated) { super.onDestroy(); return }
        setupBackPreview?.close()
        setupMotion?.close()
        setupPages.clear()
        settingsContent?.close()
        if (::permissionSession.isInitialized) permissionSession.close()
        setupFooter?.close()
        super.onDestroy()
    }
}
