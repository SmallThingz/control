package dev.aicore.app.phone

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.aicore.app.phone.browser.ClosedBrowserTab
import dev.aicore.app.phone.browser.PhoneBrowserView
import dev.aicore.app.phone.browser.browserActionAdmission
import dev.aicore.app.R
import dev.aicore.app.phone.browser.BrowserBackend
import dev.aicore.app.phone.browser.InstalledBrowser
import dev.aicore.app.phone.browser.cdp.OwnedCdpSession
import dev.aicore.app.phone.browser.cdp.installedCdpAccessAvailable
import dev.aicore.app.phone.browser.cdp.installedCdpAccessGrantedNow
import dev.aicore.app.phone.browser.cdp.refreshInstalledCdpAccess
import dev.aicore.app.phone.crossapp.CrossAppConsent
import dev.aicore.app.phone.crossapp.CrossAppSessionService
import dev.aicore.app.phone.crossapp.crossAppPermissionGranted
import smallthingz.ui.components.*
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** All action execution and all changes to the visible pairing are confined to the main thread. */
class PhoneActivity : Activity() {
    private enum class Screen { ONBOARDING, HOME, SETTINGS, BROWSER }
    private enum class AboutFocus { INPUT, ACCESSIBILITY }
    private enum class TermuxPermissionNotice { DENIED, CANCELLED }

    private val handler = Handler(Looper.getMainLooper())
    private var pairing: PhoneSession? = null
    private var reviewing: PhoneAction? = null
    @Volatile private var foreground = false
    private var focusGeneration = 0L
    private var browserAccessGeneration = 0L
    private val preparedClientToken = PreparedClientToken()
    private var preparedToken: McpBearer?
        get() = preparedClientToken.current(clientTokenGeneration)
        set(value) { preparedClientToken.replace(value, clientTokenGeneration) }
    private var protectWhilePaused = false
    private class RetainedAppearanceSession(
        val session: PhoneSession,
        val token: PhoneSessionOwnership.AppearanceRecreation<PhoneSession.Presentation>,
    )

    private var appearanceSession: RetainedAppearanceSession? = null
    private var showReconnectNotice = false
    private var browser: PhoneBrowserView? = null
    private val closedBrowserTab = ClosedBrowserTab<Bundle>()
    private var tabUndoNotice: View? = null
    private var tabUndoButton: NativeMaterialButtonView? = null
    private val dismissTabUndo = Runnable { hideTabUndo() }
    private var browserPermissionResult: ((Set<String>) -> Unit)? = null
    private var browserFilePicker: Pair<Int, (Int, Intent?) -> Unit>? = null
    private var appControlObserver: AutoCloseable? = null
    private var backgroundObserver: AutoCloseable? = null
    private var commandObserver: AutoCloseable? = null
    private var showingBackgroundRecovery = false
    private val controllerStore by lazy { RememberedControllerStore(applicationContext) }
    private var controllerRead: RememberedControllerRead<RememberedControllerProfile>? = null
    private var controllerReadRevision = -1L
    private var controllerPeekRevision = -1L
    private val controllerMetadataReady get() = controllerRead != null && controllerReadRevision == controllerStoreRevision
    private var controllerStart: AtomicBoolean? = null
    private var requestingNotifications = false
    private var visitingPermissionSettings = false
    private var controllerRevision = 0L
    private var controllerChanging = false
    private var controllerMessage = 0
    private var rememberController = false
    private val selectionPreferences by lazy { getSharedPreferences("rc.target-selection", MODE_PRIVATE) }
    private var rootShellOptIn = false
    private var verifyingRoot = false
    private var restoredRootChecked = false
    private var termuxVerified = false
    private var verifyingTermux = false
    private var termuxProbeFailure: String? = null
    private var selectedShizukuUid: Int? = null
    private var requestingShizukuUid: Int? = null
    private val requestingShizuku get() = requestingShizukuUid != null
    private val targetVerificationPending get() = verifyingRoot || verifyingTermux || requestingShizuku
    private lateinit var rootShellChoice: NativeToggleRow
    private lateinit var controlsScroll: ControlsScroll
    private lateinit var commandTranscript: PhoneCommandTranscriptView
    private lateinit var header: NativeCenteredTopBarLayout
    private lateinit var headerTitle: TextView
    private lateinit var appIcon: View
    private lateinit var commandCounts: LinearLayout
    private lateinit var pendingCommands: CommandCountViews
    private lateinit var completedCommands: CommandCountViews
    private var lastCommandCounts: Pair<Long, Long>? = null
    private val compactCommandCount by lazy {
        android.icu.text.CompactDecimalFormat.getInstance(resources.configuration.locales[0],
            android.icu.text.CompactDecimalFormat.CompactStyle.SHORT)
    }
    private val exactCommandCount by lazy {
        java.text.NumberFormat.getIntegerInstance(resources.configuration.locales[0])
    }
    private var aboutDialog: PhoneAboutDialog? = null
    private var pendingAboutFocus: AboutFocus? = null
    private lateinit var undoSettings: NativeTopBarAction
    private lateinit var applySettings: NativeTopBarAction
    private lateinit var headerBack: View
    private lateinit var settingsButton: NativeTopBarAction
    private lateinit var browserButton: View
    private lateinit var settingsPanel: View
    private lateinit var exports: ControlExports
    private lateinit var providerSettings: PhoneMcpProviderSettings
    private val browserDraft = SettingsBrowserDraft()
    private val requestDraft = SettingsThemeDraft<AgentRequestPreferences>()
    private val requestSettings by lazy { AgentRequestSettings(this) }
    private lateinit var browserChoices: NativeSegmentedControl
    private lateinit var chromiumSettings: View
    private lateinit var chromiumPackageChoice: PhoneChromiumChoice
    private lateinit var disableBuiltInChoice: NativeToggleRow
    private lateinit var browserAuthorization: NativeMaterialButtonView
    private lateinit var requestChoice: NativeToggleRow
    private lateinit var requestOverlayChoice: NativeToggleRow
    private lateinit var requestNotificationPermission: NativeMaterialButtonView
    private lateinit var requestOverlayPermission: NativeMaterialButtonView
    private lateinit var requestSettingsSection: View
    private lateinit var providerGuide: PhoneTunnelProviderGuide
    private lateinit var normalSettingsSections: View
    private lateinit var accessSettingsSection: View
    private lateinit var skipConnectionSetup: NativeMaterialButtonView
    private val firstConnectionSetup get() = screen == Screen.SETTINGS &&
        !onboardingPreferences.getBoolean(ONBOARDING_COMPLETE, false)
    private lateinit var themeSelector: NativeThemeSelector
    private val themeChoices by lazy { themeSelector.descendants.filterIsInstance<NativeSegmentedChoice>().firstOrNull() }
    private lateinit var tunnelProviderChoice: NativeSegmentedControl
    private lateinit var tunnelSettingsGroup: LinearLayout
    private lateinit var chatGptForm: View
    private lateinit var chatGptId: NativeTextField
    private lateinit var chatGptKey: NativeTextField
    private lateinit var cloudflareForm: View
    private lateinit var cloudflareToken: NativeTextField
    private lateinit var tunnelSettingsNote: TextView
    private var savingTunnelConfig = false
    private val settingsBackConfirmation = PhoneSettingsBackConfirmation()
    private val themeDraft = SettingsThemeDraft<NativeThemeMode>()
    private var renderedTheme: NativeThemeMode? = null
    private lateinit var activityTheme: NativeThemeMode
    private var retainedSettings: RetainedPhoneSettingsDraft? = null
    private var settingsApplyOperation: SettingsApplyOperation? = null
    private val settingsHintOverlays = mutableMapOf<View, GradientDrawable>()
    private var settingsHintAnimator: ValueAnimator? = null
    private val clearSettingsHint = Runnable { removeSettingsHint() }
    private var savedTunnelInputs: Map<TunnelProvider, List<String>>? = null
    private var tunnelReadRevision = 0
    private var bindingTunnelInputs = false
    private var tunnelKeysVisible = false
    private lateinit var tunnelReveal: NativeMaterialButtonView
    private val tunnelDraft = TunnelSettingsDraft(
        credentialsPresent = ::hasTunnelEdits,
        clearCredentials = ::restoreTunnelInputs,
    )
    private fun selectedTunnelProvider() = tunnelDraft.provider(PhoneTunnel.provider(this))
    private val tunnelChoices by lazy {
        listOf(NativeChoice(TunnelProvider.CHATGPT.name, getString(R.string.rc_tunnel_chatgpt)),
            NativeChoice(TunnelProvider.CLOUDFLARE.name, getString(R.string.rc_tunnel_cloudflare)))
    }
    private lateinit var debuggingPanel: View
    private var screen = Screen.HOME
    private var routeBack: OnBackInvokedCallback? = null
    private lateinit var setup: LinearLayout
    private val style by lazy { PhoneStyle(this) }
    private val externalBridge = false
    private val allowed = linkedSetOf<String>()
    private val targetChoices = mutableMapOf<String, NativeToggleRow>()
    private val targetLabels = mutableMapOf<String, TextView>()
    private val targets = linkedMapOf("termux" to "Termux", "android" to "Android", "shizuku" to "Shizuku")
    private lateinit var execution: PhoneExecution
    private lateinit var cdp: OwnedCdpSession
    private lateinit var shizukuNote: TextView
    private var debugConfirmation = false
    private lateinit var startButton: NativeMaterialButtonView
    private lateinit var fields: LinearLayout
    private lateinit var termuxNote: TextView
    private var termuxPermissionNotice: TermuxPermissionNotice? = null
    private lateinit var origin: EditText
    private lateinit var secret: EditText
    private lateinit var status: TextView
    private var displayedTunnelError: PhoneTunnel.State? = null
    private lateinit var cloudflareFields: CloudflareSettingsFields
    private var savedClientToken: RememberedControllerRead<RememberedControllerCredentials>? = null
    private val clientTokenDraft = ClientTokenDraft()
    private var clientTokenVisible = false
    private lateinit var browserHost: FrameLayout
    private lateinit var screenContent: FrameLayout
    private val onboardingPreferences by lazy { getSharedPreferences("rc.onboarding", MODE_PRIVATE) }
    private val batteryOptimization by lazy { BatteryOptimizationAccess.forApp(this, ::launchPermissionSettings) }
    private lateinit var onboarding: PhonePermissionScreen
    private lateinit var permissionRows: PhonePermissionRows
    private lateinit var rememberControllerChoice: NativeToggleRow
    private lateinit var controllerSection: LinearLayout
    private lateinit var controllerContent: LinearLayout
    private lateinit var controllerNote: TextView
    private lateinit var forgetControllerButton: NativeMaterialButtonView

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(PhoneTheme.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activityTheme = PhoneTheme.mode(this)
        exports = ControlExports(this, savedInstanceState, ::closeBrowser, { preparedToken?.value }, ::render)
        ControlExports.takeImportedPreparedBearer()?.let { preparedToken = McpBearer.supplied(it) }
        PhoneTunnel.initialize(this)
        showReconnectNotice = savedInstanceState?.getBoolean(RECONNECT_AFTER_FOREGROUND_SESSION) == true
        screen = when {
            savedInstanceState?.getBoolean(SETTINGS_OPEN) == true -> Screen.SETTINGS
            !onboardingPreferences.getBoolean(ONBOARDING_COMPLETE, false) -> Screen.ONBOARDING
            else -> Screen.HOME
        }
        val savedTermuxPermissionNotice = savedInstanceState?.getString(TERMUX_PERMISSION_NOTICE)
        termuxPermissionNotice = TermuxPermissionNotice.entries.firstOrNull { it.name == savedTermuxPermissionNotice }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = resources.getBoolean(R.bool.rc_light_bars)
            isAppearanceLightNavigationBars = resources.getBoolean(R.bool.rc_light_bars)
        }
        title = getString(R.string.app_name)
        val body = column().apply {
            background = style.background()
            if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(body) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        headerBack = style.toolbarIcon(R.drawable.rc_material_arrow_back, getString(R.string.rc_back_to_control)) { backWithinRc() }
        browserButton = style.toolbarIcon(R.drawable.rc_material_language, getString(R.string.rc_open_browser)) {
            if (!ControlExports.browserBusy) openBrowser()
        }
        settingsButton = style.toolbarIcon(R.drawable.rc_material_settings, getString(R.string.rc_settings_title)) { showScreen(Screen.SETTINGS) }
        appIcon = style.brandIcon(getString(R.string.rc_about_control), ::showAbout)
        pendingCommands = commandCount(R.string.rc_target_pending)
        completedCommands = commandCount(R.string.rc_command_succeeded)
        commandCounts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(12), 0, 0, 0)
            addView(pendingCommands.row, LinearLayout.LayoutParams(dp(116), -2))
            addView(completedCommands.row, LinearLayout.LayoutParams(dp(116), -2))
            visibility = View.GONE
        }
        headerTitle = style.text(getString(R.string.rc_settings_title), heading = true).apply {
            gravity = android.view.Gravity.CENTER
        }
        undoSettings = style.toolbarIcon(R.drawable.rc_material_undo, getString(R.string.rc_settings_undo), ::resetTunnelDraft)
        applySettings = style.toolbarIcon(R.drawable.rc_material_check, getString(R.string.rc_settings_apply), ::applyTunnelSettings)
        header = NativeCenteredTopBarLayout(this, resources.displayMetrics.density,
            navigationView = FrameLayout(this).apply {
                addView(commandCounts, -2, -2)
                addView(headerBack, -2, -2)
                addView(undoSettings, -2, -2)
            },
            titleView = FrameLayout(this).apply {
                addView(appIcon, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
                addView(headerTitle, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
            },
            actionView = LinearLayout(this).apply {
                addView(browserButton, -2, -2)
                addView(settingsButton, -2, -2)
                addView(applySettings, -2, -2)
            },
            toolbarStyle = style.appearance.toolbars,
        ).apply { background = style.background(topBar = true) }
        body.addView(header)
        val panel = column().apply { setPaddingRelative(dp(16), dp(8), dp(16), dp(16)) }
        controlsScroll = ControlsScroll(this).apply { addView(panel) }
        commandTranscript = PhoneCommandTranscriptView(this, style)
        commandTranscript.view.apply {
            visibility = View.GONE
            setPaddingRelative(panel.paddingStart, panel.paddingTop, panel.paddingEnd, panel.paddingBottom)
        }
        browserHost = FrameLayout(this)
        onboarding = PhonePermissionScreen(this, style, ::openNotificationPermission, ::openAccessibilityPermission,
            ::openBatteryOptimizationPermission, ::finishOnboarding)
        screenContent = FrameLayout(this).apply {
            addView(browserHost, FrameLayout.LayoutParams(-1, -1))
            addView(controlsScroll, FrameLayout.LayoutParams(-1, -1))
            addView(commandTranscript.view, FrameLayout.LayoutParams(-1, -1))
            addView(onboarding, FrameLayout.LayoutParams(-1, -1))
        }
        val viewport = column().apply {
            addView(screenContent, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        body.addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(body)
        fun group(content: View, index: Int = panel.childCount): View =
            style.settingsGroup(style.appearance.groupSurfaces.settingsWarning).apply {
                addRow(content, NativeGroupLayout.LayoutParams(-1, -2))
                panel.addView(this, index, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        fun block() = column().apply { setPaddingRelative(dp(12), dp(10), dp(12), dp(10)) }
        val initialStatus = if (showReconnectNotice) getString(R.string.rc_session_reconnect) else ""
        status = style.text(initialStatus, secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
            setPaddingRelative(panel.paddingStart, 0, panel.paddingEnd, 0)
        }
        viewport.addView(status, LinearLayout.LayoutParams(-1, -2))
        startButton = button(getString(R.string.rc_home_start), true, ::toggleSession)
        body.addView(startButton, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = panel.paddingStart
            marginEnd = panel.paddingEnd
            bottomMargin = panel.paddingBottom
        })
        setup = column(); panel.addView(setup)
        val targetRows = style.settingsGroup()
        setup.addView(targetRows, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        for ((key, label) in targets) {
            val title = style.text(label)
            targetLabels[key] = title
            val choice = style.toggle(title) { selected ->
                if (key == "termux" && selected) {
                    checkTermux(requestAccess = true)
                } else if (key == "shizuku" && selected) {
                    val access = execution.shizukuAccess()
                    val uid = access.uid
                    if (uid != null && access.matchesCommandUid(uid)) {
                        selectShizukuTarget(uid)
                    } else if (uid != null && isShizukuBrokerUid(uid) && access.state in setOf("permission_required", "denied")) {
                        requestingShizukuUid = uid
                        runCatching { execution.requestPermission(uid) }.onSuccess {
                            refreshShizukuRequest()
                        }.onFailure {
                            requestingShizukuUid = null
                            status.setText(if (execution.shizukuNeedsPermissionSettings())
                                R.string.rc_shizuku_access_help else R.string.rc_shizuku_request_failed)
                        }
                    }
                } else {
                    if (selected) allowed.add(key) else allowed.remove(key)
                    if (key == "shizuku" && !selected) selectedShizukuUid = null
                    if (key == "termux" && !selected) termuxVerified = false
                    saveTargets()
                    if (key == "android" && !selected) {
                        debugConfirmation = false
                        cdp.disable()
                        browser?.invalidateSharedPage()
                    }
                }
                render()
            }
            targetRows.addRow(choice, NativeGroupLayout.LayoutParams(-1, -2).apply {
                dividerTop = targetChoices.isNotEmpty()
            })
            targetChoices[key] = choice
        }
        val rootTitle = style.text(getString(R.string.rc_main_root))
        targetLabels["root"] = rootTitle
        rootShellChoice = style.toggle(rootTitle, ::chooseRoot)
        targetRows.addRow(rootShellChoice, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
        val settings = column(); settingsPanel = settings; panel.addView(settings)
        val theme = buildThemeSettings()
        permissionRows = PhonePermissionRows(this, style, ::openNotificationPermission, ::openAccessibilityPermission,
            ::openBatteryOptimizationPermission, manageGranted = true)
        val provider = column().also(::buildTunnelSettings)
        accessSettingsSection = phoneSettingsAccessSection(this, style, theme, permissionRows.view)
        settings.addView(accessSettingsSection)
        settings.addView(provider, LinearLayout.LayoutParams(-1, -2).apply {
            val selectors = style.appearance.settingsSelectors
            topMargin = dp(selectors.recordingSection.titleTopInsetDp + selectors.retentionSection.trailingInsetDp)
        })
        buildBrowserAndRequestSettings(settings)
        skipConnectionSetup = button(getString(R.string.rc_onboarding_connection_later)) { backWithinRc() }
            .also(settings::addView)
        val advanced = column().also { normalSettingsSections = it; settings.addView(it) }
        providerSettings = PhoneMcpProviderSettings(
            this, style, worker, ::providerSettingsAvailable, ::canEditProviderSettings, ::render, ::onSettingsEdited,
        )
        advanced.addView(style.sectionLabel(R.string.rc_settings_integrations))
        advanced.addView(providerSettings.view, LinearLayout.LayoutParams(-1, -2))
        controllerSection = column().also { advanced.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        val state = column().apply { setPaddingRelative(dp(12), 0, dp(12), dp(8)) }
        controllerContent = state
        style.settingsGroup().also { group ->
            controllerSection.addView(group, LinearLayout.LayoutParams(-1, -2))
            group.addRow(state, NativeGroupLayout.LayoutParams(-1, -2))
        }
        shizukuNote = style.text(secondary = true); setup.addView(shizukuNote)
        val debug = block()
        debuggingPanel = group(debug, index = 1)
        debug.addView(style.text(getString(R.string.rc_debug_disclosure)))
        val cancelDebug = button(getString(R.string.rc_main_cancel)) { debugConfirmation = false; render() }
        val cdpButton = button(getString(R.string.rc_main_enable_debugging), true, ::toggleDebugging)
        debug.addView(style.actionPair(cdpButton, cancelDebug))
        termuxNote = style.text(secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        setup.addView(termuxNote)
        fields = column(); state.addView(fields)
        origin = field(getString(R.string.rc_main_bridge_origin), false)
        secret = field(getString(R.string.rc_main_pairing_token), true)
        secret.doAfterTextChanged { renderThemeSettings() }
        origin.nextFocusForwardId = secret.id
        rememberControllerChoice = style.toggle(getString(R.string.rc_controller_remember)) { checked ->
            rememberController = checked
            style.bindToggle(rememberControllerChoice, checked)
        }.also(state::addView)
        fields.addView(button(getString(R.string.rc_main_connect_bridge), true) { start(local = false) })
        controllerNote = style.text(secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        state.addView(controllerNote)
        forgetControllerButton = button(getString(R.string.rc_controller_forget)) { forgetController() }; state.addView(forgetControllerButton)
        buildExportSettings(advanced)
        cdp = OwnedCdpSession(
            this,
            canAuthorize = { execution.shizukuAccess().uid == ANDROID_SHELL_UID },
            isAuthorized = { execution.shizukuAccess().matchesCommandUid(ANDROID_SHELL_UID) },
            requestAuthorization = { execution.requestPermission(ANDROID_SHELL_UID) },
            currentBackend = ::savedBrowserBackend,
        ) {
            browser?.showDebugFeedback(
                if (foreground && visibleBrowser() != null) getString(R.string.rc_debug_ended) else null,
                previous = getString(R.string.rc_debug_enabled),
            )
            handler.post {
                if (foreground && !isFinishing && !isDestroyed && !cdp.isEnabled) {
                    render()
                }
            }
        }
        val activity = WeakReference(this)
        val activityHandler = handler
        execution = PhoneExecution(applicationContext) { activityHandler.post {
            activity.get()?.takeUnless { it.isDestroyed }?.let { owner ->
                owner.refreshShizukuRequest()
                if (owner.foreground) {
                    owner.refreshBrowserAccess()
                    owner.render()
                }
            }
        } }
        val restoredTargets = savedInstanceState?.getStringArrayList(SELECTED_TARGETS)
            ?: selectionPreferences.getStringSet(SELECTED_TARGETS, null)?.toList()
        allowed.addAll(restoredTargets?.filter(targets::containsKey) ?: availability().initialSelection())
        selectedShizukuUid = (savedInstanceState?.getInt(SELECTED_SHIZUKU_UID, -1)
            ?: selectionPreferences.getInt(SELECTED_SHIZUKU_UID, -1)).takeIf(::isShizukuBrokerUid)
        rootShellOptIn = selectionPreferences.getBoolean(ROOT_SELECTED, false)
        appControlObserver = CrossAppSessionService.observe { if (foreground && !isDestroyed) render() }
        commandTranscript.restore(savedInstanceState?.getBundle("command_transcript"))
        commandObserver = PhoneCommandTranscript.observe(::bindCommandTranscript)
        backgroundObserver = BridgeAvailabilityService.observe {
            if (foreground && !isDestroyed) {
                refreshBackgroundPresentation()
                render()
            }
        }
        readController()
        if (screen == Screen.SETTINGS) {
            retainedSettings = lastNonConfigurationInstance as? RetainedPhoneSettingsDraft
            settingsApplyOperation = retainedSettings?.applyOperation ?: inFlightSettingsApply
            savingTunnelConfig = settingsApplyOperation != null
            themeDraft.restore(retainedSettings?.theme, PhoneTheme.mode(this))
            retainedSettings?.integrations?.let(providerSettings::restoreDraft)
            clientTokenDraft.restore(retainedSettings?.clientTokenRotation)
            browserDraft.restore(retainedSettings?.browser, savedBrowserPreferences())
            requestDraft.restore(retainedSettings?.requestPreferences, requestSettings.snapshot())
        }
        (lastNonConfigurationInstance as? PhoneBrowserView.RecreationState)?.let {
            if (!ControlExports.browserBusy) openBrowser()?.restoreAfterRecreation(it) ?: render() else render()
        } ?: render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        exports.saveState(outState)
        outState.putBundle("command_transcript", commandTranscript.save())
        outState.putStringArrayList(SELECTED_TARGETS, ArrayList(allowed))
        outState.putInt(SELECTED_SHIZUKU_UID, selectedShizukuUid ?: -1)
        outState.putBoolean(SETTINGS_OPEN, screen == Screen.SETTINGS)
        termuxPermissionNotice?.let { outState.putString(TERMUX_PERMISSION_NOTICE, it.name) }
        if (showReconnectNotice || pairing != null) outState.putBoolean(RECONNECT_AFTER_FOREGROUND_SESSION, true)
    }

    override fun onRetainNonConfigurationInstance(): Any? {
        appearanceSession?.let { return it }
        if (screen != Screen.SETTINGS) {
            return browser?.takeIf { screen == Screen.BROWSER && !protectWhilePaused && pairing == null }
                ?.captureForRecreation()
        }
        val edits = if (savedTunnelInputs == null) retainedSettings?.credentials.orEmpty() else {
            TunnelProvider.entries.filter(::hasTunnelEdits).associateWith { provider ->
                tunnelInputs(provider).map { it.text.toString() }
            }
        }
        return RetainedPhoneSettingsDraft(
            themeDraft.selected,
            selectedTunnelProvider().takeIf { tunnelDraft.hasProviderChange } ?: retainedSettings?.provider,
            edits,
            providerSettings.retainDraft(),
            settingsApplyOperation,
            clientTokenDraft.rotation,
            browserDraft.retain(),
            requestDraft.selected,
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onSettingsEdited()
        render()
    }

    private fun backWithinRc(): Boolean {
        if (screen == Screen.ONBOARDING) return false
        if (screen == Screen.HOME) return pairing?.backgroundProfile != null && moveTaskToBack(true)
        if (screen == Screen.SETTINGS) {
            if (savingTunnelConfig) return true
            if (hasSettingsDraft() && !settingsBackConfirmation.confirm(SystemClock.uptimeMillis())) {
                flashSettingsActions()
                status.setText(R.string.rc_settings_back_hint)
                render()
            } else {
                showScreen(Screen.HOME)
                applyCommittedAppearance()
            }
        } else if (browser?.goBack() != true) showScreen(Screen.HOME)
        return true
    }

    // API 33+ uses the platform OnBackInvokedDispatcher; this is the API 28–32 fallback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!backWithinRc()) super.onBackPressed()
    }

    private fun updateRouteBack() {
        if (Build.VERSION.SDK_INT < 33) return
        if (screen == Screen.ONBOARDING || (screen == Screen.HOME && pairing?.backgroundProfile == null)) {
            routeBack?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
            routeBack = null
        } else if (routeBack == null) {
            val callback = OnBackInvokedCallback { if (!backWithinRc()) finish() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            routeBack = callback
        }
    }

    private fun showScreen(next: Screen) {
        if (next != screen) {
            if (screen == Screen.SETTINGS && savingTunnelConfig) return
            hideTabUndo()
            closeAbout()
            cancelControllerStart()
            if (screen == Screen.SETTINGS) {
                if (firstConnectionSetup && next == Screen.HOME) {
                    onboardingPreferences.edit().putBoolean(ONBOARDING_COMPLETE, true).apply()
                }
                providerSettings.leaveSettings()
                themeDraft.discard()
                browserDraft.discard()
                requestDraft.discard()
                clientTokenDraft.discard()
                onSettingsEdited()
                clearTunnelInputs()
                secret.text.clear()
            }
            if (screen == Screen.BROWSER) {
                browser?.leaveBrowserScreen()
                debugConfirmation = false
                cdp.disable()
                browser?.invalidateSharedPage()
            }
            screen = next
            if (next == Screen.SETTINGS) {
                providerSettings.refresh()
                val inFlight = inFlightSettingsApply
                if (inFlight == null) readTunnelInputs() else observeSettingsApply(inFlight)
            }
            controlsScroll.scrollTo(0, 0)
        }
        render()
    }

    private fun toggleSession() {
        val session = pairing
        when {
            session != null -> {
                if (session.mcp != null) session.stop("") { BridgeAvailabilityService.disable(this) }
                else session.stop("")
            }
            BridgeAvailabilityService.restoringSession() -> BridgeAvailabilityService.disable(this)
            CrossAppSessionService.ownsSession -> { CrossAppSessionService.stop(); render() }
            else -> start(local = true)
        }
    }

    private fun toggleDebugging() {
        val view = browser ?: return
        if (cdp.isEnabled) { cdp.disable(); render(); return }
        val availability = availability()
        if (!foreground || !hasWindowFocus() || "android" !in allowed || !availability.canOfferBrowserDebugging ||
            !view.canEnableCdp || savedBrowserBackend() != BrowserBackend.BUILT_IN) return
        if (!debugConfirmation) { debugConfirmation = true; render(); return }
        debugConfirmation = false
        render()
        cdp.enable(view) { enabled ->
            if (foreground && visibleBrowser() === view) {
                val message = when {
                    enabled && cdp.isEnabled -> R.string.rc_debug_enabled
                    execution.shizukuState() in setOf("permission_required", "denied") -> R.string.rc_debug_needs_permission
                    else -> R.string.rc_debug_unavailable
                }
                view.showDebugFeedback(getString(message))
                render()
            }
        }
    }

    private fun visibleClientToken() =
        clientTokenDraft.rotation?.bearer ?: (savedClientToken as? RememberedControllerRead.Ready)?.value?.bearer

    private fun canRevealClientToken() = foreground && hasWindowFocus() && screen == Screen.SETTINGS &&
        selectedTunnelProvider() == TunnelProvider.CLOUDFLARE && !savingTunnelConfig && !exports.busy

    private fun toggleClientTokenReveal() {
        if (!canRevealClientToken() || visibleClientToken() == null) return
        if (!clientTokenVisible) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        clientTokenVisible = !clientTokenVisible
        render()
    }

    private fun canStageClientToken() = canRevealClientToken() && controllerMetadataReady &&
        !controllerChanging && controllerStart == null && preparedToken == null &&
        (savedClientToken is RememberedControllerRead.Ready || savedClientToken == RememberedControllerRead.Missing) &&
        canRotateLocalClientToken(this)

    private fun stageClientToken() {
        if (!canStageClientToken()) return
        val previous = (savedClientToken as? RememberedControllerRead.Ready)?.value?.profile?.id
        clientTokenDraft.stage(previous) { randomToken() }
        hideClientToken()
        onSettingsEdited()
        render()
    }

    private fun hideClientToken() {
        if (!clientTokenVisible) return
        clientTokenVisible = false
        renderClientToken()
        updateWindowProtection()
    }

    private fun renderClientToken() {
        val placeholder = when (savedClientToken) {
            null -> R.string.rc_client_token_loading
            RememberedControllerRead.Missing -> R.string.rc_client_token_missing
            else -> R.string.rc_client_token_unavailable
        }
        cloudflareFields.bindClientToken(visibleClientToken(), clientTokenVisible, getString(placeholder),
            canReveal = canRevealClientToken(), canRegenerate = canStageClientToken())
    }

    private fun copyClientToken() {
        if (!canRevealClientToken() || !clientTokenVisible) return
        val token = visibleClientToken() ?: return
        val clip = ClipData.newPlainText(getString(R.string.rc_token_clipboard_label), token).apply {
            // The sensitive preview hint can be supplied on older Android versions too.
            description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        val copied = try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(clip)
            clipboard != null
        } catch (_: SecurityException) {
            false
        }
        if (!copied) {
            status.setText(R.string.rc_token_copy_failed)
            renderStatus(visibleScreen = true)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.rc_token_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearPreparation() {
        preparedToken = null
        hideClientToken()
    }

    private fun readController() {
        val store = controllerStore
        val revision = controllerRevision
        val storedRevision = controllerStoreRevision
        if (controllerPeekRevision == storedRevision) return
        controllerPeekRevision = storedRevision
        worker.execute {
            val stored = store.peek()
            handler.post {
                if (controllerPeekRevision == storedRevision) controllerPeekRevision = -1L
                if (revision != controllerRevision || isDestroyed) return@post
                acceptControllerMetadata(stored, storedRevision)
                render()
            }
        }
    }

    private fun acceptControllerMetadata(stored: RememberedControllerRead<RememberedControllerProfile>, revision: Long) {
        if (revision != controllerStoreRevision) readController()
        else { controllerRead = stored; controllerReadRevision = revision }
    }

    private fun savedController(kind: RememberedControllerKind? = null): RememberedControllerProfile? =
        (controllerRead as? RememberedControllerRead.Ready)?.value?.takeIf { controllerMetadataReady && (kind == null || it.kind == kind) }

    private fun controllerForNormalStart(local: Boolean): RememberedControllerProfile? = if (!local) {
        savedController(RememberedControllerKind.EXISTING_BRIDGE_PAIRING)?.takeIf {
            val enteredOrigin = origin.text.toString().trim()
            secret.text.isBlank() && (enteredOrigin.isEmpty() || enteredOrigin == it.origin)
        }
    } else savedController(RememberedControllerKind.ON_DEVICE_MCP)?.takeIf { preparedToken == null }

    private fun canStartController() = foreground && hasWindowFocus() && !isFinishing && !isDestroyed && pairing == null &&
        !CrossAppSessionService.ownsSession && !controllerChanging &&
        PhoneSession.current == null && controllerMetadataReady && controllerStart == null && !savingTunnelConfig &&
        inFlightSettingsApply == null &&
        !exports.busy && !targetVerificationPending && !requestingNotifications && !BridgeAvailabilityService.restoringSession()

    private fun loadController(
        read: (() -> Boolean) -> RememberedControllerRead<RememberedControllerCredentials>,
        use: (RememberedControllerCredentials) -> Unit,
    ) {
        val admission = AtomicBoolean(true)
        val storedRevision = controllerStoreRevision
        fun admitted() = admission.get() && controllerStoreRevision == storedRevision
        controllerStart = admission
        controllerMessage = R.string.rc_controller_loading
        render()
        worker.execute {
            val loaded = read(::admitted)
            handler.post {
                if (controllerStart !== admission) return@post
                controllerStart = null
                controllerMessage = 0
                if (!admitted() || !canStartController()) {
                    status.text = getString(R.string.rc_main_start_cancelled)
                    readController(); render(); return@post
                }
                if (loaded is RememberedControllerRead.Ready) use(loaded.value)
                else {
                    controllerMessage = R.string.rc_controller_load_failed
                    status.text = getString(R.string.rc_main_credential_read_failed)
                    readController()
                    render()
                }
            }
        }
    }

    private fun cancelControllerStart() {
        val admission = controllerStart ?: return
        admission.set(false)
        controllerStart = null
        controllerMessage = 0
    }

    private fun rememberController(kind: RememberedControllerKind, address: String?, bearer: String, finished: (Boolean) -> Unit = {}) {
        val store = controllerStore
        val label = getString(if (kind == RememberedControllerKind.ON_DEVICE_MCP) R.string.rc_controller_local else R.string.rc_controller_bridge)
        val revision = ++controllerRevision
        val storedRevision = ++controllerStoreRevision
        controllerChanging = true
        controllerMessage = R.string.rc_controller_saving
        worker.execute {
            val saved = store.save(label, kind, address, bearer)
            val latest = if (saved is RememberedControllerRead.Ready) saved else store.peek()
            handler.post {
                if (saved is RememberedControllerRead.Ready && BridgeAvailabilityService.profileId(applicationContext) != null) {
                    BridgeAvailabilityService.disable(applicationContext)
                }
                if (revision == controllerRevision && !isDestroyed) {
                    controllerChanging = false
                    controllerMessage = if (saved is RememberedControllerRead.Ready) 0 else R.string.rc_controller_save_failed
                    acceptControllerMetadata(latest, storedRevision)
                    finished(saved is RememberedControllerRead.Ready)
                    render()
                }
            }
        }
    }

    private fun forgetController() {
        if (!foreground || !hasWindowFocus() || isFinishing || isDestroyed || exports.busy) return
        if (!controllerMetadataReady) { readController(); render(); return }
        val wasFocused = forgetControllerButton.hasFocus()
        cancelControllerStart()
        rememberController = false
        val session = PhoneSession.current
        if (session == null) BridgeAvailabilityService.disable(this)
        else session.stop("") { BridgeAvailabilityService.disable(this) }
        CrossAppSessionService.stop()
        clearPreparation()
        secret.text.clear()
        val store = controllerStore
        val revision = ++controllerRevision
        val storedRevision = ++controllerStoreRevision
        controllerChanging = true
        controllerMessage = R.string.rc_controller_forgetting
        render()
        worker.execute {
            val forgotten = store.forget()
            val latest = if (forgotten) RememberedControllerRead.Missing else store.peek()
            handler.post {
                if (revision == controllerRevision && !isDestroyed) {
                    val returnFocus = wasFocused && (currentFocus == null || currentFocus === forgetControllerButton)
                    controllerChanging = false
                    controllerMessage = if (forgotten) R.string.rc_controller_forgotten else R.string.rc_controller_forget_failed
                    acceptControllerMetadata(latest, storedRevision)
                    render()
                    if (forgotten && returnFocus && foreground && hasWindowFocus()) {
                        if (startButton.isShown && startButton.isEnabled) startButton.requestFocus()
                        else if (settingsButton.isShown) settingsButton.accessibilityAction.requestFocus()
                    }
                }
            }
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = style.dp(value)
    private fun button(value: String, primary: Boolean = false, action: () -> Unit) = style.button(value, primary, action).apply {
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        filterTouchesWhenObscured = true
    }
    private fun setupEditor(password: Boolean) = style.input().apply {
        setSingleLine(); isSaveEnabled = false; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        inputType = InputType.TYPE_CLASS_TEXT or (if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI)
        if (id == View.NO_ID) id = View.generateViewId()
        val imeAction = if (password) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
        imeOptions = imeAction or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    private fun field(value: String, password: Boolean) = setupEditor(password).also {
        fields.addView(style.labeledInput(value, it))
    }
    private fun availability(shizuku: PhoneExecution.ShizukuAccess = execution.shizukuAccess()) =
        TargetAvailability(TermuxWorkspace.installation(this), shizuku.state, shizuku.uid,
            termuxVerified && TermuxWorkspace.accessState(this) == "probe_required", execution.rootState() == "verified")

    private fun refreshShizukuRequest() {
        val expectedUid = requestingShizukuUid ?: return
        val shizuku = execution.shizukuAccess()
        val granted = shizuku.matchesCommandUid(expectedUid)
        if (!granted && shizuku.uid == expectedUid && execution.isShizukuPermissionPending()) return
        requestingShizukuUid = null
        execution.clearShizukuPermissionAttempt()
        if (granted) {
            selectShizukuTarget(expectedUid)
        } else if (isShizukuBrokerUid(shizuku.uid) && shizuku.uid != expectedUid) {
            status.setText(R.string.rc_shizuku_enable_current_mode)
        } else if (shizuku.state == "denied" && !shizuku.needsPermissionSettings) {
            status.setText(R.string.rc_shizuku_denied)
        } else if (shizuku.state == "permission_required") {
            status.setText(R.string.rc_shizuku_request_failed)
        }
    }

    private fun selectShizukuTarget(uid: Int) {
        selectedShizukuUid = uid
        allowed.add("shizuku")
        saveTargets()
        if (getString(R.string.rc_shizuku_request_failed).contentEquals(status.text) ||
            getString(R.string.rc_shizuku_denied).contentEquals(status.text) ||
            getString(R.string.rc_shizuku_access_help).contentEquals(status.text) ||
            getString(R.string.rc_shizuku_enable_current_mode).contentEquals(status.text)) status.text = ""
    }

    private fun saveTargets() = selectionPreferences.edit()
        .putStringSet(SELECTED_TARGETS, allowed.toSet())
        .putInt(SELECTED_SHIZUKU_UID, selectedShizukuUid ?: -1).apply()

    private fun checkTermux(requestAccess: Boolean) {
        if (pairing != null || verifyingTermux || isFinishing || isDestroyed || BridgeAvailabilityService.restoringSession()) return
        when (TermuxWorkspace.accessState(this)) {
            "permission_required" -> if (requestAccess) requestPermissions(arrayOf(TermuxWorkspace.permission), TERMUX_PERMISSION_REQUEST)
            "probe_required" -> {
                verifyingTermux = true
                TermuxWorkspace.probe(this, SystemClock.elapsedRealtime() + 8000L) { outcome, message ->
                    if (isDestroyed || isFinishing) return@probe
                    verifyingTermux = false
                    termuxVerified = outcome == "completed"
                    if (termuxVerified) {
                        allowed.add("termux")
                        saveTargets()
                        if (termuxProbeFailure?.contentEquals(status.text) == true) status.text = ""
                        termuxProbeFailure = null
                    } else {
                        termuxProbeFailure = message
                        status.text = message
                    }
                    render()
                }
            }
            else -> if (requestAccess) {
                val message = getString(R.string.rc_main_termux_enable_required)
                termuxProbeFailure = message
                status.text = message
            }
        }
        render()
    }

    private fun settingsSection(parent: LinearLayout, label: Int): NativeGroupLayout {
        parent.addView(style.sectionLabel(label))
        return style.settingsGroup().also { parent.addView(it, LinearLayout.LayoutParams(-1, -2)) }
    }

    private fun canExport() = foreground && screen == Screen.SETTINGS && !isFinishing && !isDestroyed &&
        PhoneSession.current == null && !CrossAppSessionService.ownsSession &&
        controllerMetadataReady && controllerStart == null && !controllerChanging && !savingTunnelConfig &&
        !BridgeAvailabilityService.restoringSession() && !targetVerificationPending && !providerSettings.busy && !hasSettingsDraft()

    private fun providerSettingsAvailable() = screen == Screen.SETTINGS &&
        !isFinishing && !isDestroyed && !exports.busy && !requestingNotifications &&
        (!savingTunnelConfig || providerSettings.busy)

    private fun canEditProviderSettings() = foreground && hasWindowFocus() && providerSettingsAvailable()

    private fun buildExportSettings(parent: LinearLayout) {
        exports.buildSettings(settingsSection(parent, R.string.rc_settings_exports), style, ::canExport, ::refreshImportedSettings)
    }

    private fun refreshImportedSettings() {
        clearPreparation()
        clearTunnelInputs()
        cdp.refreshBackend()
        pairing?.refreshBrowserBackend()
        themeDraft.discard()
        browserDraft.discard()
        requestDraft.discard()
        providerSettings.discardDraft()
        allowed.clear()
        val selectedTargets = selectionPreferences.getStringSet(SELECTED_TARGETS, null)
        allowed.addAll(selectedTargets?.filter(targets::containsKey) ?: availability().initialSelection())
        selectedShizukuUid = selectionPreferences.getInt(SELECTED_SHIZUKU_UID, -1).takeIf(::isShizukuBrokerUid)
        rootShellOptIn = selectionPreferences.getBoolean(ROOT_SELECTED, false)
        termuxVerified = false
        restoredRootChecked = false
        readController()
        recreate()
    }

    private fun themeSettingsAvailable() = screen == Screen.SETTINGS &&
        controllerStart == null && !controllerChanging &&
        preparedToken == null && !savingTunnelConfig &&
        !exports.busy && !providerSettings.busy && secret.text.isEmpty()

    private fun canChangeTheme() = foreground && hasWindowFocus() && themeSettingsAvailable()

    private fun buildThemeSettings(): View {
        themeSelector = style.appearance.settingsSelectors.createThemeSelector(
            this, style.colors.settingsControls, PhoneTheme.mode(this), style.textDensity, style.fontResolver,
            inputAllowed = ::canChangeTheme, onSelectionRequest = ::requestTheme,
        ).apply { filterTouchesWhenObscured = true }
        return themeSelector
    }

    private fun requestTheme(mode: NativeThemeMode): Boolean {
        if (!canChangeTheme()) return false
        if (themeDraft.select(mode, PhoneTheme.mode(this))) {
            onSettingsEdited()
            render()
        }
        return true
    }

    private fun renderThemeSettings() {
        val enabled = themeSettingsAvailable()
        val selected = themeDraft.displayed(PhoneTheme.mode(this))
        if (renderedTheme != selected) {
            renderedTheme = selected
            themeSelector.bind(selected, style.colors.settingsControls, style.textDensity, style.fontResolver)
        }
        if (themeSelector.isEnabled == enabled) return
        themeSelector.isEnabled = enabled
        // The theme wrapper gates input independently of its child choice semantics.
        themeChoices?.isEnabled = enabled
    }

    private fun tunnelSettingsAvailable() = screen == Screen.SETTINGS &&
        PhoneSession.current == null && !CrossAppSessionService.ownsSession &&
        BridgeAvailabilityService.profileId(this) == null && PhoneTunnel.state == PhoneTunnel.State.STOPPED &&
        controllerMetadataReady && controllerStart == null && !controllerChanging && !savingTunnelConfig && !exports.busy && savedTunnelInputs != null

    private fun canEditTunnelSettings() = foreground && tunnelSettingsAvailable()

    private fun canSelectTunnelProvider() = hasWindowFocus() && canEditTunnelSettings()

    private fun savedBrowserBackend() = phoneBrowserSelection(this).packageName

    private fun savedBrowserPreferences() = phoneBrowserSelection(this).preferences

    private fun builtInBrowserAvailable() = phoneBrowserSelection(this).builtInAvailable

    private fun browserAndRequestSettingsAvailable() = screen == Screen.SETTINGS && !savingTunnelConfig && !exports.busy

    private fun canEditBrowserAndRequests() = foreground && hasWindowFocus() && browserAndRequestSettingsAvailable()

    private fun buildBrowserAndRequestSettings(parent: LinearLayout) {
        val spacing = style.appearance.settingsSelectors.retentionSection
        browserChoices = style.settingsSegments(::canEditBrowserAndRequests).apply {
            filterTouchesWhenObscured = true
            onSelectionRequest = { id ->
                if (!canEditBrowserAndRequests() ||
                    id !in setOf(BUILT_IN_BROWSER_CHOICE, CHROMIUM_BROWSER_CHOICE) ||
                    (id == CHROMIUM_BROWSER_CHOICE && !installedCdpAccessAvailable(this@PhoneActivity))) false else {
                    editBrowserSettings { current ->
                        val packageName = when {
                            id == BUILT_IN_BROWSER_CHOICE -> BrowserBackend.BUILT_IN
                            current.usesChromium -> current.packageName
                            else -> browserDraft.packageForChromium(savedBrowserPreferences()) {
                                BrowserBackend.chromiumCandidates(this@PhoneActivity).singleOrNull()?.packageName
                            }
                        }
                        current.copy(packageName = packageName)
                    }
                    true
                }
            }
        }
        parent.addView(style.selectorRow(getString(R.string.rc_settings_browser_backend), browserChoices),
            LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(style.appearance.settingsSelectors.recordingSection.titleTopInsetDp + spacing.trailingInsetDp)
            })
        chromiumPackageChoice = PhoneChromiumChoice(this, style, ::showChromiumPicker)
        disableBuiltInChoice = style.toggle(getString(R.string.rc_settings_browser_disable_builtin)) { disabled ->
            if (canEditBrowserAndRequests()) editBrowserSettings { it.copy(disableBuiltIn = disabled) }
        }
        browserAuthorization = button(getString(R.string.rc_settings_browser_authorize)) {
            if (canEditBrowserAndRequests()) {
                val access = execution.shizukuAccess()
                val uid = access.uid?.takeIf(::isShizukuBrokerUid)
                if (uid != null && !access.matchesCommandUid(uid)) {
                    runCatching { execution.requestPermission(uid) }.onFailure {
                        status.setText(if (execution.shizukuNeedsPermissionSettings())
                            R.string.rc_shizuku_access_help else R.string.rc_shizuku_request_failed)
                        render()
                    }
                }
            }
        }
        chromiumSettings = style.settingsGroup().apply {
            addRow(chromiumPackageChoice, NativeGroupLayout.LayoutParams(-1, -2))
            addRow(browserAuthorization, NativeGroupLayout.LayoutParams(-1, -2))
            addRow(disableBuiltInChoice, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
        }
        parent.addView(chromiumSettings, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(spacing.bodyGapDp)
        })
        requestChoice = style.toggle(getString(R.string.rc_settings_agent_requests)) { enabled ->
            editRequestSettings { it.copy(enabled = enabled) }
        }
        requestOverlayChoice = style.toggle(getString(R.string.rc_settings_agent_overlays)) { enabled ->
            editRequestSettings { it.copy(overlayEnabled = enabled) }
        }
        requestNotificationPermission = button(getString(R.string.rc_settings_agent_notification_permission)) {
            if (canOpenPermissions()) {
                val notifications = getSystemService(android.app.NotificationManager::class.java)
                if (notifications?.areNotificationsEnabled() == true) {
                    openPermissionSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, AgentRequests.CHANNEL))
                } else openNotificationPermission()
            }
        }
        requestOverlayPermission = button(getString(R.string.rc_settings_agent_overlay_permission)) {
            if (canOpenPermissions()) openPermissionSettings(AgentRequestSettings.overlayPermissionIntent(this))
        }
        val requestRows = style.settingsGroup().apply {
            addRow(requestChoice, NativeGroupLayout.LayoutParams(-1, -2))
            addRow(requestNotificationPermission, NativeGroupLayout.LayoutParams(-1, -2))
            addRow(requestOverlayChoice, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
            addRow(requestOverlayPermission, NativeGroupLayout.LayoutParams(-1, -2))
        }
        requestSettingsSection = column().apply {
            addView(style.sectionLabel(R.string.rc_settings_agent_notifications), LinearLayout.LayoutParams(-1, -2))
            addView(requestRows, LinearLayout.LayoutParams(-1, -2))
        }
        parent.addView(requestSettingsSection, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(spacing.trailingInsetDp)
        })
    }

    private fun editBrowserSettings(transform: (PhoneBrowserPreferences) -> PhoneBrowserPreferences) {
        val saved = savedBrowserPreferences()
        if (browserDraft.select(transform(browserDraft.displayed(saved)), saved)) {
            onSettingsEdited()
            render()
        }
    }

    private fun showChromiumPicker() {
        if (!canEditBrowserAndRequests() || !installedCdpAccessAvailable(this)) return
        val selection = browserDraft.displayed(savedBrowserPreferences()).packageName
        val candidates = chromiumPickerCandidates()
        if (candidates.isEmpty()) return
        showPhoneChromiumPicker(chromiumPackageChoice, candidates, selection,
            canSelect = {
                foreground && !isFinishing && !isDestroyed && browserAndRequestSettingsAvailable() &&
                    installedCdpAccessAvailable(this)
            },
        ) { packageName ->
            // The focused popup owns window focus; Activity.hasWindowFocus() is false here.
            if (foreground && !isFinishing && !isDestroyed && browserAndRequestSettingsAvailable() &&
                installedCdpAccessAvailable(this) &&
                chromiumPickerCandidates().any { it.packageName == packageName }) {
                editBrowserSettings { it.copy(packageName = packageName) }
            }
        }
    }

    private fun chromiumPickerCandidates(): List<InstalledBrowser> = BrowserBackend.chromiumCandidates(this)

    private fun refreshBrowserAccess() {
        val generation = ++browserAccessGeneration
        val activity = WeakReference(this)
        refreshInstalledCdpAccess(applicationContext) {
            activity.get()?.takeIf {
                it.foreground && !it.isFinishing && !it.isDestroyed &&
                    it.browserAccessGeneration == generation
            }?.render()
        }
    }

    private fun editRequestSettings(transform: (AgentRequestPreferences) -> AgentRequestPreferences) {
        if (!canEditBrowserAndRequests()) return
        val saved = requestSettings.snapshot()
        if (requestDraft.select(transform(requestDraft.displayed(saved)), saved)) {
            onSettingsEdited()
            render()
        }
    }

    // This renders capability state only. Input and Apply independently revalidate actual access.
    private fun renderBrowserSelection(accessAvailable: Boolean) {
        val available = browserAndRequestSettingsAvailable()
        val editable = canEditBrowserAndRequests()
        val browserSettings = browserDraft.displayed(savedBrowserPreferences())
        val selected = browserSettings.packageName
        browserChoices.bind(
            listOf(
                NativeChoice(BUILT_IN_BROWSER_CHOICE, getString(R.string.rc_settings_browser_builtin), enabled = available),
                NativeChoice(CHROMIUM_BROWSER_CHOICE, getString(R.string.rc_settings_browser_chromium),
                    enabled = available && accessAvailable,
                    contentDescription = if (accessAvailable) null else
                        getString(R.string.rc_settings_browser_chromium) + ": " + getString(R.string.rc_permission_unavailable)),
            ),
            if (browserSettings.usesChromium) CHROMIUM_BROWSER_CHOICE else BUILT_IN_BROWSER_CHOICE,
            style.settingsSelectionPalette,
        )
        chromiumSettings.visibility = if (browserSettings.usesChromium) View.VISIBLE else View.GONE
        val installed = if (browserSettings.usesChromium) chromiumPickerCandidates() else emptyList()
        val chosen = installed.firstOrNull { it.packageName == selected }
        chromiumPackageChoice.bind(chosen, selected, installed.isNotEmpty(), editable && accessAvailable)
        style.bindToggle(disableBuiltInChoice, browserSettings.disableBuiltIn, available)
        val browserAccess = execution.shizukuAccess()
        val needsBrowserGrant = !accessAvailable && chosen != null &&
            browserAccess.uid?.let { isShizukuBrokerUid(it) && !browserAccess.matchesCommandUid(it) } == true
        browserAuthorization.visibility = if (needsBrowserGrant) View.VISIBLE else View.GONE
        style.bindButton(browserAuthorization, editable && !requestingShizuku)
    }

    private fun renderBrowserAndRequestSettings() {
        if (screen != Screen.SETTINGS) return
        renderBrowserSelection(installedCdpAccessAvailable(this))
        val available = browserAndRequestSettingsAvailable()
        val editable = canEditBrowserAndRequests()
        val requests = requestDraft.displayed(requestSettings.snapshot())
        style.bindToggle(requestChoice, requests.enabled, available)
        style.bindToggle(requestOverlayChoice, requests.overlayEnabled, available && requests.enabled)
        requestNotificationPermission.visibility = if (requests.enabled && !AgentRequestSettings.notificationsAvailable(this)) {
            View.VISIBLE
        } else View.GONE
        style.bindButton(requestNotificationPermission, editable && !requestingNotifications)
        requestOverlayPermission.visibility = if (requests.enabled && requests.overlayEnabled &&
            !AgentRequestSettings.overlayAvailable(this)) View.VISIBLE else View.GONE
        style.bindButton(requestOverlayPermission, editable && !requestingNotifications)
        style.bindButton(skipConnectionSetup, editable)
    }

    private fun buildTunnelSettings(parent: LinearLayout) {
        tunnelProviderChoice = style.settingsSegments(::canSelectTunnelProvider).apply {
            filterTouchesWhenObscured = true
            onSelectionRequest = { key ->
                val provider = TunnelProvider.entries.firstOrNull { it.name == key }
                if (provider == null || !canSelectTunnelProvider()) false else {
                    if (tunnelDraft.select(provider, PhoneTunnel.provider(this@PhoneActivity))) {
                        onSettingsEdited()
                        dismissTunnelKeyboard()
                        setTunnelKeysVisible(false)
                        if (provider != TunnelProvider.CLOUDFLARE) hideClientToken()
                        tunnelSettingsNote.text = ""
                        render()
                    }
                    true
                }
            }
        }
        tunnelSettingsGroup = column()
        providerGuide = PhoneTunnelProviderGuide(this, style)
        parent.addView(phoneSettingsProviderSection(this, style, tunnelProviderChoice, tunnelSettingsGroup,
            provider = ::selectedTunnelProvider, guide = providerGuide),
            LinearLayout.LayoutParams(-1, -2))

        chatGptId = tunnelEditor(password = true, maxLength = 247, imeAction = EditorInfo.IME_ACTION_NEXT)
        chatGptKey = tunnelEditor(password = true, maxLength = 4096, imeAction = EditorInfo.IME_ACTION_DONE)
        chatGptId.nextFocusForwardId = chatGptKey.id
        chatGptForm = style.joinedInputs(
            getString(R.string.rc_tunnel_chatgpt_id) to chatGptId,
            getString(R.string.rc_tunnel_chatgpt_key) to chatGptKey,
        )
        cloudflareToken = tunnelEditor(password = true, maxLength = 8192, imeAction = EditorInfo.IME_ACTION_DONE)
        cloudflareFields = CloudflareSettingsFields(this, style, cloudflareToken,
            ::toggleClientTokenReveal, ::copyClientToken, ::stageClientToken)
        cloudflareForm = cloudflareFields.view
        tunnelSettingsGroup.addView(chatGptForm, LinearLayout.LayoutParams(-1, -2))
        tunnelSettingsGroup.addView(cloudflareForm, LinearLayout.LayoutParams(-1, -2))
        tunnelReveal = button(getString(R.string.rc_tunnel_show_values)) {
            if (foreground && hasWindowFocus() && screen == Screen.SETTINGS) {
                setTunnelKeysVisible(!tunnelKeysVisible)
                renderTunnelSettings()
            }
        }
        tunnelSettingsGroup.addView(tunnelReveal)
        tunnelSettingsNote = style.text(secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPaddingRelative(dp(16), dp(8), dp(16), dp(12))
        }
        tunnelSettingsGroup.addView(tunnelSettingsNote, LinearLayout.LayoutParams(-1, -2))
        tunnelInputs().forEach { field ->
            field.doAfterTextChanged {
                if (!bindingTunnelInputs) {
                    onSettingsEdited()
                    updateWindowProtection()
                    renderThemeSettings()
                    renderTunnelSettings()
                }
            }
        }
    }

    private fun tunnelEditor(password: Boolean, maxLength: Int, imeAction: Int) = setupEditor(password).apply {
        filterTouchesWhenObscured = true
        setFreezesText(false)
        filters = arrayOf(InputFilter.LengthFilter(maxLength + 1))
        imeOptions = imeAction or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
    }

    private fun tunnelInputs(provider: TunnelProvider? = null) = when (provider) {
        TunnelProvider.CHATGPT -> listOf(chatGptId, chatGptKey)
        TunnelProvider.CLOUDFLARE -> listOf(cloudflareToken)
        null -> listOf(chatGptId, chatGptKey, cloudflareToken)
    }

    private fun hasTunnelEdits(provider: TunnelProvider): Boolean =
        savedTunnelInputs?.getValue(provider)?.let { saved ->
            tunnelInputsChanged(saved, tunnelInputs(provider).map { it.text })
        } ?: false

    private fun restoreTunnelInputs(provider: TunnelProvider) {
        val values = savedTunnelInputs?.getValue(provider)
        bindingTunnelInputs = true
        try {
            tunnelInputs(provider).forEachIndexed { index, editor ->
                val value = values?.get(index).orEmpty()
                if (!value.contentEquals(editor.text)) editor.setText(value)
                editor.setSelection(0)
            }
        } finally {
            bindingTunnelInputs = false
        }
    }

    private fun clearTunnelInputs() {
        tunnelReadRevision++
        setTunnelKeysVisible(false)
        savedTunnelInputs = null
        savedClientToken = null
        retainedSettings = null
        clientTokenDraft.discard()
        hideClientToken()
        tunnelDraft.discard()
        tunnelSettingsNote.text = ""
    }

    private fun readTunnelInputs() {
        val revision = ++tunnelReadRevision
        val app = applicationContext
        worker.execute {
            val values = runCatching {
                val store = TunnelConfigStore(app)
                val chatGpt = store.chatGptForExport()
                mapOf(
                    TunnelProvider.CHATGPT to listOf(chatGpt?.tunnelId.orEmpty(), chatGpt?.apiKey.orEmpty()),
                    TunnelProvider.CLOUDFLARE to listOf(store.cloudflareTokenForExport().orEmpty()),
                )
            }.getOrNull()
            val client = controllerStore.readLocalClientCredential()
            handler.post {
                if (isDestroyed || !foreground || screen != Screen.SETTINGS || revision != tunnelReadRevision) return@post
                savedClientToken = client
                savedTunnelInputs = values
                if (values == null) tunnelSettingsNote.setText(R.string.rc_tunnel_read_failed)
                else {
                    TunnelProvider.entries.forEach(::restoreTunnelInputs)
                    val retained = retainedSettings
                    retainedSettings = null
                    retained?.provider?.let { tunnelDraft.select(it, PhoneTunnel.provider(this)) }
                    bindingTunnelInputs = true
                    try {
                        retained?.credentials?.forEach { (provider, fields) ->
                            tunnelInputs(provider).zip(fields).forEach { (field, text) -> field.setText(text) }
                        }
                    } finally { bindingTunnelInputs = false }
                }
                render()
            }
        }
    }

    private fun setTunnelKeysVisible(visible: Boolean) {
        if (visible == tunnelKeysVisible) return
        if (visible) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        tunnelKeysVisible = visible
        tunnelInputs().forEach { editor ->
            val start = editor.selectionStart.coerceAtLeast(0)
            val end = editor.selectionEnd.coerceAtLeast(0)
            editor.transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance()
            editor.setSelection(start, end)
        }
        updateWindowProtection()
    }

    private fun hasTunnelInput() = tunnelDraft.containsCredentials()

    private fun hasSettingsDraft() = tunnelDraft.isDirty() || themeDraft.isDirty || providerSettings.hasDraft ||
        clientTokenDraft.rotation != null || browserDraft.isDirty || requestDraft.isDirty

    private fun settingsApplyAvailable() = hasSettingsDraft() && screen == Screen.SETTINGS &&
        !savingTunnelConfig && !exports.busy && !providerSettings.busy &&
        (!tunnelDraft.isDirty() || tunnelSettingsAvailable()) &&
        (!themeDraft.isDirty || themeSettingsAvailable()) &&
        (!providerSettings.hasDraft || providerSettingsAvailable()) &&
        (browserDraft.selected?.let(::canApplyBrowserPreferences) ?: true) &&
        (clientTokenDraft.rotation == null || (preparedToken == null && canRotateLocalClientToken(this)))

    private fun canApplyBrowserPreferences(value: PhoneBrowserPreferences): Boolean {
        val selected = value.packageName ?: return false
        return selected == BrowserBackend.BUILT_IN || selected == savedBrowserBackend() ||
            (installedCdpAccessAvailable(this) &&
                BrowserBackend.chromiumCandidates(this).any { it.packageName == selected })
    }

    private fun canApplyTunnelDraft() = foreground && hasWindowFocus() && settingsApplyAvailable()

    private fun onSettingsEdited() {
        settingsBackConfirmation.reset()
        removeSettingsHint()
        if (getString(R.string.rc_settings_back_hint).contentEquals(status.text)) status.text = ""
    }

    private fun removeSettingsHint() {
        handler.removeCallbacks(clearSettingsHint)
        settingsHintAnimator?.cancel()
        settingsHintAnimator = null
        settingsHintOverlays.forEach { (view, tint) -> view.overlay.remove(tint) }
        settingsHintOverlays.clear()
    }

    private fun flashSettingsActions() {
        removeSettingsHint()
        listOf<View>(undoSettings, applySettings).forEach { action ->
            val visual = if (action is NativeTopBarAction) action.visual else action
            val tint = GradientDrawable().apply {
                setColor(style.colors.ink)
                cornerRadius = NativeToolbarActionStyle.Default.radiusDp * resources.displayMetrics.density
                alpha = 46
                setBounds(0, 0, visual.width, visual.height)
            }
            settingsHintOverlays[visual] = tint
            visual.overlay.add(tint)
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            handler.postDelayed(clearSettingsHint, 600L)
        } else {
            settingsHintAnimator = ValueAnimator.ofInt(46, 0).apply {
                duration = 600L
                addUpdateListener { progress ->
                    settingsHintOverlays.values.forEach { it.alpha = progress.animatedValue as Int }
                }
                start()
            }
        }
    }

    private fun dismissTunnelKeyboard() {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(tunnelSettingsGroup.windowToken, 0)
        tunnelInputs().forEach(View::clearFocus)
    }

    private fun resetTunnelDraft() {
        if (!foreground || !hasWindowFocus() || savingTunnelConfig || !hasSettingsDraft()) return
        onSettingsEdited()
        dismissTunnelKeyboard()
        setTunnelKeysVisible(false)
        retainedSettings = null
        tunnelDraft.discard()
        themeDraft.discard()
        browserDraft.discard()
        requestDraft.discard()
        providerSettings.discardDraft()
        clientTokenDraft.discard()
        hideClientToken()
        tunnelSettingsNote.text = ""
        if (activityTheme != PhoneTheme.mode(this)) recreate() else render()
    }

    private fun applyTunnelSettings() {
        if (!canApplyTunnelDraft()) return
        val provider = selectedTunnelProvider().takeIf { tunnelDraft.hasProviderChange }
        val theme = themeDraft.selected
        val browserPreferences = browserDraft.selected
        val requests = requestDraft.selected
        val rotation = clientTokenDraft.rotation
        val edited = TunnelProvider.entries.filter(::hasTunnelEdits).associateWith { kind ->
            tunnelInputs(kind).map { it.text.toString().trim() }
        }
        val chatGpt = edited[TunnelProvider.CHATGPT]?.let { (id, key) ->
            ChatGptTunnelConfig.fromFields(id, key, null) ?: run {
                tunnelSettingsNote.setText(R.string.rc_tunnel_chatgpt_invalid)
                render()
                return
            }
        }
        val cloudflare = edited[TunnelProvider.CLOUDFLARE]?.single()
        if (cloudflare != null && !TunnelConfigStore.validCloudflareToken(cloudflare)) {
            tunnelSettingsNote.setText(R.string.rc_tunnel_cloudflare_empty)
            render()
            return
        }
        onSettingsEdited()
        dismissTunnelKeyboard()
        tunnelSettingsNote.text = ""
        setTunnelKeysVisible(false)
        hideClientToken()
        savingTunnelConfig = true
        status.setText(R.string.rc_tunnel_applying)
        providerSettings.verifyDraft { integrations ->
            if (integrations == null) {
                savingTunnelConfig = false
                status.setText(R.string.rc_settings_integration_apply_failed)
                render()
                return@verifyDraft
            }
            if (rotation != null && (preparedToken != null || exports.busy)) {
                savingTunnelConfig = false
                status.setText(R.string.rc_tunnel_apply_failed)
                render()
                return@verifyDraft
            }
            val inFlight = inFlightSettingsApply
            if (inFlight != null) {
                observeSettingsApply(inFlight)
                return@verifyDraft
            }
            val operation = SettingsApplyOperation()
            inFlightSettingsApply = operation
            observeSettingsApply(operation)
            val app = applicationContext
            val resultHandler = handler
            worker.execute {
                val saved = runCatching {
                    if (provider != null || edited.isNotEmpty()) {
                        check(PhoneSession.current == null && !CrossAppSessionService.ownsSession &&
                            BridgeAvailabilityService.profileId(app) == null && PhoneTunnel.state == PhoneTunnel.State.STOPPED)
                    }
                    if (rotation != null) check(canRotateLocalClientToken(app))
                    browserPreferences?.packageName?.takeIf {
                        it.isNotEmpty() && it != phoneBrowserSelection(app).packageName
                    }?.let { selected ->
                        check(installedCdpAccessGrantedNow(app))
                        check(BrowserBackend.chromiumCandidates(app).any { it.packageName == selected })
                    }
                    if (provider != null || theme != null || edited.isNotEmpty() || integrations.isNotEmpty() ||
                        rotation != null || browserPreferences != null || requests != null) {
                        persistPhoneSettings(app, theme, provider, chatGpt, cloudflare, integrations, rotation, browserPreferences, requests)
                    }
                }.isSuccess
                resultHandler.post {
                    if (inFlightSettingsApply === operation) inFlightSettingsApply = null
                    if (saved && browserPreferences != null) PhoneSession.current?.refreshBrowserBackend()
                    if (saved && rotation != null) {
                        clientTokenGeneration++
                        ControlExports.takeImportedPreparedBearer()
                        controllerStoreRevision++
                    }
                    operation.finish(saved)
                }
            }
        }
        render()
    }

    private fun observeSettingsApply(operation: SettingsApplyOperation) {
        settingsApplyOperation = operation
        savingTunnelConfig = true
        if (!foreground) return
        operation.attach(this) { saved ->
            if (isDestroyed || settingsApplyOperation !== operation) return@attach
            settingsApplyOperation = null
            savingTunnelConfig = false
            if (saved) {
                if (getString(R.string.rc_tunnel_applying).contentEquals(status.text)) status.text = ""
                cdp.refreshBackend()
                showScreen(Screen.HOME)
                if (!controllerMetadataReady) readController()
                applyCommittedAppearance()
            } else {
                status.setText(R.string.rc_tunnel_apply_failed)
                if (savedTunnelInputs == null) readTunnelInputs()
                render()
            }
        }
    }

    private fun applyCommittedAppearance() {
        if (activityTheme == PhoneTheme.mode(this)) return
        pairing?.let { session ->
            session.beginAppearanceRecreation(sessionPresentation)?.let { token ->
                appearanceSession = RetainedAppearanceSession(session, token)
            }
        }
        recreate()
    }

    private fun restoreAppearanceSession(): Boolean {
        if (pairing != null) return false
        val retained = lastNonConfigurationInstance as? RetainedAppearanceSession ?: return false
        if (!retained.session.finishAppearanceRecreation(retained.token, sessionPresentation)) return false
        pairing = retained.session
        showReconnectNotice = false
        return true
    }

    private fun renderSettingsActions() {
        val inSettings = screen == Screen.SETTINGS
        val pending = hasSettingsDraft() || savingTunnelConfig
        val undoAvailable = inSettings && pending && !savingTunnelConfig
        headerBack.visibility = if (inSettings && !pending) View.VISIBLE else View.GONE
        undoSettings.visibility = if (inSettings && pending) View.VISIBLE else View.GONE
        applySettings.visibility = if (inSettings) View.VISIBLE else View.GONE
        style.bindToolbarIcon(undoSettings, undoAvailable, ::resetTunnelDraft)
        style.bindToolbarIcon(applySettings, settingsApplyAvailable(), ::applyTunnelSettings)
    }

    private fun renderTunnelSettings() {
        val provider = selectedTunnelProvider()
        providerGuide.view.visibility = if (firstConnectionSetup) View.VISIBLE else View.GONE
        if (firstConnectionSetup) providerGuide.bind(provider)
        val available = tunnelSettingsAvailable()
        val canEdit = canEditTunnelSettings()
        tunnelProviderChoice.isEnabled = available
        val choices = if (available) tunnelChoices else tunnelChoices.map { it.copy(enabled = false) }
        tunnelProviderChoice.bind(choices, provider.name, style.settingsSelectionPalette)
        chatGptForm.visibility = if (provider == TunnelProvider.CHATGPT) View.VISIBLE else View.GONE
        cloudflareForm.visibility = if (provider == TunnelProvider.CLOUDFLARE) View.VISIBLE else View.GONE
        tunnelInputs().forEach { it.isEnabled = canEdit }
        tunnelReveal.visibility = if (tunnelInputs(provider).any { it.text.isNotEmpty() }) View.VISIBLE else View.GONE
        tunnelReveal.label.setText(getString(when (provider) {
            TunnelProvider.CHATGPT -> if (tunnelKeysVisible) R.string.rc_tunnel_hide_values else R.string.rc_tunnel_show_values
            TunnelProvider.CLOUDFLARE -> if (tunnelKeysVisible) R.string.rc_cloudflare_connector_hide else R.string.rc_cloudflare_connector_show
        }))
        style.bindButton(tunnelReveal, foreground && hasWindowFocus() && !savingTunnelConfig)
        renderClientToken()
        val showingRotation = clientTokenDraft.rotation != null
        if (showingRotation && tunnelSettingsNote.text.isEmpty()) tunnelSettingsNote.setText(R.string.rc_client_token_pending)
        if (!showingRotation && getString(R.string.rc_client_token_pending).contentEquals(tunnelSettingsNote.text)) {
            tunnelSettingsNote.text = ""
        }
        tunnelSettingsNote.visibility = if (tunnelSettingsNote.text.isEmpty()) View.GONE else View.VISIBLE
        renderSettingsActions()
    }

    private fun ensureTunnelConfigured(use: () -> Unit) {
        val admission = AtomicBoolean(true)
        val app = applicationContext
        val provider = PhoneTunnel.provider(app)
        controllerStart = admission
        render()
        worker.execute {
            val configured = PhoneTunnel.hasConfiguration(app, provider)
            handler.post {
                if (controllerStart !== admission) return@post
                controllerStart = null
                if (!admission.get() || !canStartController() || provider != PhoneTunnel.provider(app)) {
                    render()
                    return@post
                }
                if (configured) use()
                else {
                    tunnelSettingsNote.setText(if (provider == TunnelProvider.CHATGPT) R.string.rc_tunnel_setup_chatgpt else R.string.rc_tunnel_setup_cloudflare)
                    showScreen(Screen.SETTINGS)
                    tunnelProviderChoice.doOnLayout { choice ->
                        if (screen == Screen.SETTINGS) choice.requestRectangleOnScreen(Rect(0, 0, 1, choice.height), true)
                    }
                }
            }
        }
    }

    private fun showAbout() {
        if (!foreground || !hasWindowFocus() || isFinishing || isDestroyed || screen != Screen.HOME ||
            !appIcon.isAttachedToWindow || aboutDialog != null
        ) return
        val returnFocus = if (appIcon.createAccessibilityNodeInfo()?.isAccessibilityFocused == true) {
            AboutFocus.ACCESSIBILITY
        } else AboutFocus.INPUT
        lateinit var opened: PhoneAboutDialog
        runCatching {
            opened = PhoneAboutDialog(
                appIcon,
                onUserDismiss = {
                    if (aboutDialog === opened) {
                        closeAbout(pendingAboutFocus.takeIf { foreground && !isFinishing && !isDestroyed })
                    }
                },
                onWindowDismissed = { if (aboutDialog === opened) closeAbout() },
            )
            aboutDialog = opened
            pendingAboutFocus = returnFocus
            opened.show()
        }.onFailure {
            closeAbout()
            status.setText(R.string.rc_about_unavailable)
            render()
        }
    }

    private fun closeAbout(returnFocus: AboutFocus? = null) {
        val current = aboutDialog
        aboutDialog = null
        pendingAboutFocus = returnFocus
        current?.close()
        restoreAboutLogoFocus()
    }

    private fun restoreAboutLogoFocus() {
        val focus = pendingAboutFocus ?: return
        if (!foreground || !hasWindowFocus() || screen != Screen.HOME || aboutDialog != null ||
            !appIcon.isAttachedToWindow || !appIcon.isShown || !appIcon.isEnabled
        ) return
        pendingAboutFocus = null
        when (focus) {
            AboutFocus.INPUT -> appIcon.requestFocus()
            AboutFocus.ACCESSIBILITY -> appIcon.performAccessibilityAction(
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null,
            )
        }
    }

    private fun permissionSettingsAvailable() = !isFinishing && !isDestroyed && !requestingNotifications &&
        (screen == Screen.ONBOARDING || (screen == Screen.SETTINGS && !exports.busy && !savingTunnelConfig))

    private fun canOpenPermissions() = foreground && hasWindowFocus() && permissionSettingsAvailable()

    private fun renderPermissions() {
        val notifications = BridgeAvailabilityService.canNotify(this)
        val accessibility = crossAppPermissionGranted() == true
        val batteryExempt = batteryOptimization.exempt()
        permissionRows.bind(notifications, accessibility, batteryExempt, permissionSettingsAvailable())
        onboarding.bind(notifications, accessibility, batteryExempt, canOpenPermissions(), !requestingNotifications)
    }

    private fun finishOnboarding() {
        if (!foreground || !hasWindowFocus() || requestingNotifications || screen != Screen.ONBOARDING) return
        showScreen(Screen.SETTINGS)
    }

    private fun requestFirstRunNotifications() {
        val ready = screen == Screen.ONBOARDING && Build.VERSION.SDK_INT >= 33 && canOpenPermissions() &&
            PhoneSession.current == null && !CrossAppSessionService.ownsSession && !BridgeAvailabilityService.restoringSession()
        val firstRequest = takeInitialNotificationPrompt(ready, BridgeAvailabilityService.canNotify(this)) {
            BridgeAvailabilityService.takeNotificationPermissionRequest(this)
        }
        if (firstRequest) requestNotifications()
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        requestingNotifications = true
        render()
        runCatching { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), BACKGROUND_NOTIFICATION_REQUEST) }
            .onFailure {
                requestingNotifications = false
                if (screen == Screen.ONBOARDING) onboarding.showUnavailable()
                else status.setText(R.string.rc_cross_app_prerequisite_unavailable)
                render()
            }
    }

    private fun openNotificationPermission() {
        if (!canOpenPermissions()) return
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ||
                BridgeAvailabilityService.takeNotificationPermissionRequest(this))) {
            requestNotifications()
        } else openPermissionSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun openAccessibilityPermission() {
        if (!canOpenPermissions()) return
        val launch = { launchPermissionSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        val running = pairing
        val opened = if (running == null) launch() else running.launchAppControlSettings(sessionPresentation, launch)
        if (!opened) showPermissionSettingsUnavailable()
    }

    private fun openBatteryOptimizationPermission() {
        if (canOpenPermissions() && !batteryOptimization.open()) showPermissionSettingsUnavailable()
    }

    private fun openPermissionSettings(intent: Intent) {
        if (!launchPermissionSettings(intent)) showPermissionSettingsUnavailable()
    }

    private fun launchPermissionSettings(intent: Intent): Boolean {
        visitingPermissionSettings = true
        return runCatching { startActivity(intent) }.isSuccess.also {
            if (!it) visitingPermissionSettings = false
        }
    }

    private fun showPermissionSettingsUnavailable() {
        if (screen == Screen.ONBOARDING) onboarding.showUnavailable()
        else {
            status.setText(R.string.rc_cross_app_prerequisite_unavailable)
            render()
        }
    }

    private data class CommandCountViews(
        val row: LinearLayout,
        val label: NativeText,
        val value: NativeText,
    ) {
        fun lineHeight(): Int = maxOf(
            label.lineHeight, value.lineHeight,
            label.paint.fontMetricsInt.let { it.bottom - it.top },
            value.paint.fontMetricsInt.let { it.bottom - it.top },
        )
    }

    private fun commandCount(labelResource: Int): CommandCountViews {
        val label = style.text(getString(labelResource) + ":", secondary = true).apply {
            gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val value = style.text(secondary = true).apply {
            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            setSingleLine(true)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val row = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            // Measure the count first; only the label may yield space on narrow screens.
            addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            addView(value, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) })
        }
        return CommandCountViews(row, label, value)
    }

    private fun bindCommandTranscript(entries: PhoneCommandSnapshot) {
        commandTranscript.bind(entries)
        val counts = entries.pendingCount to entries.completedCount
        if (counts == lastCommandCounts) return
        lastCommandCounts = counts
        fun bind(views: CommandCountViews, count: Long, label: Int) {
            val text = compactCommandCount.format(count)
            if (!text.contentEquals(views.value.text)) views.value.text = text
            views.row.contentDescription = getString(label) + ": " + exactCommandCount.format(count)
        }
        bind(pendingCommands, entries.pendingCount, R.string.rc_target_pending)
        bind(completedCommands, entries.completedCount, R.string.rc_command_succeeded)
    }

    private fun renderCommandCounts(shown: Boolean) {
        commandCounts.visibility = if (shown) View.VISIBLE else View.GONE
        // The shared centered bar sizes its height from the title slot.
        // Reserve both label lines there so large system fonts stay within the bar.
        header.titleView.minimumHeight = if (shown)
            pendingCommands.lineHeight() + completedCommands.lineHeight() + dp(4) else 0
    }

    private fun render() {
        val appControlOwned = CrossAppSessionService.ownsSession
        val running = pairing != null || appControlOwned || BridgeAvailabilityService.restoringSession()
        val openingController = controllerStart != null || requestingNotifications || controllerChanging ||
            !controllerMetadataReady || savingTunnelConfig || exports.busy
        fun visible(value: Boolean) = if (value) View.VISIBLE else View.GONE
        val browserAvailable = builtInBrowserAvailable()
        if (!browserAvailable) {
            hideTabUndo()
            closeBrowser()
        }
        updateRouteBack()
        val inBrowser = screen == Screen.BROWSER && browser != null
        val inSettings = screen == Screen.SETTINGS
        val inOnboarding = screen == Screen.ONBOARDING
        val inHome = screen == Screen.HOME
        val showTranscript = inHome && running
        val canEdit = !running && !openingController
        header.visibility = visible(!inBrowser && !inOnboarding)
        headerTitle.visibility = visible(inSettings)
        headerTitle.setText(if (firstConnectionSetup) R.string.rc_onboarding_connection_title else R.string.rc_settings_title)
        appIcon.visibility = visible(!inSettings)
        settingsButton.visibility = visible(!inSettings)
        browserButton.visibility = visible(!inSettings && browserAvailable && !ControlExports.browserBusy)
        onboarding.visibility = visible(inOnboarding)
        browserHost.visibility = visible(inBrowser)
        val browserPrompt = inBrowser && debugConfirmation
        controlsScroll.visibility = visible((!inBrowser && !inOnboarding && !showTranscript) || browserPrompt)
        commandTranscript.setShown(showTranscript)
        renderCommandCounts(showTranscript)
        if (controlsScroll.limited != browserPrompt) {
            controlsScroll.limited = browserPrompt
            controlsScroll.layoutParams = FrameLayout.LayoutParams(-1, if (browserPrompt) -2 else -1)
            controlsScroll.setBackgroundColor(if (browserPrompt) style.componentPalette.surface else android.graphics.Color.TRANSPARENT)
            controlsScroll.isClickable = browserPrompt
        }
        setup.visibility = visible(inHome && !showTranscript)
        startButton.visibility = visible(inHome)
        settingsPanel.visibility = visible(inSettings)
        accessSettingsSection.visibility = visible(!firstConnectionSetup)
        normalSettingsSections.visibility = visible(!firstConnectionSetup)
        requestSettingsSection.visibility = visible(!firstConnectionSetup)
        skipConnectionSetup.visibility = visible(firstConnectionSetup)
        renderBrowserAndRequestSettings()
        renderThemeSettings()
        renderTunnelSettings()
        providerSettings.render()
        exports.renderSettings()
        renderStatus(inHome || inSettings)
        fields.visibility = visible(externalBridge && !running)
        renderPermissions()

        val shizuku = execution.shizukuAccess()
        val capabilities = availability(shizuku)
        val activeTargets = capabilities.sessionTargets(allowed, rootShellOptIn, selectedShizukuUid)
        val display = displayPhoneTargets(
            PhoneTargetSelection(activeTargets, shizuku.uid.takeIf { capabilities.canOfferShizukuCommands }),
            pairing?.let { PhoneTargetSelection(it.targets, it.admittedShizukuUid) }
                ?: PhoneTargetSelection(emptySet(), null).takeIf { appControlOwned },
            BridgeAvailabilityService.approvedTargetSelection().takeIf { running },
        )
        val shizukuTitle = getString(when (display.shizukuUid) {
            ROOT_UID -> R.string.rc_shizuku_mode_root
            ANDROID_SHELL_UID -> R.string.rc_shizuku_mode_shell
            else -> R.string.rc_shizuku_mode_unspecified
        })
        val rootAvailable = execution.rootState() != "unavailable"
        rootShellChoice.visibility = visible(rootAvailable || rootShellOptIn || "root" in display.checked)
        bindTargetChoice("root", rootShellChoice, getString(R.string.rc_main_root), display, canEdit && !verifyingRoot && rootAvailable)
        for ((key, choice) in targetChoices) {
            val offered = when (key) {
                "termux" -> capabilities.termuxInstallation.installed && !verifyingTermux
                "shizuku" -> !requestingShizuku && capabilities.canOfferShizukuCommands
                else -> true
            }
            val title = if (key == "shizuku") shizukuTitle else targets.getValue(key)
            bindTargetChoice(key, choice, title, display, canEdit && offered)
        }
        val canStart = activeTargets.isNotEmpty() &&
            PhoneSession.current == null && !openingController && !targetVerificationPending
        val sessionLabel = when {
            running -> R.string.rc_home_stop
            openingController || targetVerificationPending -> R.string.rc_home_preparing
            else -> R.string.rc_home_start
        }
        style.bindButton(startButton, running || canStart, primary = true, label = getString(sessionLabel))
        rememberControllerChoice.visibility = visible(!running && externalBridge)
        style.bindToggle(rememberControllerChoice, rememberController, canEdit)
        val shizukuHelp = when {
            shizuku.state in setOf("granted", "permission_required", "denied") && !isShizukuBrokerUid(shizuku.uid) -> R.string.rc_shizuku_uid_unverified
            shizuku.state == "stopped" -> R.string.rc_shizuku_start_service
            shizuku.state == "unsupported" -> R.string.rc_shizuku_update_service
            shizuku.state == "denied" && shizuku.needsPermissionSettings -> R.string.rc_shizuku_access_help
            shizuku.commandUid != null && "shizuku" in allowed && "shizuku" !in activeTargets -> R.string.rc_shizuku_enable_current_mode
            else -> null
        }
        val accessNote = when {
            verifyingRoot -> getString(R.string.rc_main_checking_root_grant)
            rootShellOptIn && !capabilities.canUse("root") -> getString(R.string.rc_main_root_verify_saved)
            else -> shizukuHelp?.let(::getString).orEmpty()
        }
        shizukuNote.text = accessNote
        shizukuNote.visibility = visible(!running && accessNote.isNotEmpty())
        val termuxSelected = "termux" in allowed && capabilities.canUse("termux")
        val termuxPermitted = termuxSelected && TermuxWorkspace.permitted(this)
        if (termuxPermitted) termuxPermissionNotice = null
        val canRequestTermux = termuxPermissionNotice != TermuxPermissionNotice.DENIED ||
            shouldShowRequestPermissionRationale(TermuxWorkspace.permission)
        val termuxHelp = if (canEdit) when (capabilities.termuxInstallation) {
            TermuxInstallation.NOT_FOUND -> R.string.rc_termux_install
            TermuxInstallation.DISABLED -> R.string.rc_termux_enable
            TermuxInstallation.NO_LAUNCH_ACTIVITY -> null
            TermuxInstallation.READY -> R.string.rc_termux_permission_settings.takeIf { !termuxPermitted && !canRequestTermux }
        } else null
        termuxNote.text = termuxHelp?.let(::getString).orEmpty()
        termuxNote.visibility = visible(termuxHelp != null)

        val debugAvailable = browser?.canEnableCdp == true && "android" in allowed &&
            capabilities.canOfferBrowserDebugging && savedBrowserBackend() == BrowserBackend.BUILT_IN
        if (!debugAvailable) debugConfirmation = false
        browser?.onBrowserDebugging = if (inBrowser && (cdp.isEnabled || debugAvailable)) ::toggleDebugging else null
        debuggingPanel.visibility = visible(inBrowser && debugConfirmation)
        updateWindowProtection()
        renderController()
    }

    private fun bindTargetChoice(key: String, row: NativeToggleRow, title: String, display: PhoneTargetDisplay, enabled: Boolean) {
        val pendingTitle = if (key in display.pending) getString(R.string.rc_target_state, title, getString(R.string.rc_target_pending)) else null
        val label = targetLabels.getValue(key)
        val text = if (display.showsPendingLabel(key)) requireNotNull(pendingTitle) else title
        if (!text.contentEquals(label.text)) label.text = text
        if (row.contentDescription != pendingTitle) row.contentDescription = pendingTitle
        style.bindToggle(row, key in display.checked, enabled)
    }

    private fun updateWindowProtection() {
        if (protectWhilePaused || clientTokenVisible || tunnelKeysVisible ||
            (screen == Screen.SETTINGS && (hasTunnelInput() || (pairing == null && externalBridge)))) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private class ControlsScroll(context: android.content.Context) : ScrollView(context) {
        var limited = false
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = MeasureSpec.getSize(heightMeasureSpec)
            val height = if (limited && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
                MeasureSpec.makeMeasureSpec(available * 2 / 3, MeasureSpec.AT_MOST)
            } else heightMeasureSpec
            super.onMeasure(widthMeasureSpec, height)
        }
    }

    private fun effectiveTargets(): Set<String> = availability().sessionTargets(allowed, rootShellOptIn, selectedShizukuUid)

    private fun renderController() {
        val stored = savedController()
        val detail = when {
            stored?.origin != null -> getString(R.string.rc_controller_saved_bridge, stored.origin) +
                if (externalBridge) "" else "\n${getString(R.string.rc_controller_select_bridge)}"
            stored != null -> getString(R.string.rc_controller_saved, stored.label)
            controllerMetadataReady && controllerRead == RememberedControllerRead.Unavailable -> getString(R.string.rc_controller_unavailable)
            else -> ""
        }
        val notice = if (controllerMessage != 0) getString(controllerMessage) else ""
        controllerNote.text = if (detail.isEmpty() || notice.isEmpty()) detail + notice else "$detail\n$notice"
        controllerNote.visibility = if (controllerNote.text.isNotEmpty()) View.VISIBLE else View.GONE
        val canForget = controllerMetadataReady && (stored != null || controllerRead == RememberedControllerRead.Unavailable ||
            controllerMessage == R.string.rc_controller_forget_failed)
        forgetControllerButton.visibility = if (canForget) View.VISIBLE else View.GONE
        style.bindButton(forgetControllerButton, controllerMessage != R.string.rc_controller_forgetting && !exports.busy)
        val hasContent = controllerContent.children.any { it.visibility == View.VISIBLE }
        controllerSection.visibility = if (externalBridge && hasContent) View.VISIBLE else View.GONE
    }

    private fun chooseRoot(enabled: Boolean) {
        if (!enabled) {
            setRootPreference(false)
            render()
            return
        }
        verifyRoot { setRootPreference(true) }
    }

    private fun setRootPreference(enabled: Boolean) {
        rootShellOptIn = enabled
        selectionPreferences.edit().putBoolean(ROOT_SELECTED, enabled).apply()
        refreshBrowserAccess()
    }

    private fun verifyRoot(onSuccess: () -> Unit) {
        if (verifyingRoot || !foreground || pairing != null || execution.rootState() == "unavailable") return
        verifyingRoot = true
        val pending = getString(R.string.rc_main_checking_root_access)
        status.text = pending
        render()
        execution.verifyRoot rootCheck@ { verification ->
            verifyingRoot = false
            if (isDestroyed || isFinishing) return@rootCheck
            if (verification.identity == RootShell.Identity.VERIFIED) {
                if (pending.contentEquals(status.text)) status.text = ""
                onSuccess()
            } else {
                status.text = verification.displayMessage(this)
            }
            refreshBrowserAccess()
            render()
        }
    }

    private fun start(local: Boolean = !externalBridge) {
        if (!controllerMetadataReady && !controllerChanging) { readController(); render(); return }
        if (!canStartController()) {
            status.text = getString(R.string.rc_main_start_failed)
            render(); return
        }
        if (local) ensureTunnelConfigured { startConfigured(local = true) }
        else startConfigured(local = false)
    }

    private fun startConfigured(local: Boolean) {
        val effective = effectiveTargets()
        if (effective.isEmpty()) { render(); return }
        val profile = controllerForNormalStart(local)
        if (profile != null) {
            loadController({ admitted -> controllerStore.loadForStart(profile, admitted) }) { saved ->
                if (controllerForNormalStart(local) != profile) { render(); return@loadController }
                val refreshed = effectiveTargets()
                if (refreshed.isEmpty()) { render(); return@loadController }
                val address = saved.profile.origin
                if (address == null) startPairing(refreshed, mcp = requireNotNull(McpBearer.supplied(saved.bearer)), backgroundController = saved.profile)
                else startPairing(refreshed, address = address, bridgeBearer = saved.bearer)
            }
        } else if (!local) {
            startPairing(effective, address = origin.text.toString().trim(), bridgeBearer = secret.text.toString().trim(), save = rememberController)
        } else {
            val bearer = preparedToken
            if (bearer != null) {
                rememberController(RememberedControllerKind.ON_DEVICE_MCP, null, bearer.value) { saved ->
                    if (!saved) {
                        status.setText(R.string.rc_controller_save_failed)
                    } else if (preparedToken === bearer) {
                        val profile = savedController(RememberedControllerKind.ON_DEVICE_MCP)
                        if (profile != null && canStartController()) {
                            startPairing(effectiveTargets(), mcp = bearer, backgroundController = profile)
                        } else clearPreparation()
                    }
                }
                render()
            } else if (controllerRead == RememberedControllerRead.Unavailable) {
                status.text = getString(R.string.rc_main_controller_unavailable); render(); return
            } else {
                val label = getString(R.string.rc_controller_local)
                loadController({ admitted -> controllerStore.loadOrCreateNative(label, admitted) { randomToken() } }) { saved ->
                    val mcp = requireNotNull(McpBearer.supplied(saved.bearer))
                    startPairing(effectiveTargets(), mcp = mcp, backgroundController = saved.profile)
                }
            }
        }
    }

    private fun startPairing(effective: Set<String>, mcp: McpBearer? = null, address: String? = null,
        bridgeBearer: String? = null, save: Boolean = false, backgroundController: RememberedControllerProfile? = null) {
        val capabilities = availability()
        val uid = selectedShizukuUid?.takeIf { "shizuku" in effective && capabilities.shizukuCommandUid() == it }
        val activeTargets = effective.filterTo(linkedSetOf(), capabilities::canUse)
        if (uid == null) activeTargets.remove("shizuku")
        if (activeTargets.isEmpty()) {
            status.text = getString(R.string.rc_main_targets_unavailable)
            render()
            return
        }
        val local = mcp != null
        val endpoint = address ?: "http://127.0.0.1:8765"
        val token = if (local) randomToken() else requireNotNull(bridgeBearer)
        val api = try { PhoneTransport(endpoint, token) }
            catch (e: IllegalArgumentException) { status.text = e.localizedMessage; render(); return }
        rememberController = false
        clearPreparation()
        val notificationsMissing = backgroundController != null && !BridgeAvailabilityService.canNotify(this)
        val session = PhoneSession(applicationContext, api, activeTargets, uid, execution, mcp, notificationsMissing)
        check(session.attach(sessionPresentation))
        showReconnectNotice = false
        pairing = session
        secret.text.clear()
        status.text = ""
        if (save) {
            val kind = if (local) RememberedControllerKind.ON_DEVICE_MCP else RememberedControllerKind.EXISTING_BRIDGE_PAIRING
            rememberController(kind, address, mcp?.value ?: token)
        }
        val backgroundAccepted = backgroundController?.let { BridgeAvailabilityService.beginSession(this, it, session) } == true
        if (backgroundAccepted && "root" in session.targets && foreground && hasWindowFocus()) {
            BridgeAvailabilityService.prepareDirectRootForStart(this, session, execution)
        }
        showScreen(Screen.HOME)
        if (local && "android" in session.targets && CrossAppSessionService.setupStatus(this) == null) {
            val transport = session.appControlTransport()
            if (CrossAppSessionService.startFromVisibleRc(this, CrossAppConsent.SESSION, transport, session.stopId)) session.appControl = transport
        }
        val waitForBinding = local && "android" in session.targets && backgroundAccepted &&
            foreground && hasWindowFocus() && !isFinishing && !isDestroyed &&
            CrossAppSessionService.permittedBindingPending(this)
        session.open(endpoint, token, initialDormantAppControl = waitForBinding)
    }

    private val integrationApproval by lazy {
        PhoneIntegrationApproval(this) { foreground && !isFinishing && !isDestroyed }
    }

    private val sessionPresentation = object : PhoneSession.Presentation {
        override val foreground get() = this@PhoneActivity.foreground
        override val focused get() = foreground && hasWindowFocus() && !isFinishing && !isDestroyed
        override val focusGeneration get() = this@PhoneActivity.focusGeneration

        override fun onAppControlReadinessChanged(session: PhoneSession) {
            if (pairing === session) {
                session.refreshVisibleAppControl(this@PhoneActivity, this)
                render()
            }
        }

        override fun screenOff(session: PhoneSession): Boolean {
            if (pairing !== session) return false
            val heldReview = reviewing != null
            reviewing = null
            this@PhoneActivity.focusGeneration++
            browser?.invalidateSharedPage()
            cdp.disable()
            return heldReview
        }

        override fun onStatus(session: PhoneSession, message: String) {
            if (pairing === session) render()
        }

        override fun onIntegrationApprovalChanged(session: PhoneSession) {
            if (pairing === session) integrationApproval.refresh(session)
        }

        override fun canRespondToIntegrationAsAgent(offer: PhoneIntegrationOffer) =
            integrationApproval.canRespondAsAgent(offer)

        override fun respondToIntegrationAsAgent(offer: PhoneIntegrationOffer, accept: Boolean) =
            integrationApproval.respondAsAgent(offer, accept)

        override fun onDetached(session: PhoneSession, message: String) {
            if (pairing !== session) return
            clearSessionPresentation(message)
        }

        override fun dispatch(session: PhoneSession, action: PhoneAction, focus: Long, deadline: Long) {
            dispatchVisibleAction(session, action, focus, deadline)
        }
    }

    private fun attachServiceSession() {
        if (pairing != null || !foreground) return
        val session = BridgeAvailabilityService.currentSession() ?: return
        if (!session.backgroundActive() || !session.attach(sessionPresentation)) return
        showReconnectNotice = false
        pairing = session
        status.text = ""
    }

    private fun renderStatus(visibleScreen: Boolean) {
        val previous = displayedTunnelError
        val current = if (pairing?.mcp == null) null else when (val state = PhoneTunnel.state) {
            PhoneTunnel.State.RETRYING, PhoneTunnel.State.MISSING, PhoneTunnel.State.NOT_CONFIGURED -> state
            else -> null
        }
        if (previous != current) {
            displayedTunnelError = current
            if (current != null) status.text = current.label(this)
            else if (previous?.label(this)?.contentEquals(status.text) == true) status.text = ""
        }
        status.visibility = if (visibleScreen && status.text.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun refreshBackgroundPresentation() {
        attachServiceSession()
        val recoveryMessage = BridgeAvailabilityService.recoveryMessage()
        if (pairing != null) showingBackgroundRecovery = false
        else if (recoveryMessage != null) {
            showingBackgroundRecovery = true
            status.setText(recoveryMessage)
        } else if (showingBackgroundRecovery) {
            showingBackgroundRecovery = false
            status.text = ""
        }
    }

    private fun dispatchVisibleAction(session: PhoneSession, action: PhoneAction, focus: Long, deadline: Long) {
        if (pairing !== session || !session.canUsePresentation(sessionPresentation, action, focus) ||
            SystemClock.elapsedRealtime() >= deadline) {
            session.result(action.id, "cancelled")
            return
        }
        if (action.name.startsWith("cdp_")) {
            reviewing = action
            cdp.execute(action.name, action.argument) { outcome, detail ->
                if (pairing === session && reviewing === action) {
                    reviewing = null
                    session.result(action.id, outcome, content = detail, contentKey = "detail")
                }
            }
            return
        }
        if (action.name == "open_termux") {
            if (!session.backgroundActive()) {
                session.result(action.id, "needs_user", messageResource = R.string.rc_main_termux_background_required)
                return
            }
            val launch = packageManager.getLaunchIntentForPackage("com.termux")
            val opened = launch != null && runCatching { startActivity(launch) }.isSuccess
            session.result(action.id, if (opened) "completed" else "unavailable")
            return
        }
        if (action.name in setOf("browser_links", "browser_follow", "browser_snapshot", "browser_fill", "browser_click", "browser_enter")) {
            dispatchBrowserAction(session, action, focus, deadline)
            return
        }
        session.result(action.id, runCatching { perform(action) }.getOrDefault("failed"))
    }

    private fun dispatchBrowserAction(session: PhoneSession, action: PhoneAction, focus: Long, deadline: Long) {
        val view = visibleBrowser()
        if (view == null) { session.result(action.id, "unavailable"); return }
        reviewing = action
        val admitted = browserActionAdmission(deadline, SystemClock::elapsedRealtime) {
            pairing === session && reviewing === action &&
                session.canUsePresentation(sessionPresentation, action, focus) && visibleBrowser() === view
        }
        val observation = UiActionObservation(deadline, SystemClock::elapsedRealtime, cancelled = "cancelled", unknown = "unknown")
        fun complete(outcome: String, snapshot: JSONObject? = null, contentKey: String = "snapshot", timedOut: Boolean = false) {
            if (pairing !== session || reviewing !== action) return
            val receipt = observation.finish(outcome, timedOut,
                acceptLateResultWithoutInput = outcome != "unavailable" && outcome != "cancelled") ?: return
            reviewing = null
            if (timedOut) view.invalidateSharedPage()
            val message = when {
                receipt.expired -> R.string.rc_main_browser_request_expired
                action.name == "browser_enter" && receipt.outcome == "completed" -> R.string.rc_main_browser_form_attempted
                else -> null
            }
            session.result(action.id, receipt.outcome, content = snapshot, contentKey = contentKey, messageResource = message)
        }
        keepReviewAlive(session, action)
        handler.postDelayed({ complete("cancelled", timedOut = true) },
            (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        view.doOnLayout {
            if (pairing !== session || reviewing !== action) return@doOnLayout
            if (!admitted()) {
                complete("cancelled")
            } else if (action.name == "browser_links") {
                view.requestVisibleSnapshot(admitted) { outcome, snapshot ->
                    complete(outcome, snapshot)
                }
            } else if (action.name == "browser_snapshot") {
                view.requestBrowserControls(admitted) { outcome, snapshot ->
                    complete(outcome, snapshot, "browser_controls")
                }
            } else if (action.name in setOf("browser_fill", "browser_click", "browser_enter")) {
                view.requestBrowserControl(action.name, action.argument, action.text, admitted, observation::tryDispatch) { outcome ->
                    complete(outcome)
                }
            } else view.requestFollowLink(action.argument, admitted) { complete(it) }
        }
    }

    private fun keepReviewAlive(session: PhoneSession, action: PhoneAction) {
        handler.postDelayed({
            if (pairing === session && reviewing === action && foreground) {
                session.keepReviewAlive { if (reviewing === action) keepReviewAlive(session, action) }
            }
        }, 10000L)
    }

    private fun perform(action: PhoneAction): String {
        val done = when (action.name) {
            "show_controls" -> {
                showScreen(Screen.HOME)
                true
            }
            "browser_open" -> !ControlExports.browserBusy && openBrowser()?.navigate(action.argument) == true
            "browser_back" -> visibleBrowser()?.goBack()
            "browser_forward" -> visibleBrowser()?.goForward()
            "browser_reload" -> visibleBrowser()?.reload()
            "browser_scroll" -> visibleBrowser()?.scrollPage(if (action.argument == "up") -1 else 1)
            else -> false
        }
        return if (done == true) "completed" else "unavailable"
    }

    private fun visibleBrowser() = browser?.takeIf { screen == Screen.BROWSER && it.isShown && builtInBrowserAvailable() }

    private fun openBrowser(): PhoneBrowserView? {
        if (!builtInBrowserAvailable()) return null
        ControlExports.markBrowserStarted()
        val view = browser ?: PhoneBrowserView(
            this, style, closedBrowserTab,
            onLastTabClosed = {
                showScreen(Screen.HOME)
                closeBrowser()
            },
            onTabClosed = ::showTabUndo,
            onReopenClosedTab = ::reopenClosedTab,
            dismissTabUndo = ::hideTabUndo,
            onTabCountChanged = ::render,
        ).also {
            browser = it
            it.setBrowserForeground(foreground)
            browserHost.addView(it, FrameLayout.LayoutParams(-1, -1))
        }
        showScreen(Screen.BROWSER)
        return view
    }

    private fun showTabUndo() {
        hideTabUndo()
        if (!foreground || !closedBrowserTab.available) return
        val undo = style.button(getString(R.string.browser_undo_close_tab), action = ::reopenClosedTab).apply {
            filterTouchesWhenObscured = true
        }
        val notice = style.settingsGroup().apply {
            val message = style.text(getString(R.string.browser_tab_closed)).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPaddingRelative(dp(12), dp(4), dp(4), dp(4))
            }
            addRow(LinearLayout(context).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(message, LinearLayout.LayoutParams(0, -2, 1f))
                addView(NativeButtonTouchTarget(undo))
            }, NativeGroupLayout.LayoutParams(-1, -2))
        }
        tabUndoNotice = notice
        tabUndoButton = undo
        screenContent.addView(notice, FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM).apply {
            setMargins(dp(12), 0, dp(12), dp(12) + (browser?.tabUndoBottomInset ?: 0))
        })
        val accessibility = getSystemService(AccessibilityManager::class.java)
        val timeout = if (Build.VERSION.SDK_INT >= 29 && accessibility != null) {
            accessibility.getRecommendedTimeoutMillis(5000,
                AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
        } else 5000
        handler.postDelayed(dismissTabUndo, timeout.toLong())
    }

    private fun hideTabUndo() {
        handler.removeCallbacks(dismissTabUndo)
        tabUndoNotice?.let { screenContent.removeView(it) }
        tabUndoNotice = null
        tabUndoButton?.close()
        tabUndoButton = null
    }

    private fun reopenClosedTab() {
        if (!foreground || !closedBrowserTab.available || ControlExports.browserBusy || !builtInBrowserAvailable() ||
            (screen != Screen.HOME && screen != Screen.BROWSER)) return
        hideTabUndo()
        openBrowser()?.reopenClosedTab()
    }

    private fun closeBrowser() {
        val view = browser ?: return
        debugConfirmation = false
        cdp.disable()
        browser = null
        browserHost.removeView(view)
        view.dispose()
        if (screen == Screen.BROWSER) screen = Screen.HOME
    }

    private fun revoke(message: String) {
        pairing?.stop(message) ?: clearSessionPresentation(message)
    }

    private fun clearSessionPresentation(message: String) {
        val session = pairing
        val pendingReview = reviewing
        pairing = null
        integrationApproval.cancel()
        reviewing = null
        cdp.disable()
        TermuxWorkspace.cancel(this)
        val unobservedBrowserInput = browser?.invalidateSharedPage() == true
        hideClientToken()
        secret.text.clear()
        val recoveryMessage = BridgeAvailabilityService.recoveryMessage()?.takeIf { message.isEmpty() }
        showingBackgroundRecovery = recoveryMessage != null
        if (recoveryMessage != null) status.setText(recoveryMessage) else status.text = message
        render()
        if (session?.active == true && pendingReview != null) {
            session.result(pendingReview.id, if (unobservedBrowserInput) "unknown" else "cancelled")
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::execution.isInitialized) integrationApproval.refresh(pairing)
        if (hasFocus && ::execution.isInitialized && foreground && !isDestroyed) {
            visitingPermissionSettings = false
            if (!controllerMetadataReady && !controllerChanging) readController()
            restoreAppearanceSession()
            attachServiceSession()
            pairing?.appControlReadinessChanged()
            integrationApproval.refresh(pairing)
            providerSettings.refresh()
            render()
            restoreAboutLogoFocus()
            requestFirstRunNotifications()
        }
        if (!hasFocus) {
            pairing?.markAppControlSettingsVisitAway(sessionPresentation)
            if (::tunnelReveal.isInitialized) setTunnelKeysVisible(false)
            focusGeneration++
            cancelControllerStart()
            if (::providerSettings.isInitialized) providerSettings.onWindowFocusLost()
        }
        if (!hasFocus && ::cdp.isInitialized) {
            hideClientToken()
            if (::execution.isInitialized) {
                val session = pairing ?: PhoneSession.current?.takeIf { it.usesExecution(execution) }
                session?.cancelShellWhileForegroundOnly() ?: execution.cancelShell()
            }
            cdp.disable(); debugConfirmation = false; render()
        }
    }

    internal fun requestBrowserPermissions(permissions: Array<String>, onResult: (Set<String>) -> Unit): Boolean {
        if (!foreground || screen != Screen.BROWSER || isFinishing || isDestroyed || browserPermissionResult != null) {
            return false
        }
        browserPermissionResult = onResult
        return runCatching { requestPermissions(permissions, BROWSER_PERMISSION_REQUEST) }.isSuccess.also { started ->
            if (!started) browserPermissionResult = null
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == BROWSER_PERMISSION_REQUEST) {
            val result = browserPermissionResult
            browserPermissionResult = null
            if (!isFinishing && !isDestroyed) {
                val granted = permissions.filterIndexed { index, _ ->
                    grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED
                }.toSet()
                result?.invoke(granted)
            }
            return
        }
        if (requestCode == BACKGROUND_NOTIFICATION_REQUEST) {
            requestingNotifications = false
            if (!isFinishing && !isDestroyed) render()
            return
        }
        if (requestCode != TERMUX_PERMISSION_REQUEST || isFinishing || isDestroyed) return
        if (permissions.isNotEmpty() && permissions.singleOrNull() != TermuxWorkspace.permission) return
        termuxPermissionNotice = when {
            grantResults.isEmpty() -> TermuxPermissionNotice.CANCELLED
            permissions.size != 1 || grantResults.size != 1 -> return
            grantResults[0] == PackageManager.PERMISSION_GRANTED -> null
            grantResults[0] == PackageManager.PERMISSION_DENIED -> TermuxPermissionNotice.DENIED
            else -> return
        }
        if (termuxPermissionNotice == null) checkTermux(requestAccess = false)
        else render()
    }

    @Suppress("DEPRECATION")
    internal fun launchBrowserFilePicker(intent: Intent, onResult: (Int, Intent?) -> Unit): Boolean {
        if (!foreground || screen != Screen.BROWSER || isFinishing || isDestroyed || browserFilePicker != null) return false
        val requestCode = BROWSER_FILE_PICKER_PREFIX or (nextBrowserPickerCode.getAndIncrement() and BROWSER_FILE_PICKER_MASK)
        browserFilePicker = requestCode to onResult
        return runCatching { startActivityForResult(intent, requestCode) }.isSuccess.also { started ->
            if (!started) browserFilePicker = null
        }
    }

    @Deprecated("Uses the platform Activity document picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (browser?.handleDownloadPickerResult(requestCode, resultCode, data) == true) return
        if ((requestCode and BROWSER_FILE_PICKER_MASK.inv()) == BROWSER_FILE_PICKER_PREFIX) {
            val request = browserFilePicker?.takeIf { it.first == requestCode } ?: return
            browserFilePicker = null
            if (!isFinishing && !isDestroyed) request.second(resultCode, data)
            return
        }
        if (integrationApproval.onActivityResult(requestCode, resultCode)) return
        if (providerSettings.onActivityResult(requestCode, resultCode)) return
        exports.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
        super.onResume(); foreground = true; protectWhilePaused = false
        visitingPermissionSettings = false
        exports.onResume()
        if (screen == Screen.SETTINGS && savedTunnelInputs == null && !savingTunnelConfig && !exports.busy) readTunnelInputs()
        providerSettings.refresh()
        val retainedAppearanceSession = restoreAppearanceSession()
        refreshBackgroundPresentation()
        integrationApproval.refresh(pairing)
        if (!retainedAppearanceSession && pairing?.let { !it.staysConnectedWithoutActivity() } == true) {
            showReconnectNotice = true
            revoke(getString(R.string.rc_session_left_foreground))
        }
        pairing?.integrationHostResumed(sessionPresentation)
        pairing?.appControlReadinessChanged()
        browser?.setBrowserForeground(true)
        BridgeAvailabilityService.resume(this)
        refreshShizukuRequest()
        refreshBrowserAccess()
        if (!controllerMetadataReady && !controllerChanging) readController()
        if ("termux" in allowed && !termuxVerified) checkTermux(requestAccess = false)
        if (rootShellOptIn && execution.rootState() == "unverified" && !restoredRootChecked && !BridgeAvailabilityService.restoringSession()) {
            restoredRootChecked = true
            verifyRoot {}
        }
        render()
        requestFirstRunNotifications()
        settingsApplyOperation?.let(::observeSettingsApply)
    }
    override fun onPause() {
        pairing?.markAppControlSettingsVisitAway(sessionPresentation)
        foreground = false
        ++browserAccessGeneration
        hideTabUndo()
        integrationApproval.pause()
        settingsApplyOperation?.detach(this)
        pendingAboutFocus = null
        settingsBackConfirmation.reset()
        removeSettingsHint()
        providerSettings.onPause()
        exports.dismissConfirmation()
        browser?.setBrowserForeground(false)
        cancelControllerStart()
        protectWhilePaused = clientTokenVisible || secret.text.isNotEmpty() || hasTunnelInput() || tunnelKeysVisible
        hideClientToken()
        secret.text.clear()
        setTunnelKeysVisible(false)
        cdp.disable()
        if (pairing?.let { !it.staysConnectedWithoutActivity() } == true) {
            showReconnectNotice = true
            revoke(getString(R.string.rc_session_left_foreground))
        } else render()
        super.onPause()
    }

    override fun onDestroy() {
        ++browserAccessGeneration
        browserPermissionResult = null
        browserFilePicker = null
        closeAbout()
        settingsApplyOperation?.detach(this)
        removeSettingsHint()
        providerSettings.close()
        integrationApproval.close()
        screen = Screen.HOME
        updateRouteBack()
        cancelControllerStart()
        val retainExecution = PhoneSession.current?.retainExecutionAfterDestroy(execution) == true
        pairing?.let { session ->
            val transfersAppearance = isChangingConfigurations && appearanceSession?.let {
                it.session === session && session.ownsAppearanceRecreation(it.token, sessionPresentation)
            } == true
            if (session.backgroundActive() || transfersAppearance) session.detach(sessionPresentation) else session.stop("")
        }
        TermuxWorkspace.cancel(this)
        appControlObserver?.close()
        commandObserver?.close()
        backgroundObserver?.close()
        exports.close()
        themeSelector.close()
        tunnelProviderChoice.close()
        browserChoices.close()
        chromiumPackageChoice.close()
        clearPreparation()
        hideTabUndo()
        closedBrowserTab.clear()
        closeBrowser()
        if (!retainExecution) execution.close()
        super.onDestroy()
    }

    internal companion object {
        private const val BUILT_IN_BROWSER_CHOICE = "built-in"
        private const val CHROMIUM_BROWSER_CHOICE = "chromium"
        const val TERMUX_PERMISSION_REQUEST = 11
        private const val BACKGROUND_NOTIFICATION_REQUEST = 12
        private const val BROWSER_PERMISSION_REQUEST = 13
        private const val BROWSER_FILE_PICKER_PREFIX = 0x2000
        private const val BROWSER_FILE_PICKER_MASK = 0x1fff
        private val nextBrowserPickerCode = AtomicInteger()
        private const val ONBOARDING_COMPLETE = "complete"
        const val TERMUX_PERMISSION_NOTICE = "rc.setup.termuxPermissionNotice"
        const val SELECTED_TARGETS = "rc.setup.selectedTargets"
        private const val SELECTED_SHIZUKU_UID = "rc.setup.selectedShizukuUid"
        const val SETTINGS_OPEN = "rc.settingsOpen"
        const val ROOT_SELECTED = "rc.rootSelected"
        const val RECONNECT_AFTER_FOREGROUND_SESSION = "rc.foregroundSession.showReconnectNotice"
        @Volatile var controllerStoreRevision = 0L
        private var inFlightSettingsApply: SettingsApplyOperation? = null
        private var clientTokenGeneration = 0L
        val worker = Executors.newSingleThreadExecutor()
        val random = SecureRandom()
        fun randomToken(bytes: Int = 32) = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
