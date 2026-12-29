package dev.aicore.app.phone

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.content.ContextCompat
import app.smallthingz.injector.PermissionsActivity
import dev.aicore.app.phone.browser.BrowserAppsActivity
import dev.aicore.app.phone.browser.InstalledWebAppActivity
import dev.aicore.app.phone.browser.browserLink
import dev.aicore.app.phone.browser.BrowserIncomingLink
import dev.aicore.app.phone.browser.BrowserExternalReturnMode
import dev.aicore.app.phone.browser.retainedBrowserIntent
import dev.aicore.app.phone.browser.chooseDefaultBrowser
import dev.aicore.app.phone.browser.chooseBrowserCredentials
import dev.aicore.app.phone.browser.BrowserContentSettings
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownGroup
import smallthingz.ui.common.DropdownDismissPolicy
import smallthingz.ui.common.DropdownSelectionPolicy
import smallthingz.ui.common.DropdownField
import dev.aicore.app.phone.browser.BrowserFilters
import dev.aicore.app.phone.browser.BrowserSearchEngine
import dev.aicore.app.phone.browser.searchOptions
import dev.aicore.app.phone.browser.BrowserUserscripts
import dev.aicore.app.phone.browser.ClosedBrowserTab
import dev.aicore.app.phone.browser.browserTabUndoDeadline
import dev.aicore.app.phone.browser.browserTabUndoRemaining
import dev.aicore.app.phone.browser.PhoneBrowserView
import dev.aicore.app.phone.browser.browserActionAdmission
import dev.aicore.app.R
import dev.aicore.app.phone.browser.BrowserBackend
import dev.aicore.app.phone.browser.cdp.OwnedCdpSession
import dev.aicore.app.phone.crossapp.CrossAppConsent
import dev.aicore.app.phone.crossapp.CrossAppSessionService
import dev.aicore.app.phone.crossapp.crossAppPermissionGranted
import smallthingz.ui.components.*
import smallthingz.ui.common.CredentialActionState
import smallthingz.ui.common.CredentialActionTarget
import smallthingz.ui.common.CredentialFieldAction
import smallthingz.ui.common.CredentialFieldGroup
import smallthingz.ui.common.CredentialFieldState
import smallthingz.ui.common.SegmentOption
import smallthingz.ui.reverb.ReverbControlAccessPage
import smallthingz.ui.reverb.ReverbControlAccessSettings
import smallthingz.ui.reverb.ReverbControlScreenFrame
import smallthingz.ui.reverb.ReverbBrowserChromeControlsScroll
import smallthingz.ui.reverb.ReverbBrowserChromeUndoNotice
import smallthingz.ui.reverb.ReverbControlScreenSections
import smallthingz.ui.reverb.ReverbDesign
import smallthingz.ui.reverb.ReverbEnvironment
import smallthingz.ui.reverb.ReverbHeaderAction
import smallthingz.ui.reverb.ReverbConfirmationSheet
import smallthingz.ui.reverb.ReverbBrowserPanelSettingRow
import smallthingz.ui.reverb.ReverbSettingsTopBar
import smallthingz.ui.reverb.ReverbTheme
import smallthingz.ui.reverb.onboarding.OnboardingFooterPresentation
import smallthingz.ui.reverb.onboarding.ReverbOnboardingScreenHost
import smallthingz.ui.reverb.settings.ReverbLabeledSegmentedSelector
import smallthingz.ui.reverb.settings.ReverbSelectorHelp
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.lang.ref.WeakReference
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** All action execution and all changes to the visible pairing are confined to the main thread. */
open class PhoneActivity : Activity() {
    private enum class Screen { ONBOARDING, HOME, SETTINGS, INTEGRATIONS, BROWSER }
    private enum class TermuxPermissionNotice { DENIED, CANCELLED }
    private data class SettingsBackKey(val destination: Screen, val saving: Boolean, val hasDraft: Boolean,
                                       val guardRevision: Long)
    private data class BrowserDisclosureBackKey(val target: PhoneBackTarget)

    private val handler = Handler(Looper.getMainLooper())
    private var pairing: PhoneSession? = null
    private val integrationArrival = IntegrationReviewArrival<PhoneSession, PhoneIntegrationOffer>()
    private class RetainedReviewArrival(
        val arrival: IntegrationReviewArrival<PhoneSession, PhoneIntegrationOffer>,
        val presentation: Any?,
    )
    private var reviewing: PhoneAction? = null
    @Volatile private var foreground = false
    private var uiStopped = false
    private var focusGeneration = 0L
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
    private var incomingAppearanceSession: RetainedAppearanceSession? = null
    private var showReconnectNotice = false
    private var browser: PhoneBrowserView? = null
    private val closedBrowserTab = ClosedBrowserTab<Bundle>()
    private var tabUndoNotice: ReverbBrowserChromeUndoNotice? = null
    private var tabUndoDeadlineElapsed: Long? = null
    // onPause always retires physical presentation; only the framework's
    // actual non-configuration transfer may consume this prior deadline.
    private var pausedTabUndoDeadline: Long? = null
    private data class RetainedTabUndo(val entry: ClosedBrowserTab.Entry<Bundle>, val deadline: Long)
    private data class RetainedPresentationWithUndo(val presentation: Any?, val undo: RetainedTabUndo)
    private var incomingTabUndo: RetainedTabUndo? = null
    private var tabUndoLayoutObserver: ViewTreeObserver? = null
    private val tabUndoLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { updateTabUndoPlacement() }
    private val dismissTabUndo = Runnable { hideTabUndo() }
    private var browserPermissionResult: ((Set<String>) -> Unit)? = null
    private class BrowserFilePickerTransport(
        val requestCode: Int,
        var callback: ((Int, Intent?) -> Unit)?,
    )
    private var browserFilePicker: BrowserFilePickerTransport? = null
    private var appControlObserver: AutoCloseable? = null
    private var backgroundObserver: AutoCloseable? = null
    private var commandObserver: AutoCloseable? = null
    private var displayedRecoveryMessage: Int? = null
    private val controllerStore by lazy { RememberedControllerStore(applicationContext) }
    private var controllerRead: RememberedControllerRead<RememberedControllerProfile>? = null
    private var controllerReadRevision = -1L
    private var controllerPeekRevision = -1L
    private val controllerMetadataReady get() = controllerRead != null && controllerReadRevision == controllerStoreRevision
    private var controllerStart: AtomicBoolean? = null
    private sealed interface LocalNetworkStartReceipt {
        data class Host(val endpoint: LocalMcpEndpoint) : LocalNetworkStartReceipt
        data class External(val address: String, val draft: String, val profile: RememberedControllerProfile?,
            val revision: Long, val tokenRevision: Long) : LocalNetworkStartReceipt
    }
    private var externalTokenRevision = 0L
    private var localNetworkStartPending: LocalNetworkStartReceipt? = null
    private var localNetworkStartApproved: LocalNetworkStartReceipt? = null
    private var requestingNotifications = false
    private var visitingPermissionSettings = false
    private var controllerRevision = 0L
    private var controllerChanging = false
    private var controllerMessage = 0
    private var rememberController = false
    private val selectionPreferences by lazy { getSharedPreferences("rc.target-selection", MODE_PRIVATE) }
    private var rootShellOptIn = false
    private val rootProbe = RootRestoreProbeAdmission()
    private val deferredTargetRefresh = DeferredRequestedTargetRefresh()
    private val verifyingRoot get() = rootProbe.checking
    private var termuxVerified = false
    private val termuxProbe = TargetProbeAdmission()
    private val termuxPackageTransition = TermuxPackageTransition()
    private val verifyingTermux get() = termuxProbe.checking
    private var termuxProbeFailure: String? = null
    private var selectedShizukuUid: Int? = null
    private var requestingShizukuUid: Int? = null
    private val requestingShizuku get() = requestingShizukuUid != null
    private val targetVerificationPending get() = verifyingRoot || verifyingTermux || requestingShizuku
    private lateinit var rootShellChoice: NativeToggleRow
    private lateinit var controlsScroll: ReverbBrowserChromeControlsScroll
    private lateinit var commandTranscript: PhoneCommandTranscriptView
    private lateinit var productHeader: PhoneHomeHeader
    private lateinit var providerHeader: View
    private var integrationsOpenedWithAccessibilityFocus = false
    private enum class SettingsPage(val title: Int, val icon: Int) {
        BROWSER(R.string.rc_open_browser, R.drawable.rc_browser),
        APPS(R.string.browser_apps_title, R.drawable.rc_browser_apps),
        SYNC(R.string.control_sync, R.drawable.rc_material_refresh),
        EXTENSION(R.string.control_userscripts, R.drawable.rc_scripts),
    }
    private var settingsPage: SettingsPage? = null
    private var settingsScrollY = 0
    private lateinit var settingsHeaderHost: smallthingz.ui.reverb.ReverbContentHost
    private val pageHeaders = linkedMapOf<SettingsPage, View>()
    private val pageBodies = linkedMapOf<SettingsPage, View>()
    private val pageLinks = linkedMapOf<SettingsPage, ReverbBrowserPanelSettingRow>()
    private lateinit var settingsHeader: ReverbSettingsTopBar
    private lateinit var headerTheme: ReverbTheme
    private lateinit var settingsPanel: View
    private lateinit var exports: ControlExports
    private lateinit var providerSettings: PhoneMcpProviderSettings
    private val historyDraft = SettingsThemeDraft<Int>()
    private lateinit var historyLimitSetting: PhoneHistoryLimitSetting
    private val requestDraft = SettingsThemeDraft<AgentRequestPreferences>()
    private val requestSettings by lazy { AgentRequestSettings(this) }
    private val appPackagesChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (foreground && screen == Screen.INTEGRATIONS) {
                providerSettings.refresh(force = true)
            }
            if (::execution.isInitialized && !isDestroyed && intent.data?.schemeSpecificPart == "com.termux") {
                when (intent.action) {
                    Intent.ACTION_PACKAGE_REMOVED -> termuxPackageTransition.removed(
                        intent.getBooleanExtra(Intent.EXTRA_REPLACING, false))
                    Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED ->
                        termuxPackageTransition.addedOrReplaced()
                }
                cancelTermuxProbe()
                if (foreground) {
                    refreshRequestedTargets()
                    render()
                }
            } else if (foreground && ::execution.isInitialized && !isDestroyed &&
                rootShellOptIn && rootProbe.needsRestoreCheck && execution.rootState() == "unverified") {
                verifyRoot()
            }
        }
    }
    private lateinit var requestChoice: NativeToggleRow
    private lateinit var requestOverlayChoice: NativeToggleRow
    private lateinit var requestNotificationPermission: PhonePermissionCard
    private lateinit var requestOverlayPermission: PhonePermissionCard
    private lateinit var localAppsChoice: NativeToggleRow
    private lateinit var appsRepositorySettings: PersonalAppsRepositorySettings
    private lateinit var appPermissions: ReverbBrowserPanelSettingRow
    private var installedApp: dev.aicore.app.phone.browser.WebAppTarget? = null
    private data class PendingBrowserArrival(val receipt: BrowserIncomingLink, val returnMode: BrowserExternalReturnMode)
    private var pendingBrowserLink: PendingBrowserArrival? = null
    private var pendingBrowserLinkError: Int? = null
    private fun externalReturnMode(incoming: Intent) = BrowserExternalReturnMode.fromNewTaskFlag(
        incoming.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    private var reviewingGoogleBrowserLink: BrowserIncomingLink? = null
    private val browserShortcut get() = intent.action == OPEN_BROWSER || intent.action == Intent.ACTION_VIEW
    private lateinit var defaultBrowser: ReverbBrowserPanelSettingRow
    private lateinit var browserCredentials: ReverbBrowserPanelSettingRow
    private lateinit var browserDropdowns: DropdownGroup
    private lateinit var searchChoice: DropdownField<BrowserSearchEngine>
    private lateinit var filterInterval: DropdownField<Int>
    private lateinit var pinBrowser: ReverbBrowserPanelSettingRow
    private lateinit var manageScripts: ReverbBrowserPanelSettingRow
    private var managerView: View? = null
    private lateinit var syncBody: LinearLayout
    private var browserScrollY = 0
    private val scriptManagerDelegate = lazy { BrowserUserscripts(this, style, window.decorView) }
    private val scriptManager by scriptManagerDelegate
    private val browserChoices = linkedMapOf<NativeToggleRow, (BrowserContentSettings) -> Boolean>()
    private lateinit var requestSettingsSection: View
    private lateinit var providerGuide: PhoneTunnelProviderGuide
    private lateinit var normalSettingsSections: View
    private lateinit var accessSettingsSection: View
    private val firstConnectionSetup get() = screen == Screen.SETTINGS &&
        !onboardingPreferences.getBoolean(ONBOARDING_COMPLETE, false)
    private lateinit var themeSelector: NativeAdaptiveThemeSelector
    private lateinit var themeDropdowns: DropdownGroup
    private val themeChoices get() = themeSelector.descendants.filterIsInstance<NativeSegmentedChoice>().firstOrNull { it.isShown }
    private val themeDropdownTrigger get() = themeSelector.descendants.filterIsInstance<NativeDropdown<*>>().firstOrNull { it.isShown }
    private lateinit var settingsEnvironment: ReverbEnvironment
    private lateinit var screenFrame: ReverbControlScreenFrame
    private lateinit var screenSections: ReverbControlScreenSections
    private lateinit var tunnelProviderChoice: ReverbLabeledSegmentedSelector<TunnelProvider>
    private lateinit var cloudflareModeChoice: ReverbLabeledSegmentedSelector<CloudflareConnectionMode>
    private lateinit var quickConnection: PhoneQuickConnection
    private lateinit var cloudflareSignIn: NativeMaterialButtonView
    private var cloudflareSetup: PhoneCloudflareSetup? = null
    private var cloudflareSetupAttachment: AutoCloseable? = null
    private var cloudflareSetupAttachScheduled = false
    private var cloudflareSetupJournal: CloudflareSetupJournalStore? = null
    private var cloudflarePrepared: CloudflarePreparedNamedSetup? = null
    private val cloudflareModeDraft = SettingsThemeDraft<CloudflareConnectionMode>()
    private lateinit var chatGptForm: View
    private lateinit var chatGptFields: CredentialFieldGroup<PhoneTunnelCredentialField>
    private lateinit var localFields: CredentialFieldGroup<PhoneTunnelCredentialField>
    private lateinit var cloudflareForm: View
    private var savingTunnelConfig = false
    private val settingsBackConfirmation = PhoneSettingsDiscardConfirmation<Screen>()
    private var settingsBackRevision = 0L
    private val themeDraft = SettingsThemeDraft<NativeThemeMode>()
    private var renderedTheme: NativeThemeMode? = null
    private lateinit var appearance: PhoneAppearance
    private var publishingAppearance = false
    private var appearancePending = false
    private var appearanceRevision = 0L
    private val tunnelRestoration = PhoneTunnelDraftRestoration()
    private var settingsApplyOperation: SettingsApplyOperation? = null
    private lateinit var removeCloudflareButton: NativeMaterialButtonView
    private var cloudflareRemovalSheet: ReverbConfirmationSheet? = null
    private var cloudflareRemovalSnapshot: CloudflareRemovalSnapshot? = null
    private var savedTunnelInputs: Map<TunnelProvider, List<String>>? = null
    private var savedCloudflareOAuth: StoredCloudflareOAuth? = null
    private val tunnelValues = PhoneTunnelCredentialValues()
    private var tunnelValidation: PhoneTunnelValidationFailure? = null
    private var validationProvider: TunnelProvider? = null
    private val revealedTunnelFields = mutableSetOf<PhoneTunnelCredentialField>()
    private val tunnelKeysVisible get() = revealedTunnelFields.isNotEmpty()
    private val tunnelDraft = TunnelSettingsDraft(
        credentialsPresent = ::hasTunnelEdits,
        clearCredentials = ::restoreTunnelInputs,
    )
    private fun selectedTunnelProvider() = tunnelDraft.provider(PhoneTunnel.provider(this))
    private fun selectedCloudflareMode() = cloudflareModeDraft.displayed(TunnelConfigStore(this).cloudflareMode())
    private val cloudflareModeChoices get() = listOf(
        SegmentOption(CloudflareConnectionMode.NAMED, getString(R.string.rc_cloudflare_mode_named)),
        SegmentOption(CloudflareConnectionMode.QUICK, getString(R.string.rc_cloudflare_mode_quick)),
    )
    private val tunnelChoices by lazy {
        listOf(SegmentOption(TunnelProvider.CHATGPT, getString(R.string.rc_tunnel_chatgpt)),
            SegmentOption(TunnelProvider.CLOUDFLARE, getString(R.string.rc_tunnel_cloudflare)),
            SegmentOption(TunnelProvider.LOCAL, getString(R.string.rc_tunnel_local)))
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
    private var debugConfirmation = false
    private lateinit var startButton: NativeMaterialButtonView
    private class StartFocusReturn(val button: NativeMaterialButtonView, val fallback: View?)
    private var startFocusReturn: StartFocusReturn? = null
    private lateinit var fields: LinearLayout
    private var termuxPermissionNotice: TermuxPermissionNotice? = null
    private lateinit var origin: EditText
    private lateinit var secret: EditText
    private lateinit var feedback: PhoneFeedbackController
    private var displayedTunnelError: PhoneTunnel.State? = null
    private lateinit var namedDetails: PhoneManagedCloudflareDetails
    private var savedClientToken: RememberedControllerRead<RememberedControllerCredentials>? = null
    private val clientTokenDraft = ClientTokenDraft()
    private var clientTokenVisible = false
    private lateinit var browserHost: FrameLayout
    private lateinit var screenContent: FrameLayout
    private val onboardingPreferences by lazy { getSharedPreferences("rc.onboarding", MODE_PRIVATE) }
    private val batteryOptimization by lazy { BatteryOptimizationAccess.forApp(this, ::launchPermissionSettings) }
    private lateinit var onboarding: PhonePermissionScreen
    private lateinit var sharedFilesCard: PhonePermissionCard
    private lateinit var permissionRows: PhonePermissionRows
    private lateinit var rememberControllerChoice: NativeToggleRow
    private lateinit var controllerSection: View
    private lateinit var controllerContent: LinearLayout
    private lateinit var controllerNote: TextView
    private lateinit var forgetControllerButton: NativeMaterialButtonView

    override fun attachBaseContext(newBase: Context) {
        appearance = PhoneAppearance(newBase, PhoneTheme.mode(newBase))
        super.attachBaseContext(appearance)
    }

    // ContextThemeWrapper caches Resources/Theme. Resolve through the window owner so
    // every newly bound native view and resource drawable sees the preview's uiMode.
    override fun getResources() = if (::appearance.isInitialized) appearance.resources else super.getResources()
    override fun getAssets() = if (::appearance.isInitialized) appearance.assets else super.getAssets()
    override fun getTheme() = if (::appearance.isInitialized) appearance.theme else super.getTheme()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == Intent.ACTION_VIEW && this !is InstalledWebAppActivity) {
            if (savedInstanceState == null) receiveBrowserLink(intent)
            else {
                pendingBrowserLink = BrowserIncomingLink.restore(
                    savedInstanceState.getString("pendingBrowserLink"), SystemClock.elapsedRealtime())?.let {
                    val mode = BrowserExternalReturnMode.entries.firstOrNull { mode ->
                        mode.name == savedInstanceState.getString("pendingBrowserReturnMode")
                    } ?: externalReturnMode(intent)
                    PendingBrowserArrival(it, mode)
                }
                setIntent(retainedBrowserIntent(intent, browserLink(intent.dataString)))
            }
        }
        // Android clears lastNonConfigurationInstance before onResume.
        val retained = lastNonConfigurationInstance
        val retainedReview = retained as? RetainedReviewArrival
        val presentation = if (retainedReview == null) retained else retainedReview.presentation
        val withUndo = presentation as? RetainedPresentationWithUndo
        val retainedPresentation = if (withUndo == null) presentation else withUndo.presentation
        incomingTabUndo = withUndo?.undo
        integrationArrival.restore(
            intent.action == BridgeAvailabilityService.INTEGRATION_REVIEW_ACTION, reviewTicket(intent),
            savedInstanceState?.getBoolean(REVIEW_ARRIVAL) == true, savedInstanceState?.getString(REVIEW_TICKET),
            retainedReview?.arrival, BridgeAvailabilityService.Companion::takeIntegrationReview,
        )
        incomingAppearanceSession = retainedPresentation as? RetainedAppearanceSession
        exports = ControlExports(this, savedInstanceState, ::closeBrowser, { preparedToken?.value }, ::render,
            ::showFeedback, ::dismissFeedback)
        ControlExports.takeImportedPreparedBearer()?.let { preparedToken = McpBearer.supplied(it) }
        PhoneTunnel.initialize(this)
        showReconnectNotice = savedInstanceState?.getBoolean(RECONNECT_AFTER_FOREGROUND_SESSION) == true
        screen = when {
            savedInstanceState?.getBoolean(INTEGRATIONS_OPEN) == true -> Screen.INTEGRATIONS
            savedInstanceState?.getBoolean(SETTINGS_OPEN) == true -> Screen.SETTINGS
            !onboardingPreferences.getBoolean(ONBOARDING_COMPLETE, false) -> Screen.ONBOARDING
            else -> Screen.HOME
        }
        if (screen == Screen.SETTINGS && !firstConnectionSetup) {
            settingsPage = SettingsPage.entries.firstOrNull { it.name == savedInstanceState?.getString(SETTINGS_PAGE) }
        }
        integrationsOpenedWithAccessibilityFocus = screen == Screen.INTEGRATIONS &&
            savedInstanceState?.getBoolean(INTEGRATIONS_ACCESSIBILITY_RETURN) == true
        val savedTermuxPermissionNotice = savedInstanceState?.getString(TERMUX_PERMISSION_NOTICE)
        termuxPermissionNotice = TermuxPermissionNotice.entries.firstOrNull { it.name == savedTermuxPermissionNotice }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        title = getString(R.string.app_name)
        buildAppearanceContent()
        cdp = OwnedCdpSession(
            this,
            canAuthorize = { execution.shizukuAccess().uid == ANDROID_SHELL_UID },
            isAuthorized = { execution.shizukuAccess().matchesCommandUid(ANDROID_SHELL_UID) },
            requestAuthorization = { execution.requestPermission(ANDROID_SHELL_UID) },
            currentBackend = ::savedBrowserBackend,
        ) {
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
                if (owner.foreground) owner.render()
            }
        } }
        val restoredTargets = savedInstanceState?.getStringArrayList(SELECTED_TARGETS)
            ?: selectionPreferences.getStringSet(SELECTED_TARGETS, null)?.toList()
        allowed.addAll(restoredTargets?.filter(targets::containsKey) ?: availability().initialSelection())
        selectedShizukuUid = (savedInstanceState?.getInt(SELECTED_SHIZUKU_UID, -1)
            ?: selectionPreferences.getInt(SELECTED_SHIZUKU_UID, -1)).takeIf(::isShizukuBrokerUid)
        rootShellOptIn = rootPreference().requested
        appControlObserver = CrossAppSessionService.observe { if (foreground && !isDestroyed) render() }
        commandTranscript.restore(savedInstanceState?.getBundle("command_transcript"))
        commandObserver = PhoneCommandTranscript.observe(::bindCommandTranscript)
        backgroundObserver = BridgeAvailabilityService.observe {
            if (foreground && !isDestroyed) {
                refreshBackgroundPresentation()
                refreshDeferredRequestedTargets()
                render()
            }
        }
        readController()
        if (screen == Screen.SETTINGS) {
            val retainedSettings = retainedPresentation as? RetainedPhoneSettingsDraft
            retainedSettings?.let { tunnelRestoration.restore(it.provider, it.credentials) }
            settingsApplyOperation = retainedSettings?.applyOperation ?: inFlightSettingsApply
            savingTunnelConfig = settingsApplyOperation != null
            themeDraft.restore(retainedSettings?.theme, PhoneTheme.mode(this))
            retainedSettings?.integrations?.let(providerSettings::restoreDraft)
            clientTokenDraft.restore(retainedSettings?.clientTokenRotation, retainedSettings?.namedClientTokenRotation)
            historyDraft.restore(retainedSettings?.historyLimit, phoneHistoryLimit(this))
            requestDraft.restore(retainedSettings?.requestPreferences, requestSettings.snapshot())
            cloudflareModeDraft.restore(retainedSettings?.cloudflareMode, TunnelConfigStore(this).cloudflareMode())
            cloudflareSetup = retainedSettings?.cloudflareSetup
            cloudflareSetupJournal = retainedSettings?.cloudflareJournal
            cloudflarePrepared = retainedSettings?.cloudflarePrepared
            publishAppearance()
        }
        if (this is InstalledWebAppActivity) {
            val owner = this
            val launch = intent.data
            val id = launch?.lastPathSegment
            if (id == null || !id.startsWith("webapp-")) {
                finish()
            } else worker.execute {
                val target = runCatching { owner.pinnedApp(id) }.getOrNull()
                handler.post {
                    if (isDestroyed || isFinishing || intent.data != launch) return@post
                    installedApp = target
                    if (target == null) finish()
                    else if (retainedPresentation is PhoneBrowserView.RecreationState) {
                        if (!ControlExports.browserBusy) openBrowser(restoreTabs = false)
                            ?.restoreAfterRecreation(retainedPresentation) ?: render() else render()
                    } else if (ControlExports.browserBusy || openBrowser()?.navigate(target.start) != true) finish()
                }
            }
        } else if (retainedPresentation is PhoneBrowserView.RecreationState) {
            if (!ControlExports.browserBusy) openBrowser(restoreTabs = false)?.restoreAfterRecreation(retainedPresentation) ?: render() else render()
        } else if (browserShortcut && screen == Screen.HOME) {
            if (ControlExports.browserBusy || openBrowser() == null) finish()
        } else render()
    }

    /** Rebuild only presentation. Settings values and live session owners stay on this Activity. */
    private fun buildAppearanceContent(rebinding: Boolean = false) {
        startFocusReturn = null
        targetChoices.clear()
        targetLabels.clear()
        renderedTheme = null
        headerTheme = ReverbDesign.theme(this, style.dark)
        settingsEnvironment = ReverbEnvironment(this, style.dark).forSettings()
        screenSections = ReverbControlScreenSections(this, settingsEnvironment)
        val home = PhoneHomeHeader(this, style, ::showAbout,
            onApps = {
                if (screen == Screen.HOME && hasWindowFocus() && phoneActionUnlocked() && LocalApps.isEnabled(this)) {
                    if (!BrowserAppsActivity.open(this)) showFeedback(R.string.browser_apps_unavailable)
                }
            },
            onBrowser = { if (!ControlExports.browserBusy) openBrowser() },
            onIntegrations = { accessibilityFocused ->
                integrationsOpenedWithAccessibilityFocus = accessibilityFocused
                showScreen(Screen.INTEGRATIONS)
            },
            onSettings = { showScreen(Screen.SETTINGS) })
        val integrations = integrationsHeader(this, style) { backWithinRc() }
        if (rebinding) {
            replaceAppearanceView(productHeader, home)
            replaceAppearanceView(providerHeader, integrations)
        }
        productHeader = home
        providerHeader = integrations
        if (!rebinding) {
            settingsHeader = ReverbSettingsTopBar(this, headerTheme)
            settingsHeaderHost = smallthingz.ui.reverb.ReverbContentHost(this).apply { addHeader(settingsHeader) }
            controlsScroll = ReverbBrowserChromeControlsScroll(this, headerTheme)
            commandTranscript = PhoneCommandTranscriptView(this, style)
            commandTranscript.view.visibility = View.GONE
            onboarding = PhonePermissionScreen(this, style, ::openNotificationPermission, ::openAccessibilityPermission,
                ::openBatteryOptimizationPermission, ::finishOnboarding, ::openSharedFilesPermission)
            startButton = button(getString(R.string.rc_home_start), true, ::toggleSession)
            val headers = column().apply { addView(productHeader); addView(providerHeader) }
            screenFrame = ReverbControlScreenFrame(this, headerTheme, headers, settingsHeaderHost,
                controlsScroll, commandTranscript.view, onboarding, startButton)
            screenFrame.bindWindow(window, style.dark)
            ViewCompat.setOnApplyWindowInsetsListener(screenFrame) { _, insets ->
                screenFrame.updateSystemBarInsets(insets)
                val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
                screenFrame.applySafeInsets(edges)
                browser?.applySafeInsets(screenFrame.browserSafeInsets)
                updateTabUndoPlacement()
                insets
            }
            browserHost = screenFrame.browserHost
            screenContent = screenFrame.content
            setContentView(NativePageTransition.InputRoot(this).apply { addView(screenFrame) })
            feedback = PhoneFeedbackController(findViewById(android.R.id.content), headerTheme)
            bindFeedback()
        } else {
            controlsScroll.bindTheme(headerTheme)
            screenFrame.bindTheme(headerTheme)
            screenFrame.bindWindow(window, style.dark)
            val oldTranscript = commandTranscript.view
            commandTranscript = PhoneCommandTranscriptView(this, style)
            replaceAppearanceView(oldTranscript, commandTranscript.view)
            val oldOnboarding = onboarding
            onboarding = PhonePermissionScreen(this, style, ::openNotificationPermission, ::openAccessibilityPermission,
                ::openBatteryOptimizationPermission, ::finishOnboarding, ::openSharedFilesPermission)
            replaceAppearanceView(oldOnboarding, onboarding)
        }
        screenFrame.configureOnboardingFooter(headerTheme, ::onboardingFooterBack, ::onboardingFooterContinue)
        val panel = screenFrame.controlsContent
        panel.removeAllViews()
        setup = column(); panel.addView(setup)
        for ((key, label) in targets) {
            val title = style.text(label)
            targetLabels[key] = title
            val choice = style.toggle(title) { selected ->
                if (key == "termux" && selected) {
                    allowed.add(key)
                    saveTargets()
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
                            showFeedback(if (execution.shizukuNeedsPermissionSettings())
                                R.string.rc_shizuku_access_help else R.string.rc_shizuku_request_failed)
                        }
                    }
                } else {
                    if (selected) allowed.add(key) else allowed.remove(key)
                    if (key == "shizuku" && !selected) selectedShizukuUid = null
                    if (key == "termux" && !selected) cancelTermuxProbe()
                    saveTargets()
                    if (key == "android" && !selected) {
                        debugConfirmation = false
                        cdp.disable()
                        browser?.invalidateSharedPage()
                    }
                }
                render()
            }
            targetChoices[key] = choice
        }
        val rootTitle = style.text(getString(R.string.rc_main_root))
        targetLabels["root"] = rootTitle
        rootShellChoice = style.toggle(rootTitle, ::chooseRoot)
        setup.addView(screenSections.targets(targetChoices.values.toList() + rootShellChoice))
        val settings = column(); settingsPanel = settings; panel.addView(settings)
        val theme = buildThemeSettings()
        permissionRows = PhonePermissionRows(this, style, ::openNotificationPermission, ::openAccessibilityPermission,
            ::openBatteryOptimizationPermission)
        settings.addView(permissionRows.view)
        sharedFilesCard = PhonePermissionCard(this, style, R.string.rc_shared_files_access,
            R.string.rc_shared_files_access_detail, ::openSharedFilesPermission)
        settings.addView(sharedFilesCard.view)
        val provider = column().also(::buildTunnelSettings)
        localAppsChoice = style.toggle(getString(R.string.control_show_apps)) { enabled ->
            if (foreground && hasWindowFocus() && settingsInputsAvailable() && !firstConnectionSetup) {
                try {
                    LocalApps.setEnabled(this, enabled)
                } catch (_: java.io.IOException) {
                    showFeedback(R.string.rc_settings_interrupted, NativeFeedbackTone.ERROR)
                }
            }
            render()
        }
        appsRepositorySettings = PersonalAppsRepositorySettings(this, style,
            available = { foreground && settingsInputsAvailable() && !firstConnectionSetup &&
                phoneActionUnlocked() && LocalApps.isEnabled(this) },
            feedback = { showFeedback(it) })
        accessSettingsSection = buildAccessSettings(theme)
        settings.addView(accessSettingsSection)
        pageBodies.values.forEach { panel.addView(it) }
        settings.addView(provider)
        buildRequestSettings(settings)
        val advanced = column().also { normalSettingsSections = it; settings.addView(it) }
        providerSettings = PhoneMcpProviderSettings(
            this, style, consentWorker = worker, available = ::providerSettingsAvailable,
            canEdit = ::canEditProviderSettings, onChanged = ::render, onDraftEdited = ::onSettingsEdited,
            onFeedback = { showFeedback(it, NativeFeedbackTone.ERROR) },
        )
        providerSettings.view.accessibilityPaneTitle = getString(R.string.rc_settings_integrations)
        panel.addView(providerSettings.view)
        val controller = screenSections.bridgeController(style.reverbTheme,
            getString(R.string.rc_main_bridge_origin), getString(R.string.rc_main_pairing_token),
            getString(R.string.rc_controller_remember), getString(R.string.rc_main_connect_bridge),
            getString(R.string.rc_controller_forget),
            onRemember = { checked ->
                rememberController = checked
                style.bindToggle(rememberControllerChoice, checked)
            }, onConnect = { start(local = false) }, onForget = ::forgetController)
        controllerSection = controller.view.also(advanced::addView)
        controllerContent = controller.content
        fields = controller.fields
        origin = controller.origin
        secret = controller.secret
        secret.doAfterTextChanged { ++externalTokenRevision; renderThemeSettings() }
        rememberControllerChoice = controller.remember
        controllerNote = controller.note
        forgetControllerButton = controller.forget
        val cancelDebug = button(getString(R.string.rc_main_cancel)) { debugConfirmation = false; render() }
        val cdpButton = button(getString(R.string.rc_main_enable_debugging), true, ::toggleDebugging)
        debuggingPanel = screenSections.debuggingDisclosure(getString(R.string.rc_debug_disclosure),
            style.actionPair(cdpButton, cancelDebug)).also { panel.addView(it, 1) }
        buildExportSettings(advanced)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingBrowserLink?.let { arrival -> arrival.receipt.persistable()?.let {
            outState.putString("pendingBrowserLink", it)
            outState.putString("pendingBrowserReturnMode", arrival.returnMode.name)
        } }
        outState.putBoolean(REVIEW_ARRIVAL, integrationArrival.marked)
        if (integrationArrival.marked) outState.putString(REVIEW_TICKET, integrationArrival.ticket)
        exports.saveState(outState)
        outState.putBundle("command_transcript", commandTranscript.save())
        outState.putStringArrayList(SELECTED_TARGETS, ArrayList(allowed))
        outState.putInt(SELECTED_SHIZUKU_UID, selectedShizukuUid ?: -1)
        outState.putString(SETTINGS_PAGE, settingsPage?.name)
        outState.putBoolean(SETTINGS_OPEN, screen == Screen.SETTINGS)
        outState.putBoolean(INTEGRATIONS_OPEN, screen == Screen.INTEGRATIONS)
        if (screen == Screen.INTEGRATIONS) {
            outState.putBoolean(INTEGRATIONS_ACCESSIBILITY_RETURN, integrationsOpenedWithAccessibilityFocus)
        }
        termuxPermissionNotice?.let { outState.putString(TERMUX_PERMISSION_NOTICE, it.name) }
        if (showReconnectNotice || pairing != null) outState.putBoolean(RECONNECT_AFTER_FOREGROUND_SESSION, true)
    }

    override fun onRetainNonConfigurationInstance(): Any? {
        val presentation = retainPhonePresentation()
        val deadline = pausedTabUndoDeadline ?: tabUndoDeadlineElapsed
        pausedTabUndoDeadline = null
        val undo = if (isChangingConfigurations && !protectWhilePaused && pairing == null &&
            !integrationArrival.marked && (screen == Screen.HOME || screen == Screen.BROWSER) &&
            builtInBrowserAvailable() && !ControlExports.browserBusy &&
            browserTabUndoRemaining(deadline, SystemClock.elapsedRealtime()) != null) {
            closedBrowserTab.take()?.let { RetainedTabUndo(it, checkNotNull(deadline)) }
        } else null
        val retained = if (undo == null) presentation else RetainedPresentationWithUndo(presentation, undo)
        return if (integrationArrival.marked) RetainedReviewArrival(integrationArrival, retained) else retained
    }

    private fun retainPhonePresentation(): Any? {
        appearanceSession?.let { return it }
        if (screen != Screen.SETTINGS) {
            return browser?.takeIf { screen == Screen.BROWSER && !protectWhilePaused && pairing == null }
                ?.captureForRecreation()
        }
        val edits = if (savedTunnelInputs == null) tunnelRestoration.pending?.credentials.orEmpty() else {
            TunnelProvider.entries.filter(::hasTunnelEdits).associateWith { provider ->
                tunnelValues.snapshot(provider)
            }
        }
        return RetainedPhoneSettingsDraft(
            themeDraft.selected,
            selectedTunnelProvider().takeIf { tunnelDraft.hasProviderChange } ?: tunnelRestoration.pending?.provider,
            edits,
            providerSettings.retainDraft(),
            settingsApplyOperation,
            clientTokenDraft.rotation,
            requestDraft.selected,
            cloudflareModeDraft.selected,
            cloudflareSetup,
            cloudflareSetupJournal,
            cloudflarePrepared,
            historyLimit = historyDraft.selected,
            namedClientTokenRotation = clientTokenDraft.namedRotation,
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        publishAppearance()
        resetSettingsStatus(draftChanged = false)
        render()
    }

    private fun backWithinRc(): Boolean {
        if (screen == Screen.SETTINGS && themeDropdowns.isExpanded) {
            themeDropdowns.dismiss()
            return true
        }
        if (screen == Screen.SETTINGS && browserDropdowns.isExpanded) {
            browserDropdowns.dismiss()
            return true
        }
        if (screen == Screen.ONBOARDING) return false
        if (screen == Screen.HOME) return pairing?.backgroundProfile != null && moveTaskToBack(true)
        if (screen == Screen.INTEGRATIONS) {
            val returnAccessibilityFocus = integrationsOpenedWithAccessibilityFocus
            val returnFocus = returnAccessibilityFocus || (!screenFrame.isInTouchMode &&
                (providerHeader.hasFocus() || providerSettings.view.hasFocus()))
            showScreen(Screen.HOME)
            if (returnFocus && foreground && hasWindowFocus() && !isFinishing && !isDestroyed) {
                productHeader.restoreIntegrationsFocus(returnAccessibilityFocus)
            }
            return true
        }
        if (screen == Screen.SETTINGS) {
            if (settingsPage != null) {
                openSettingsPage(if (settingsPage == SettingsPage.EXTENSION) SettingsPage.BROWSER else null)
                return true
            }
            return leaveSettings(if (firstConnectionSetup) Screen.ONBOARDING else Screen.HOME)
        }
        else if (browser?.goBack() != true) {
            if (intent.action == OPEN_BROWSER || this is InstalledWebAppActivity) finish() else showScreen(Screen.HOME)
        }
        return true
    }

    /** Both onboarding Back and the existing Home return retain the same draft/save guard. */
    private fun leaveSettings(destination: Screen): Boolean {
        if (savingTunnelConfig) return true
        val hasDraft = hasSettingsDraft()
        if (hasDraft) {
            // A competing header/footer action can advance the discard guard during a swipe.
            ++settingsBackRevision
            recheckRouteBack()
        }
        if (hasDraft && !settingsBackConfirmation.confirm(destination)) {
            dismissSettingsDiscardWarning()
            settingsHeader.showPendingCue()
            if (firstConnectionSetup && destination == Screen.HOME) {
                showFeedback(settingsLaterDiscardWarning())
            } else {
                showFeedback(R.string.rc_settings_discard_warning)
            }
            render()
        } else {
            val returnSettingsFocus = destination == Screen.HOME && !screenFrame.isInTouchMode &&
                ((settingsHeader.isShown && settingsHeader.hasFocus()) ||
                    (settingsPanel.isShown && settingsPanel.hasFocus()))
            showScreen(destination)
            applyCommittedAppearance()
            if (returnSettingsFocus && screen == Screen.HOME && foreground && hasWindowFocus() &&
                !isFinishing && !isDestroyed && !screenFrame.isInTouchMode) {
                productHeader.requestSettingsFocus()
            }
        }
        return true
    }

    private fun onboardingFooterBack() {
        if (!foreground || !hasWindowFocus() || isFinishing || isDestroyed ||
            !firstConnectionSetup || !settingsInputsAvailable()) return
        leaveSettings(Screen.ONBOARDING)
    }

    private fun onboardingFooterContinue() {
        if (screen == Screen.ONBOARDING) {
            finishOnboarding()
        } else if (foreground && hasWindowFocus() && !isFinishing && !isDestroyed &&
            firstConnectionSetup && settingsInputsAvailable()) {
            leaveSettings(Screen.HOME)
        }
    }

    // API 33+ uses the platform OnBackInvokedDispatcher; this is the API 28–32 fallback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!backWithinRc()) super.onBackPressed()
    }

    private fun handlesRouteBack() = foreground && hasWindowFocus() && !isFinishing && !isDestroyed &&
        screen != Screen.ONBOARDING && (screen != Screen.HOME || pairing?.backgroundProfile != null)

    private fun predictiveBackTarget(): PhoneBackTarget? {
        if (!handlesRouteBack()) return null
        val content = screenFrame.content
        return when (screen) {
            Screen.INTEGRATIONS -> PhoneBackTarget(content, screen)
            Screen.SETTINGS -> {
                settingsPage?.let { return PhoneBackTarget(content, it, pageBodies[it]) }
                val destination = if (firstConnectionSetup) Screen.ONBOARDING else Screen.HOME
                val key = SettingsBackKey(destination, savingTunnelConfig, hasSettingsDraft(), settingsBackRevision)
                val preview = when {
                    key.saving || key.hasDraft -> null
                    destination == Screen.ONBOARDING -> (controlsScroll.parent as? View)?.let {
                        onboardingHostFor(it)?.pageArea
                    }
                    else -> content
                }
                PhoneBackTarget(content, key, preview)
            }
            Screen.BROWSER -> browser?.predictiveBackTarget(content)?.let { target ->
                if (debugConfirmation) target.copy(key = BrowserDisclosureBackKey(target), preview = null)
                else target
            }
            Screen.HOME -> pairing?.let { PhoneBackTarget(content, it, preview = null) }
            Screen.ONBOARDING -> null
        }
    }

    private fun recheckRouteBack() {
        if (Build.VERSION.SDK_INT >= 34) (routeBack as? PhonePredictiveBack)?.recheckTarget()
    }

    private fun retireRouteBack() {
        if (Build.VERSION.SDK_INT < 33) return
        val callback = routeBack ?: return
        routeBack = null
        if (Build.VERSION.SDK_INT >= 34) (callback as? PhonePredictiveBack)?.invalidate()
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
    }

    private fun updateRouteBack() {
        if (Build.VERSION.SDK_INT < 33) return
        if (!handlesRouteBack()) {
            retireRouteBack()
            return
        }
        if (routeBack != null) {
            recheckRouteBack()
            return
        }
        val callback = if (Build.VERSION.SDK_INT >= 34) {
            PhonePredictiveBack(
                resolveTarget = ::predictiveBackTarget,
                cancelEntry = { target ->
                    val onboardingHost = onboardingHostFor(target)
                    if (onboardingHost != null) onboardingHost.cancelTransition() else {
                        // Browser panels and the outer route can both be entering when a swipe starts.
                        screenFrame.cancelTransition()
                        if (target === browser) browser?.cancelBackEntryTransition()
                    }
                },
                releaseTarget = { target -> releaseBackPreview(target, screenFrame, browser) },
                invokeBack = ::invokeRouteBack,
                renew = {
                    retireRouteBack()
                    updateRouteBack()
                },
                isCurrent = { routeBack === it && handlesRouteBack() },
                blockInput = { NativePageTransition.InputRoot.blockFrom(it) },
                captureCommitValidator = { target ->
                    browser?.takeIf { target.owner === it }?.let { view ->
                        val browserTarget = (target.key as? BrowserDisclosureBackKey)?.target ?: target
                        view.captureBackCommitValidator(browserTarget)
                    }
                },
            )
        } else object : OnBackInvokedCallback {
            override fun onBackInvoked() {
                if (routeBack === this && handlesRouteBack()) invokeRouteBack()
            }
        }
        routeBack = callback
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
    }

    private fun invokeRouteBack() {
        retireRouteBack()
        // A separately owned browser surface keeps its Back. The Control disclosure still uses goBack().
        val browserAdmitsBack = screen != Screen.BROWSER ||
            browser?.predictiveBackTarget(screenFrame.content)?.preview != null
        if (browserAdmitsBack && handlesRouteBack() && !backWithinRc()) finish()
        updateRouteBack()
    }

    private fun showScreen(next: Screen) {
        if (next != screen) {
            if (screen == Screen.SETTINGS && savingTunnelConfig) return
            retireRouteBack()
            // Retire queued viewport restores even if navigation keeps the same appearance.
            ++appearanceRevision
            dismissFeedback()
            hideTabUndo()
            closeAbout()
            cancelControllerStart()
            retireExternalPermissionDraft()
            localNetworkStartPending = null
            localNetworkStartApproved = null
            if (screen == Screen.INTEGRATIONS) providerSettings.leaveSettings()
            if (screen == Screen.SETTINGS) {
                settingsPage = null
                if (firstConnectionSetup && next == Screen.HOME) {
                    onboardingPreferences.edit().putBoolean(ONBOARDING_COMPLETE, true).apply()
                }
                themeDraft.discard()
                requestDraft.discard()
                historyDraft.discard()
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
            if (next == Screen.INTEGRATIONS) providerSettings.refresh(force = true)
            if (next == Screen.SETTINGS) {
                val inFlight = inFlightSettingsApply
                if (inFlight == null) readTunnelInputs() else observeSettingsApply(inFlight)
            }
            publishAppearance(preserveViewport = false)
            controlsScroll.scrollTo(0, 0)
        }
        render()
        if (next == Screen.HOME && (pendingBrowserLink != null || pendingBrowserLinkError != null)) handler.post { deliverBrowserLink() }
    }

    private fun toggleSession() {
        val session = pairing
        when {
            session != null -> {
                if (session.mcp != null) session.stop("") { BridgeAvailabilityService.disable(this, BridgeLifecycleReason.EXPLICIT_STOP) }
                else session.stop("")
            }
            BridgeAvailabilityService.restoringSession() -> BridgeAvailabilityService.disable(this, BridgeLifecycleReason.EXPLICIT_STOP)
            CrossAppSessionService.ownsSession -> { CrossAppSessionService.stop(); render() }
            else -> start(local = true)
        }
    }

    private fun toggleDebugging() {
        val view = browser ?: return
        if (!foreground || !hasWindowFocus() || isFinishing || isDestroyed || visibleBrowser() !== view) return
        if (cdp.isEnabled) { cdp.disable(); render(); return }
        val feedback = view.feedbackForCurrentPage()
        val availability = availability()
        if ("android" !in allowed || !availability.canOfferBrowserDebugging ||
            !view.canEnableCdp || savedBrowserBackend() != BrowserBackend.BUILT_IN) {
            debugConfirmation = false
            feedback(getString(R.string.rc_debug_unavailable))
            render()
            return
        }
        if (!debugConfirmation) { debugConfirmation = true; render(); return }
        debugConfirmation = false
        render()
        var resultFeedback = feedback
        cdp.enable(view, onPrepared = { resultFeedback = view.feedbackForCurrentPage() }) { enabled ->
            if (foreground && visibleBrowser() === view) {
                val message = when {
                    enabled && cdp.isEnabled -> null
                    execution.shizukuState() in setOf("permission_required", "denied") -> R.string.rc_debug_needs_permission
                    else -> R.string.rc_debug_unavailable
                }
                message?.let { resultFeedback(getString(it)) }
                render()
            }
        }
    }

    // Keep the prepared setup available when switching back within this Settings draft.
    private fun preparedNamedDraftDeferred() = cloudflarePrepared != null &&
        (selectedTunnelProvider() != TunnelProvider.CLOUDFLARE ||
            selectedCloudflareMode() != CloudflareConnectionMode.NAMED)

    private fun selectedClientTokenRotation() = clientTokenDraft.forRoute(preparedNamedDraftDeferred())

    private fun visibleClientToken() =
        selectedClientTokenRotation()?.bearer ?: (savedClientToken as? RememberedControllerRead.Ready)?.value?.bearer

    private fun clientTokenRevealAvailable() = screen == Screen.SETTINGS && !savingTunnelConfig && !exports.busy &&
        when (selectedTunnelProvider()) {
            TunnelProvider.LOCAL -> true
            TunnelProvider.CLOUDFLARE -> selectedCloudflareMode() == CloudflareConnectionMode.NAMED
            TunnelProvider.CHATGPT -> false
        }

    private fun canRevealClientToken() = foreground && hasWindowFocus() && clientTokenRevealAvailable()

    private fun toggleClientTokenReveal() {
        if (!canRevealClientToken() || visibleClientToken() == null) return
        if (!clientTokenVisible) {
            browser?.setPreviewRetentionAllowed(false)
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        clientTokenVisible = !clientTokenVisible
        render()
    }

    private fun clientTokenRotationAvailable() = clientTokenRevealAvailable() && controllerMetadataReady &&
        !controllerChanging && controllerStart == null && preparedToken == null &&
        (savedClientToken is RememberedControllerRead.Ready || savedClientToken == RememberedControllerRead.Missing) &&
        canRotateLocalClientToken(this)

    private fun canStageClientToken() = canRevealClientToken() && clientTokenRotationAvailable()

    private fun stageClientToken() {
        if (!canStageClientToken()) return
        val previous = (savedClientToken as? RememberedControllerRead.Ready)?.value?.profile?.id
        clientTokenDraft.stage(previous) { randomToken() }
        hideClientToken()
        onSettingsEdited()
        render()
    }

    private fun cloudflareFallbackRotationAvailable() = selectedTunnelProvider() == TunnelProvider.CLOUDFLARE &&
        selectedCloudflareMode() == CloudflareConnectionMode.NAMED && cloudflareSetup == null &&
        tunnelSettingsAvailable() && clientTokenRotationAvailable() &&
        CloudflareOAuthConfig.validOrigin(tunnelValues[PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN]) &&
        TunnelConfigStore.validCloudflareToken(tunnelValues[PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR])

    private fun stageCloudflareFallbackRotation() {
        if (!canUseTunnelSettings() || !cloudflareFallbackRotationAvailable()) return
        val replacement = CloudflareFallbackCredentials.generate()
        val previous = (savedClientToken as? RememberedControllerRead.Ready)?.value?.profile?.id
        clientTokenDraft.stageNamed(previous) { replacement.clientBearer }
        tunnelValues.edit(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY, replacement.ownerKey)
        hideTunnelCredentials()
        hideClientToken()
        clearTunnelValidation()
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
        bindTunnelCredentials(TunnelProvider.LOCAL)
        bindTunnelCredentials(TunnelProvider.CLOUDFLARE)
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
        } catch (_: RuntimeException) {
            false
        }
        showFeedback(if (copied) R.string.rc_token_copied else R.string.rc_copy_failed,
            if (copied) NativeFeedbackTone.SUCCESS else NativeFeedbackTone.ERROR)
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

    private fun tunnelAllowsStart(local: Boolean) = !local || !PhoneTunnel.quickClosePending

    private fun canStartController(local: Boolean) = foreground && hasWindowFocus() && !isFinishing && !isDestroyed && pairing == null &&
        tunnelAllowsStart(local) &&
        !CrossAppSessionService.ownsSession && !controllerChanging &&
        PhoneSession.current == null && controllerMetadataReady && controllerStart == null && localNetworkStartPending == null && !savingTunnelConfig &&
        inFlightSettingsApply == null &&
        !exports.busy && !targetVerificationPending && !requestingNotifications && !BridgeAvailabilityService.restoringSession()

    private fun loadController(
        local: Boolean,
        read: (() -> Boolean) -> RememberedControllerRead<RememberedControllerCredentials>,
        use: (RememberedControllerCredentials) -> Unit,
    ) {
        val admission = AtomicBoolean(true)
        val storedRevision = controllerStoreRevision
        fun admitted() = admission.get() && controllerStoreRevision == storedRevision && tunnelAllowsStart(local)
        controllerStart = admission
        controllerMessage = R.string.rc_controller_loading
        render()
        worker.execute {
            val loaded = read(::admitted)
            handler.post {
                if (controllerStart !== admission) return@post
                controllerStart = null
                controllerMessage = 0
                if (!admitted() || !canStartController(local)) {
                    showFeedback(getString(R.string.rc_main_start_cancelled))
                    readController(); render(); return@post
                }
                if (loaded is RememberedControllerRead.Ready) use(loaded.value)
                else {
                    controllerMessage = R.string.rc_controller_load_failed
                    showFeedback(getString(R.string.rc_main_credential_read_failed))
                    readController()
                    render()
                }
            }
        }
    }

    private fun cancelControllerStart() {
        startFocusReturn = null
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
                    BridgeAvailabilityService.disable(applicationContext, BridgeLifecycleReason.CONTROLLER_CHANGE)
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
        if (session == null) BridgeAvailabilityService.disable(this, BridgeLifecycleReason.CONTROLLER_CHANGE)
        else session.stop("") { BridgeAvailabilityService.disable(this, BridgeLifecycleReason.CONTROLLER_CHANGE) }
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
                        else if (productHeader.isShown) productHeader.requestSettingsFocus()
                    }
                }
            }
        }
    }

    private fun column() = smallthingz.ui.reverb.ReverbColumn(this)
    private fun dp(value: Int) = style.dp(value)
    private fun button(value: String, primary: Boolean = false, action: () -> Unit) =
        screenSections.action(value, primary, action).apply { filterTouchesWhenObscured = true }
    private fun termuxAccessState() = termuxPackageTransition.access { TermuxWorkspace.accessState(this) }

    private fun availability(shizuku: PhoneExecution.ShizukuAccess = execution.shizukuAccess()) =
        TargetAvailability(termuxPackageTransition.installation { TermuxWorkspace.installation(this) },
            shizuku.state, shizuku.uid, termuxVerified && termuxAccessState() == "probe_required",
            execution.rootState() == "verified")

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
            showFeedback(R.string.rc_shizuku_enable_current_mode)
        } else if (shizuku.state == "denied") {
            showFeedback(if (shizuku.needsPermissionSettings)
                R.string.rc_shizuku_access_help else R.string.rc_shizuku_denied)
        } else {
            showFeedback(when (shizuku.state) {
                "stopped" -> R.string.rc_shizuku_start_service
                "unsupported" -> R.string.rc_shizuku_update_service
                else -> R.string.rc_shizuku_request_failed
            })
        }
    }

    private fun selectShizukuTarget(uid: Int) {
        selectedShizukuUid = uid
        allowed.add("shizuku")
        saveTargets()
        intArrayOf(R.string.rc_shizuku_request_failed, R.string.rc_shizuku_denied,
            R.string.rc_shizuku_access_help, R.string.rc_shizuku_enable_current_mode).forEach(::dismissFeedback)
    }

    private fun saveTargets() = selectionPreferences.edit()
        .putStringSet(SELECTED_TARGETS, allowed.toSet())
        .putInt(SELECTED_SHIZUKU_UID, selectedShizukuUid ?: -1).apply()

    private fun cancelTermuxProbe(invalidate: Boolean = true) {
        termuxProbe.cancel()
        TermuxWorkspace.cancel(this)
        if (invalidate) termuxVerified = false
    }

    private fun targetRefreshForeground() = foreground && !isDestroyed && !isFinishing

    private fun refreshDeferredRequestedTargets() {
        if (deferredTargetRefresh.onEligibilityChanged(
                targetRefreshForeground(), pairing != null, BridgeAvailabilityService.restoringSession()))
            refreshRequestedTargets()
    }

    private fun refreshRequestedTargets() {
        if (!deferredTargetRefresh.request(
                targetRefreshForeground(), pairing != null, BridgeAvailabilityService.restoringSession())) return
        if ("termux" in allowed) {
            if (termuxAccessState() != "probe_required") {
                if (termuxVerified || verifyingTermux) cancelTermuxProbe()
            } else if (!termuxVerified) checkTermux(requestAccess = false)
        }
        // A missing executable before the first observation does not consume the restore check.
        if (rootShellOptIn && execution.rootState() == "unverified" && rootProbe.needsRestoreCheck) verifyRoot()
    }

    private fun checkTermux(requestAccess: Boolean) {
        if ("termux" !in allowed || !foreground || pairing != null || verifyingTermux || isFinishing ||
            isDestroyed || BridgeAvailabilityService.restoringSession()) return
        when (termuxAccessState()) {
            "permission_required" -> if (requestAccess) requestPermissions(arrayOf(TermuxWorkspace.permission), TERMUX_PERMISSION_REQUEST)
            "probe_required" -> {
                val ticket = termuxProbe.begin()
                TermuxWorkspace.probe(this, SystemClock.elapsedRealtime() + 8000L) { outcome, message ->
                    if (!termuxProbe.finish(ticket) || isDestroyed || isFinishing || "termux" !in allowed) return@probe
                    termuxVerified = outcome == "completed" && termuxAccessState() == "probe_required"
                    if (termuxVerified) {
                        termuxProbeFailure?.let(::dismissFeedback)
                        termuxProbeFailure = null
                    } else {
                        val failure = if (outcome == "completed") getString(R.string.rc_main_termux_enable_required) else message
                        termuxProbeFailure = failure
                        showFeedback(failure)
                    }
                    render()
                }
            }
            else -> if (requestAccess) {
                val message = getString(R.string.rc_main_termux_enable_required)
                termuxProbeFailure = message
                showFeedback(message)
            }
        }
        render()
    }

    private fun canExport() = foreground && screen == Screen.SETTINGS && !isFinishing && !isDestroyed &&
        PhoneSession.current == null && !CrossAppSessionService.ownsSession &&
        controllerMetadataReady && controllerStart == null && !controllerChanging && !savingTunnelConfig &&
        !BridgeAvailabilityService.restoringSession() && !targetVerificationPending && !providerSettings.busy && !hasSettingsDraft()

    private fun providerSettingsAvailable() = screen == Screen.INTEGRATIONS &&
        !isFinishing && !isDestroyed && !exports.busy && !requestingNotifications &&
        (!savingTunnelConfig || providerSettings.busy)

    private fun canEditProviderSettings() = foreground && hasWindowFocus() && providerSettingsAvailable()

    private fun buildExportSettings(parent: LinearLayout) {
        val section = screenSections.exports(getString(R.string.rc_settings_exports))
        parent.addView(section.view)
        exports.buildSettings(section.rows, style, ::canExport, ::refreshImportedSettings)
    }

    private fun accessActionAvailable() = foreground && hasWindowFocus() && settingsInputsAvailable() &&
        !firstConnectionSetup && phoneActionUnlocked()

    private fun openSettingsPage(next: SettingsPage?) {
        if (screen != Screen.SETTINGS || firstConnectionSetup || next == settingsPage) return
        val previous = settingsPage
        if (previous == null) settingsScrollY = controlsScroll.scrollY
        if (next == SettingsPage.EXTENSION) browserScrollY = controlsScroll.scrollY
        retireRouteBack()
        dismissFeedback()
        dismissTunnelKeyboard()
        hideTunnelCredentials()
        hideClientToken()
        settingsHeader.clearPendingCue()
        settingsPage = next
        render()
        controlsScroll.post {
            if (screen == Screen.SETTINGS && settingsPage == next) {
                val returningToBrowser = previous == SettingsPage.EXTENSION && next == SettingsPage.BROWSER
                controlsScroll.scrollTo(0, when {
                    next == null -> settingsScrollY
                    returningToBrowser -> browserScrollY
                    else -> 0
                })
                if (returningToBrowser && !controlsScroll.isInTouchMode) manageScripts.requestFocus()
                if (next == null && previous != null && !controlsScroll.isInTouchMode) pageLinks[previous]?.view?.requestFocus()
            }
        }
    }

    private fun filterOptions() = DropdownContent(getString(R.string.browser_filter_interval),
        BrowserFilters.intervalHours(this), BrowserFilters.intervals) {
        if (it < 24) "${it}h" else "${it / 24}d"
    }

    private fun closeAccessSettings() {
        appsRepositorySettings.close()
        pageLinks.values.forEach { it.close() }
        manageScripts.close()
        pinBrowser.close()
        defaultBrowser.close()
        browserCredentials.close()
        browserDropdowns.close()
        searchChoice.close()
        filterInterval.close()
        appPermissions.close()
        removeManagerView()
    }

    private fun buildAccessSettings(theme: View): View {
        val presentation = ReverbControlAccessSettings(this, style.reverbTheme, screenSections, theme,
            SettingsPage.entries.map { page ->
                val parentTitle = if (page == SettingsPage.EXTENSION) SettingsPage.BROWSER.title else R.string.rc_settings_title
                ReverbControlAccessPage(page, getString(page.title), getString(parentTitle), page.icon,
                    resources.getResourceEntryName(page.title), showInOverview = page != SettingsPage.EXTENSION)
            }, R.drawable.rc_back, onBack = { backWithinRc() }, onOpen = { page ->
                if (accessActionAvailable()) openSettingsPage(page)
            })
        pageHeaders.values.forEach { settingsHeaderHost.removeView(it) }
        pageHeaders.clear()
        pageHeaders.putAll(presentation.headers)
        pageHeaders.values.forEach(settingsHeaderHost::addHeader)
        pageLinks.clear()
        pageLinks.putAll(presentation.links)
        browserChoices.clear()
        fun preference(label: Int, read: (BrowserContentSettings) -> Boolean,
            change: BrowserContentSettings.(Boolean) -> BrowserContentSettings): View {
            val row = style.toggle(getString(label)) { checked ->
                if (accessActionAvailable() && !ControlExports.browserBusy) {
                    val preferences = browserContentPreferences(this)
                    val current = readCommittedBrowserContentPreferences(this, preferences)
                    preferences.edit().putBrowserContentSettings(current.change(checked)).apply()
                    browser?.refreshContentPreferences()
                }
                render()
            }
            browserChoices[row] = read
            return row
        }
        manageScripts = settingsAction(style, R.string.control_userscripts, R.drawable.rc_scripts) {
            if (accessActionAvailable() && !ControlExports.browserBusy) openSettingsPage(SettingsPage.EXTENSION)
        }
        defaultBrowser = settingsAction(style, R.string.browser_default_app, R.drawable.rc_browser) {
            if (accessActionAvailable() && !chooseDefaultBrowser()) showFeedback(R.string.browser_android_settings_unavailable)
        }
        browserCredentials = settingsAction(style, R.string.browser_credentials, R.drawable.rc_material_lock) {
            if (accessActionAvailable() && !chooseBrowserCredentials()) showFeedback(R.string.browser_android_settings_unavailable)
        }
        pinBrowser = settingsAction(style, R.string.browser_pin_shortcut, R.drawable.rc_material_add) {
            if (accessActionAvailable()) {
                val launch = Intent(this, PhoneActivity::class.java).setAction(OPEN_BROWSER)
                    .setData(android.net.Uri.parse("control://browser"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                val expectedPage = settingsPage
                app.smallthingz.injector.pinControlShortcut(this, "browser", getString(R.string.rc_open_browser),
                    R.drawable.rc_browser, launch, style.colors.primary, style.colors.onPrimary,
                    current = { accessActionAvailable() && settingsPage == expectedPage && !isFinishing && !isDestroyed }) {
                    showFeedback(R.string.browser_pin_unavailable)
                }
            }
        }
        val preferences = browserContentPreferences(this)
        fun currentBrowserSettings() = readCommittedBrowserContentPreferences(this, preferences)
        browserDropdowns = DropdownGroup(style.reverbTheme.controls,
            { findViewById<android.widget.FrameLayout>(android.R.id.content) },
            { foreground && hasWindowFocus() && settingsInputsAvailable() &&
                settingsPage == SettingsPage.BROWSER && !ControlExports.browserBusy })
        searchChoice = browserDropdowns.field(this, searchOptions(currentBrowserSettings().searchEngine), { screenFrame }) { engine ->
            if (settingsInputsAvailable() && !ControlExports.browserBusy) {
                preferences.edit().putBrowserContentSettings(currentBrowserSettings().copy(searchEngine = engine)).apply()
                browser?.refreshContentPreferences()
            }
            searchChoice.bind(searchOptions(currentBrowserSettings().searchEngine))
        }
        searchChoice.setLeadingIcon(R.drawable.rc_material_search)
        filterInterval = browserDropdowns.field(this, filterOptions(), { screenFrame }) {
            BrowserFilters.setIntervalHours(this, it)
            filterInterval.bind(filterOptions())
        }
        filterInterval.setLeadingIcon(R.drawable.rc_material_refresh)
        pageBodies[SettingsPage.BROWSER] = presentation.browser(SettingsPage.BROWSER,
            searchChoice.view,
            preference(R.string.browser_block_ads, { it.blockAds }) { copy(blockAds = it) },
            preference(R.string.browser_automatic_popups, { it.blockPopups }) { copy(blockPopups = it) },
            preference(R.string.browser_third_party_cookies, { it.disableThirdPartyCookies }) { copy(disableThirdPartyCookies = it) },
            preference(R.string.browser_javascript, { it.javaScript }) { copy(javaScript = it) },
            filterInterval.view, defaultBrowser.view, browserCredentials.view, manageScripts.view, pinBrowser.view)
        appPermissions = settingsAction(style, R.string.browser_permissions, R.drawable.rc_material_lock) {
            if (accessActionAvailable() && LocalApps.isEnabled(this)) {
                openPermissionSettings(Intent(this, PermissionsActivity::class.java)
                    .putExtra(Intent.EXTRA_TITLE, getString(R.string.browser_permissions)))
            }
        }
        pageBodies[SettingsPage.APPS] = presentation.apps(SettingsPage.APPS, localAppsChoice, appPermissions.view)
        syncBody = presentation.sync(SettingsPage.SYNC)
        pageBodies[SettingsPage.SYNC] = syncBody
        return presentation.overview
    }

    private fun scriptsForegroundEligible(): Boolean =
        foreground && !isFinishing && !isDestroyed && !firstConnectionSetup && phoneActionUnlocked()

    internal fun requestCenteralScriptRefresh() {
        if(!scriptsForegroundEligible())return
        scriptManager.ensureCenteralForeground(::refreshScripts,::scriptsForegroundEligible)
        scriptManager.localCenteralEdit(::refreshScripts)
    }

    private fun refreshScripts() {
        if (!isDestroyed && !isFinishing) browser?.refreshUserscripts()
    }

    private fun removeManagerView() {
        val owner = managerView
        managerView = null
        owner?.let { screenContent.removeView(it) }
    }

    private fun renderScriptSettings(page: SettingsPage?) {
        if (page == SettingsPage.EXTENSION) {
            if (managerView == null) {
                if(scriptsForegroundEligible())scriptManager.ensureCenteralForeground(::refreshScripts,::scriptsForegroundEligible)
                var admitted: View? = null
                val opened = scriptManager.managerView(null, ::refreshScripts) {
                    // BrowserUserscripts has already removed and destroyed the dead
                    // WebView. A late callback must not close a replacement page.
                    val lost = admitted
                    if (lost != null && managerView === lost) {
                        managerView = null
                        if (!isFinishing && !isDestroyed && screen == Screen.SETTINGS &&
                            settingsPage == SettingsPage.EXTENSION) {
                            if (firstConnectionSetup) {
                                settingsPage = null
                                render()
                            } else openSettingsPage(SettingsPage.BROWSER)
                            showFeedback(R.string.rc_browser_page_closed)
                        }
                    }
                }
                admitted = opened
                managerView = opened
                smallthingz.ui.reverb.ReverbEmbeddedPage.attach(screenContent, opened,
                    getString(SettingsPage.EXTENSION.title))
            }
        } else removeManagerView()
        if (page == SettingsPage.SYNC) {
            if (syncBody.childCount == 0) {
                if(scriptsForegroundEligible())scriptManager.ensureCenteralForeground(::refreshScripts,::scriptsForegroundEligible)
                syncBody.addView(style.sectionLabel(R.string.control_userscripts, topInset = false))
                syncBody.addView(scriptManager.syncView(::refreshScripts))
                syncBody.addView(style.sectionLabel(R.string.apps_repository_title))
                syncBody.addView(appsRepositorySettings.view)
            }
            appsRepositorySettings.bind()
        } else if (syncBody.childCount > 0) {
            appsRepositorySettings.close()
            syncBody.removeAllViews()
        }
    }

    private fun refreshImportedSettings() {
        clearPreparation()
        clearTunnelInputs()
        cdp.refreshBackend()
        pairing?.refreshBrowserBackend()
        themeDraft.discard()
        requestDraft.discard()
        historyDraft.discard()
        providerSettings.discardDraft()
        cancelTermuxProbe()
        val retireRootProbe = verifyingRoot
        rootProbe.reset()
        if (retireRootProbe) execution.cancelRootVerification()
        allowed.clear()
        val selectedTargets = selectionPreferences.getStringSet(SELECTED_TARGETS, null)
        allowed.addAll(selectedTargets?.filter(targets::containsKey) ?: availability().initialSelection())
        selectedShizukuUid = selectionPreferences.getInt(SELECTED_SHIZUKU_UID, -1).takeIf(::isShizukuBrokerUid)
        rootShellOptIn = rootPreference().requested
        termuxVerified = false
        readController()
        recreate()
    }

    private fun themeSettingsAvailable() = screen == Screen.SETTINGS &&
        controllerStart == null && !controllerChanging &&
        preparedToken == null && !savingTunnelConfig &&
        !exports.busy && !providerSettings.busy && secret.text.isEmpty()

    private fun canChangeTheme() = foreground && hasWindowFocus() && !publishingAppearance &&
        settingsPage == null && themeSettingsAvailable()

    private fun buildThemeSettings(): View {
        // The responsive library row owns its segmented/dropdown presentation.
        // A dedicated window-local dropdown group keeps Back/cancel from
        // committing a draft or disturbing the Browser settings popup owner.
        themeDropdowns = DropdownGroup(style.reverbTheme.controls,
            { findViewById<android.widget.FrameLayout>(android.R.id.content) },
            ::canChangeTheme, DropdownSelectionPolicy.EXPLICIT, DropdownDismissPolicy.CANCEL)
        themeSelector = NativeAdaptiveThemeSelector(this, themeDropdowns,
            colors = { style.colors }, currentMode = { themeDraft.displayed(PhoneTheme.mode(this)) },
            appearance = style.appearance, inputAllowed = ::canChangeTheme, requestMode = ::requestTheme)
        return themeSelector
    }

    private fun closeThemeSettings() {
        try { themeSelector.close() } finally { themeDropdowns.close() }
    }

    private fun requestTheme(mode: NativeThemeMode): Boolean {
        if (!canChangeTheme()) return false
        if (themeDraft.select(mode, PhoneTheme.mode(this))) {
            val narrowFocus = themeDropdownTrigger?.let {
                it.hasFocus() || (themeDropdowns.isExpanded && currentFocus != null)
            } == true
            val returnThemeFocus = !themeSelector.isInTouchMode && (narrowFocus ||
                themeChoices?.choiceView(mode.name)?.let { it.isShown && it.hasFocus() } == true)
            onSettingsEdited()
            publishAppearance()
            render()
            if (returnThemeFocus && canChangeTheme() && !isFinishing && !isDestroyed &&
                !themeSelector.isInTouchMode) {
                // Preview replaces this presentation, not the draft or session.
                // Resolve the selected segment or narrow trigger only after the
                // new responsive row has measured; never steal a later focus.
                val selector = themeSelector
                val revision = appearanceRevision
                val focusAfterRender = currentFocus
                selector.doOnLayout {
                    if (themeSelector !== selector || appearanceRevision != revision ||
                        !canChangeTheme() || isFinishing || isDestroyed || selector.isInTouchMode ||
                        !selector.isAttachedToWindow || !selector.isShown || !selector.isEnabled ||
                        themeDraft.displayed(PhoneTheme.mode(this)) != mode ||
                        (currentFocus !== focusAfterRender && currentFocus != null && !selector.hasFocus())) return@doOnLayout
                    val target = themeChoices?.takeIf { it.selectedId == mode.name }?.choiceView(mode.name)
                        ?: themeDropdownTrigger
                    target?.takeIf { it.isAttachedToWindow && it.isShown && it.isEnabled && it.isFocusable }?.requestFocus()
                }
            }
        }
        return true
    }

    private fun renderThemeSettings() {
        val enabled = settingsPage == null && themeSettingsAvailable()
        // Disable first so a retired dropdown cannot restore focus to its
        // hidden or disabled trigger during a route/transaction change.
        themeSelector.isEnabled = enabled
        if (!enabled && themeDropdowns.isExpanded) themeDropdowns.dismiss()
        val selected = themeDraft.displayed(PhoneTheme.mode(this))
        if (renderedTheme != selected) {
            renderedTheme = selected
            themeDropdowns.bindTheme(style.reverbTheme.controls)
            themeSelector.refresh()
        }
    }

    private fun tunnelSettingsAvailable() = screen == Screen.SETTINGS &&
        PhoneSession.current == null && !CrossAppSessionService.ownsSession &&
        BridgeAvailabilityService.profileId(this) == null && PhoneTunnel.state == PhoneTunnel.State.STOPPED &&
        controllerMetadataReady && controllerStart == null && !controllerChanging && !savingTunnelConfig && !exports.busy && savedTunnelInputs != null

    private fun tunnelCredentialActionsAvailable() = screen == Screen.SETTINGS &&
        !isFinishing && !isDestroyed && !savingTunnelConfig && !exports.busy

    private fun canUseTunnelSettings() = foreground && hasWindowFocus() && tunnelCredentialActionsAvailable()

    private fun canEditTunnelSettings() = canUseTunnelSettings() && tunnelSettingsAvailable()

    private fun canSelectTunnelProvider() = canEditTunnelSettings() && cloudflareSetup == null

    private fun savedBrowserBackend() = phoneBrowserSelection(this).packageName

    private fun builtInBrowserAvailable() = phoneBrowserSelection(this).builtInAvailable

    private fun settingsInputsAvailable() = screen == Screen.SETTINGS && !savingTunnelConfig && !exports.busy

    private fun canEditRequestSettings() = foreground && hasWindowFocus() && settingsInputsAvailable()

    private fun buildRequestSettings(parent: LinearLayout) {
        requestChoice = style.toggle(getString(R.string.rc_settings_agent_requests)) { enabled ->
            editRequestSettings { it.copy(enabled = enabled) }
        }
        requestOverlayChoice = style.toggle(getString(R.string.rc_settings_agent_overlays)) { enabled ->
            editRequestSettings { it.copy(overlayEnabled = enabled) }
        }
        requestNotificationPermission = PhonePermissionCard(this, style,
            R.string.rc_settings_request_notification_access, R.string.rc_settings_request_notification_access_detail) {
            if (canOpenPermissions()) {
                val notifications = getSystemService(android.app.NotificationManager::class.java)
                if (notifications?.areNotificationsEnabled() == true) {
                    openPermissionSettings(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, AgentRequests.CHANNEL))
                } else openNotificationPermission()
            }
        }
        requestOverlayPermission = PhonePermissionCard(this, style,
            R.string.rc_settings_overlay_access, R.string.rc_settings_overlay_access_detail) {
            if (canOpenPermissions()) openPermissionSettings(AgentRequestSettings.overlayPermissionIntent(this))
        }
        historyLimitSetting = PhoneHistoryLimitSetting(this, settingsEnvironment, ::canEditRequestSettings) { value ->
            if (historyDraft.select(value, phoneHistoryLimit(this))) {
                onSettingsEdited()
                render()
            }
        }
        requestSettingsSection = screenSections.requests(getString(R.string.rc_settings_agent_notifications),
            requestChoice, requestNotificationPermission.view, historyLimitSetting.below(requestOverlayChoice),
            requestOverlayPermission.view)
        parent.addView(requestSettingsSection)
    }

    private fun editRequestSettings(transform: (AgentRequestPreferences) -> AgentRequestPreferences) {
        if (!canEditRequestSettings()) return
        val saved = requestSettings.snapshot()
        if (requestDraft.select(transform(requestDraft.displayed(saved)), saved)) {
            onSettingsEdited()
            render()
        }
    }

    private fun renderRequestSettings() {
        if (screen != Screen.SETTINGS) return
        val available = settingsInputsAvailable()
        historyLimitSetting.bind(historyDraft.displayed(phoneHistoryLimit(this)), available)
        val requests = requestDraft.displayed(requestSettings.snapshot())
        style.bindToggle(requestChoice, requests.enabled, available)
        style.bindToggle(requestOverlayChoice, requests.overlayEnabled, available && requests.enabled)
        // Missing app-wide notification access already has a Settings permission card.
        // Keep the request-channel card only for a separately blocked channel.
        val notificationsAllowed = runCatching {
            getSystemService(android.app.NotificationManager::class.java)?.areNotificationsEnabled() == true
        }.getOrDefault(false)
        requestNotificationPermission.bind(
            allowed = runCatching { AgentRequestSettings.notificationsAvailable(this) }.getOrNull(),
            canOpen = permissionSettingsAvailable(),
            shown = requests.enabled && notificationsAllowed && !firstConnectionSetup,
        )
        requestOverlayPermission.bind(
            allowed = runCatching { AgentRequestSettings.overlayAvailable(this) }.getOrNull(),
            canOpen = permissionSettingsAvailable(),
            shown = requests.enabled && requests.overlayEnabled && !firstConnectionSetup,
        )
    }

    private fun buildTunnelSettings(parent: LinearLayout) {
        tunnelProviderChoice = ReverbLabeledSegmentedSelector(
            this, settingsEnvironment, getString(R.string.rc_settings_tunnel), tunnelChoices,
            selectedTunnelProvider(), enabled = false,
            help = ReverbSelectorHelp(getString(R.string.rc_tunnel_provider_help)) {
                if (canUseTunnelSettings()) showPhoneTunnelProviderHelp(tunnelProviderChoice, selectedTunnelProvider(), selectedCloudflareMode())
            },
            inputAllowed = ::canUseTunnelSettings,
        ) { provider ->
            if (!canSelectTunnelProvider()) false else {
                val changed = tunnelDraft.select(provider, PhoneTunnel.provider(this))
                if (changed || validationProvider != null) {
                    if (preparedNamedDraftDeferred()) dismissFeedback(R.string.rc_cloudflare_connection_ready_draft)
                    clearTunnelValidation()
                    onSettingsEdited()
                    dismissTunnelKeyboard()
                    hideTunnelCredentials()
                    hideClientToken()
                    render()
                }
                true
            }
        }.apply { filterTouchesWhenObscured = true }
        chatGptFields = phoneTunnelCredentialGroup(this, settingsEnvironment.theme.controls,
            TunnelProvider.CHATGPT, ::onCredentialAction, ::onCredentialEdit)
        localFields = phoneTunnelCredentialGroup(this, settingsEnvironment.theme.controls,
            TunnelProvider.LOCAL, ::onCredentialAction, ::onCredentialEdit)
        namedDetails = PhoneManagedCloudflareDetails(this, screenSections, settingsEnvironment.theme.controls,
            ::onCredentialAction, ::stageCloudflareFallbackRotation)
        chatGptForm = chatGptFields.view
        cloudflareModeChoice = ReverbLabeledSegmentedSelector(
            this, settingsEnvironment, getString(R.string.rc_cloudflare_mode_title), cloudflareModeChoices,
            selectedCloudflareMode(), enabled = false, inputAllowed = ::canUseTunnelSettings,
        ) { mode ->
            if (!canSelectTunnelProvider()) false else {
                if (cloudflareModeDraft.select(mode, TunnelConfigStore(this).cloudflareMode())) {
                    if (preparedNamedDraftDeferred()) dismissFeedback(R.string.rc_cloudflare_connection_ready_draft)
                    clearTunnelValidation()
                    onSettingsEdited()
                    dismissTunnelKeyboard()
                    hideTunnelCredentials()
                    hideClientToken()
                    render()
                }
                true
            }
        }.apply { filterTouchesWhenObscured = true }
        cloudflareForm = smallthingz.ui.reverb.ReverbColumn(this).apply {
            addView(cloudflareModeChoice)
            cloudflareSignIn = button(getString(R.string.rc_cloudflare_sign_in), action = ::beginCloudflareSetup)
            addView(cloudflareSignIn)
            addView(namedDetails.view)
            quickConnection = PhoneQuickConnection(this@PhoneActivity,
                inputAllowed = { canUseTunnelSettings() && tunnelProviderVisible(TunnelProvider.CLOUDFLARE) &&
                    selectedCloudflareMode() == CloudflareConnectionMode.QUICK },
                copy = { value ->
                    val copied = try {
                        getSystemService(ClipboardManager::class.java)?.let {
                            it.setPrimaryClip(ClipData.newPlainText(getString(R.string.rc_cloudflare_server_url), value))
                            true
                        } ?: false
                    } catch (_: RuntimeException) { false }
                    showFeedback(if (copied) R.string.rc_token_copied else R.string.rc_copy_failed,
                        if (copied) NativeFeedbackTone.SUCCESS else NativeFeedbackTone.ERROR)
                }, unavailable = { showFeedback(R.string.rc_diag_bridge_disconnected, NativeFeedbackTone.ERROR) })
            addView(quickConnection.view)
        }
        val connectionBody = phoneSettingsConnectionBody(this, chatGptForm, cloudflareForm, localFields.view, ::canUseTunnelSettings)
        providerGuide = PhoneTunnelProviderGuide(this, style)
        parent.addView(phoneSettingsProviderSection(screenSections, tunnelProviderChoice, connectionBody,
            guide = providerGuide))
        removeCloudflareButton = button(getString(R.string.rc_cloudflare_remove), action = ::confirmCloudflareRemoval)
        parent.addView(removeCloudflareButton)
    }

    private fun cloudflareSetupAvailable() = tunnelSettingsAvailable() &&
        selectedTunnelProvider() == TunnelProvider.CLOUDFLARE &&
        selectedCloudflareMode() == CloudflareConnectionMode.NAMED &&
        cloudflareSetup == null

    private fun beginCloudflareSetup() {
        if (!foreground || !hasWindowFocus() || !cloudflareSetupAvailable()) return
        dismissTunnelKeyboard()
        hideTunnelCredentials()
        // Login/catalogue reads do not allocate a journal slot. Preserve an existing prepared
        // draft if the user cancels this replacement attempt; Ready supplies its exact owner.
        cloudflareSetup = PhoneCloudflareSetup(applicationContext, PhoneRuntimeEndpoints.current.mcpOrigin)
        attachCloudflareSetup()
        render()
    }

    /** Browser sign-in legitimately pauses this Activity; only the attachment is retired. */
    private fun detachCloudflareSetup() {
        val attachment = cloudflareSetupAttachment
        cloudflareSetupAttachment = null
        attachment?.close()
    }

    private fun attachCloudflareSetup() {
        val owner = cloudflareSetup ?: return
        if (cloudflareSetupAttachment != null || !foreground || isFinishing || isDestroyed ||
            !tunnelSettingsAvailable() || tunnelRestoration.awaitingStorage || requestingNotifications) return
        val attachment = owner.attach(this,
            onOpenBrowser = { url ->
                if (cloudflareSetup !== owner || !foreground || isFinishing || isDestroyed ||
                    CloudflareLoginProcess.canonicalLoginUrl(url) != url) false
                else runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                    })
                    true
                }.getOrDefault(false)
            },
            onPrepared = { value, journal ->
                if (cloudflareSetup !== owner || !foreground || !tunnelSettingsAvailable() ||
                    (savedClientToken !is RememberedControllerRead.Ready && savedClientToken != RememberedControllerRead.Missing) ||
                    selectedTunnelProvider() != TunnelProvider.CLOUDFLARE ||
                    selectedCloudflareMode() != CloudflareConnectionMode.NAMED) false
                else {
                    val token = value.connectorToken.value()
                    val previous = CloudflareOAuthConfig.fromFields(
                        tunnelValues[PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN],
                        tunnelValues[PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY])
                    val existingBearer = visibleClientToken()
                    val fallback = runCatching { value.fallbackForDraft(previous, existingBearer) }.getOrNull()
                    if (!TunnelConfigStore.validCloudflareToken(token) || fallback == null ||
                        (existingBearer == null && !clientTokenRotationAvailable())) false
                    else {
                        if (existingBearer == null) clientTokenDraft.stageNamed(null) { fallback.clientBearer }
                        tunnelValues.restore(TunnelProvider.CLOUDFLARE, listOf(token, value.binding.publicOrigin, fallback.ownerKey))
                        cloudflarePrepared = value
                        cloudflareSetupJournal = journal
                        clearTunnelValidation()
                        onSettingsEdited()
                        updateWindowProtection()
                        render()
                        showFeedback(R.string.rc_cloudflare_connection_ready_draft, NativeFeedbackTone.SUCCESS)
                        true
                    }
                }
            },
            onClosed = {
                if (cloudflareSetup === owner) {
                    cloudflareSetup = null
                    cloudflareSetupAttachment = null
                    if (cloudflarePrepared == null) cloudflareSetupJournal = null
                    if (!isDestroyed) render()
                }
            })
        if (cloudflareSetup === owner && foreground && !isDestroyed) cloudflareSetupAttachment = attachment
        else attachment.close()
    }

    private fun scheduleCloudflareSetupAttachment() {
        if (cloudflareSetup == null || cloudflareSetupAttachment != null || cloudflareSetupAttachScheduled || !foreground) return
        cloudflareSetupAttachScheduled = true
        handler.post {
            cloudflareSetupAttachScheduled = false
            attachCloudflareSetup()
        }
    }

    private fun discardCloudflareSetup() {
        detachCloudflareSetup()
        val owner = cloudflareSetup
        cloudflareSetup = null
        owner?.close()
        // The setup worker may still be recording a returned remote ID. Its durable journal
        // remains valid until that work drains; do not revoke it from the Activity thread.
        cloudflarePrepared = null
        cloudflareSetupJournal = null
    }

    private fun cloudflareRemovalAvailable() = tunnelSettingsAvailable() &&
        foreground && !isFinishing && !isDestroyed && !hasSettingsDraft() &&
        preparedToken == null && inFlightSettingsApply == null && !targetVerificationPending &&
        !requestingNotifications && !BridgeAvailabilityService.restoringSession() &&
        !tunnelRestoration.awaitingStorage && tunnelProviderVisible(TunnelProvider.CLOUDFLARE)

    private fun dismissCloudflareRemoval() {
        val sheet = cloudflareRemovalSheet
        val snapshot = cloudflareRemovalSnapshot
        cloudflareRemovalSheet = null
        cloudflareRemovalSnapshot = null
        try { sheet?.close() } finally { snapshot?.close() }
    }

    private fun confirmCloudflareRemoval() {
        if (!hasWindowFocus() || !cloudflareRemovalAvailable() || cloudflareRemovalSheet != null) return
        val snapshot = runCatching { prepareCloudflareRemoval(applicationContext) }.getOrNull()
        if (snapshot == null) {
            showFeedback(R.string.rc_cloudflare_remove_failed, NativeFeedbackTone.ERROR)
            render()
            return
        }
        lateinit var sheet: ReverbConfirmationSheet
        sheet = ReverbConfirmationSheet(removeCloudflareButton, style.reverbTheme,
            getString(R.string.rc_cloudflare_remove_title), getString(R.string.rc_cloudflare_remove_detail),
            getString(R.string.rc_transfer_cancel), getString(R.string.rc_cloudflare_remove_confirm),
            destructive = true,
            onCancel = { if (cloudflareRemovalSheet === sheet) dismissCloudflareRemoval() },
            onConfirm = {
                if (cloudflareRemovalSheet === sheet) {
                    cloudflareRemovalSheet = null
                    cloudflareRemovalSnapshot = null
                    // Shared sheet admitted its own focus; Activity focus need not have returned yet.
                    if (!cloudflareRemovalAvailable()) snapshot.close() else {
                        val operation = SettingsApplyOperation(
                            successFeedback = R.string.rc_cloudflare_removed,
                            failureFeedback = R.string.rc_cloudflare_remove_failed,
                        )
                        inFlightSettingsApply = operation
                        observeSettingsApply(operation)
                        hideTunnelCredentials()
                        hideClientToken()
                        render()
                        val app = applicationContext
                        worker.execute {
                            val saved = try { runCatching { removeSavedCloudflareConnection(app, snapshot) }.isSuccess }
                                finally { snapshot.close() }
                            handler.post {
                                if (inFlightSettingsApply === operation) inFlightSettingsApply = null
                                operation.finish(saved)
                            }
                        }
                    }
                }
            })
        cloudflareRemovalSheet = sheet
        cloudflareRemovalSnapshot = snapshot
        try { sheet.show() } catch (_: RuntimeException) {
            dismissCloudflareRemoval()
            showFeedback(R.string.rc_cloudflare_remove_failed, NativeFeedbackTone.ERROR)
            render()
        }
    }

    private fun onCredentialEdit(field: PhoneTunnelCredentialField, value: String) {
        if (field.provider == TunnelProvider.CLOUDFLARE || !field.editable ||
            !tunnelProviderVisible(field.provider) || !canEditTunnelSettings()) return
        tunnelValues.edit(field, value)
        if (tunnelValidation?.provider == field.provider) clearTunnelValidation(keepProviderVisible = true)
        onSettingsEdited()
        updateWindowProtection()
        renderThemeSettings()
        renderTunnelSettings()
    }

    private fun onCredentialAction(target: CredentialActionTarget<PhoneTunnelCredentialField>) {
        if (target.field.isClientToken) {
            if (target.field.provider != selectedTunnelProvider()) return
            when (target.action) {
                CredentialFieldAction.REVEAL -> toggleClientTokenReveal()
                CredentialFieldAction.COPY -> copyClientToken()
                CredentialFieldAction.REROLL -> if (target.field == PhoneTunnelCredentialField.LOCAL_CLIENT_TOKEN) stageClientToken()
            }
        } else if (target.action == CredentialFieldAction.COPY) {
            copyConnectionField(target.field)
        } else if (target.action == CredentialFieldAction.REVEAL && canRevealTunnelCredential(target.field)) {
            if (target.field in revealedTunnelFields) revealedTunnelFields.remove(target.field) else {
                browser?.setPreviewRetentionAllowed(false)
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                revealedTunnelFields.add(target.field)
            }
            bindTunnelCredentials(target.field.provider)
            updateWindowProtection()
        }
    }

    private fun tunnelCredentialRevealAvailable(field: PhoneTunnelCredentialField) =
        field.editable && field.keyboard == smallthingz.ui.common.CredentialKeyboard.PASSWORD &&
            tunnelCredentialActionsAvailable() && tunnelProviderVisible(field.provider) &&
            tunnelValues[field].isNotEmpty()

    private fun canRevealTunnelCredential(field: PhoneTunnelCredentialField) =
        canUseTunnelSettings() && tunnelCredentialRevealAvailable(field)

    private fun connectionFieldValue(field: PhoneTunnelCredentialField): String = when (field) {
        PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID -> tunnelValues.appliedCloudflareClientId(savedCloudflareOAuth).orEmpty()
        PhoneTunnelCredentialField.LOCAL_SERVER_URL -> tunnelValues.localEndpoint()?.serverUrl.orEmpty()
        PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL -> tunnelValues[PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN]
            .takeIf { CloudflareOAuthConfig.validOrigin(it) }?.let { "$it/mcp" }.orEmpty()
        else -> tunnelValues[field]
    }

    private fun connectionFieldCopyAvailable(field: PhoneTunnelCredentialField): Boolean =
        CredentialFieldAction.COPY in field.actions && tunnelCredentialActionsAvailable() &&
            tunnelProviderVisible(field.provider) && connectionFieldValue(field).isNotEmpty() &&
            (field.keyboard != smallthingz.ui.common.CredentialKeyboard.PASSWORD || field in revealedTunnelFields)

    private fun canCopyConnectionField(field: PhoneTunnelCredentialField) =
        canUseTunnelSettings() && connectionFieldCopyAvailable(field)

    private fun copyConnectionField(field: PhoneTunnelCredentialField) {
        if (!canCopyConnectionField(field)) return
        val clip = ClipData.newPlainText(getString(field.label), connectionFieldValue(field)).apply {
            if (field.keyboard == smallthingz.ui.common.CredentialKeyboard.PASSWORD)
                description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        val copied = try {
            getSystemService(ClipboardManager::class.java)?.let { it.setPrimaryClip(clip); true } ?: false
        } catch (_: RuntimeException) {
            false
        }
        showFeedback(if (copied) R.string.rc_token_copied else R.string.rc_copy_failed,
            if (copied) NativeFeedbackTone.SUCCESS else NativeFeedbackTone.ERROR)
    }

    private fun bindTunnelCredentials(provider: TunnelProvider) {
        val group = when (provider) {
            TunnelProvider.LOCAL -> localFields
            TunnelProvider.CHATGPT -> chatGptFields
            TunnelProvider.CLOUDFLARE -> namedDetails.fields
        }
        // Paint reflects availability; callbacks separately require foreground window focus.
        val editable = tunnelSettingsAvailable() && tunnelProviderVisible(provider)
        val clientValue = visibleClientToken()
        val selected = provider == selectedTunnelProvider()
        val clientRevealed = selected && clientTokenVisible && clientValue != null
        val placeholder = getString(when (savedClientToken) {
            null -> R.string.rc_client_token_loading
            RememberedControllerRead.Missing -> R.string.rc_client_token_missing
            else -> R.string.rc_client_token_unavailable
        })
        val fields = PhoneTunnelCredentialField.entries.filter { it.provider == provider }
        val states = fields.map { field ->
            if (field.isClientToken) CredentialFieldState(field,
                maskedClientTokenText(clientValue, clientRevealed),
                revealed = clientRevealed, placeholder = placeholder)
            else CredentialFieldState(field, connectionFieldValue(field),
                enabled = editable || !field.editable || provider == TunnelProvider.CLOUDFLARE,
                revealed = field in revealedTunnelFields,
                supportingText = if (provider == TunnelProvider.CLOUDFLARE || field.editable) null
                    else getString(R.string.rc_settings_credentials_read_only),
                error = tunnelValidation?.errorFor(field)?.let(::tunnelValidationMessage))
        }
        val actions = ArrayList<CredentialActionState<PhoneTunnelCredentialField>>()
        for (field in fields) {
            fun action(kind: CredentialFieldAction, label: Int, enabled: Boolean) =
                CredentialActionState(CredentialActionTarget(field, kind), getString(label), enabled)
            if (field.isClientToken) {
                actions.add(action(CredentialFieldAction.REVEAL,
                    if (clientRevealed) R.string.rc_client_token_hide else R.string.rc_client_token_show,
                    selected && clientTokenRevealAvailable() && clientValue != null))
                if (clientRevealed) actions.add(action(CredentialFieldAction.COPY, R.string.rc_token_copy, clientTokenRevealAvailable()))
                if (field == PhoneTunnelCredentialField.LOCAL_CLIENT_TOKEN) actions.add(action(CredentialFieldAction.REROLL,
                    if (clientValue == null) R.string.rc_client_token_generate else R.string.rc_client_token_regenerate,
                    selected && clientTokenRotationAvailable()))
            } else {
                if (CredentialFieldAction.COPY in field.actions)
                    actions.add(action(CredentialFieldAction.COPY, R.string.rc_connection_copy, connectionFieldCopyAvailable(field)))
                if (tunnelValues[field].isEmpty() || field.keyboard != smallthingz.ui.common.CredentialKeyboard.PASSWORD) continue
                val revealed = field in revealedTunnelFields
                val label = if (field == PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR) {
                    getString(if (revealed) R.string.rc_cloudflare_connector_hide else R.string.rc_cloudflare_connector_show)
                } else getString(if (revealed) R.string.rc_tunnel_hide_field else R.string.rc_tunnel_show_field,
                    getString(field.label))
                actions.add(CredentialActionState(CredentialActionTarget(field, CredentialFieldAction.REVEAL),
                    label, tunnelCredentialRevealAvailable(field)))
            }
        }
        group.bindTheme(settingsEnvironment.theme.controls)
        group.bind(states, actions)
    }

    private fun hasTunnelEdits(provider: TunnelProvider): Boolean =
        savedTunnelInputs?.getValue(provider)?.let { saved ->
            tunnelInputsChanged(saved, tunnelValues.snapshot(provider))
        } ?: false

    private fun restoreTunnelInputs(provider: TunnelProvider) {
        tunnelValues.restore(provider, savedTunnelInputs?.getValue(provider))
        bindTunnelCredentials(provider)
    }

    private fun clearTunnelInputs() {
        discardCloudflareSetup()
        tunnelRestoration.discard()
        clearTunnelValidation()
        hideTunnelCredentials()
        savedTunnelInputs = null
        savedCloudflareOAuth = null
        savedClientToken = null
        clientTokenDraft.discard()
        hideClientToken()
        tunnelDraft.discard()
        cloudflareModeDraft.discard()
    }

    private fun readTunnelInputs() {
        val revision = tunnelRestoration.beginRead()
        val app = applicationContext
        worker.execute {
            val (values, storedOAuth) = runCatching { CommittedPhoneSettings.access {
                check(!settingsRouteRecoveryRequired(app, pendingSettingsImportWhenUnlocked(app)))
                val store = TunnelConfigStore(app)
                val chatGpt = store.chatGptForExport()
                val oauth = store.cloudflareOAuthForExport()
                mapOf(
                    TunnelProvider.LOCAL to store.storedLocalEndpoint().let { listOf(it.host, it.port.toString(), it.publicOrigin.orEmpty()) },
                    TunnelProvider.CHATGPT to listOf(chatGpt?.tunnelId.orEmpty(), chatGpt?.apiKey.orEmpty()),
                    TunnelProvider.CLOUDFLARE to listOf(store.cloudflareTokenForExport().orEmpty(),
                        oauth?.config?.publicOrigin.orEmpty(), oauth?.config?.ownerKey.orEmpty()),
                ) to oauth
            } }.getOrNull() ?: (null to null)
            val client = controllerStore.readLocalClientCredential()
            handler.post {
                if (isDestroyed || !foreground || screen != Screen.SETTINGS || !tunnelRestoration.accepts(revision)) return@post
                savedClientToken = client
                savedTunnelInputs = values
                savedCloudflareOAuth = storedOAuth
                val retained = tunnelRestoration.reconcile(revision, succeeded = values != null)
                if (values == null) {
                    val message = if (tunnelRestoration.awaitingStorage)
                        R.string.rc_tunnel_read_failed_retained else R.string.rc_tunnel_read_failed
                    showFeedback(message, NativeFeedbackTone.ERROR)
                } else {
                    dismissFeedback(R.string.rc_tunnel_read_failed)
                    dismissFeedback(R.string.rc_tunnel_read_failed_retained)
                    TunnelProvider.entries.forEach(::restoreTunnelInputs)
                    retained?.provider?.let { tunnelDraft.select(it, PhoneTunnel.provider(this)) }
                    retained?.credentials?.forEach { (provider, fields) ->
                        tunnelValues.restore(provider, fields)
                    }
                }
                render()
                attachCloudflareSetup()
            }
        }
    }

    private fun hideTunnelCredentials() {
        if (revealedTunnelFields.isEmpty()) return
        revealedTunnelFields.clear()
        bindTunnelCredentials(TunnelProvider.CHATGPT)
        bindTunnelCredentials(TunnelProvider.CLOUDFLARE)
        updateWindowProtection()
    }

    private fun hasTunnelInput() = tunnelDraft.containsCredentials()

    private fun hasApplicableTunnelEdits(provider: TunnelProvider): Boolean =
        hasTunnelEdits(provider) && (provider != TunnelProvider.CLOUDFLARE || !preparedNamedDraftDeferred())

    private fun hasApplicableTunnelDraft() =
        tunnelDraft.hasProviderChange || TunnelProvider.entries.any(::hasApplicableTunnelEdits)

    private fun hasApplicableSettingsDraft() = tunnelRestoration.hasDraft || hasApplicableTunnelDraft() ||
        themeDraft.isDirty || providerSettings.hasDraft || selectedClientTokenRotation() != null ||
        requestDraft.isDirty || historyDraft.isDirty || cloudflareModeDraft.isDirty ||
        (cloudflarePrepared != null && !preparedNamedDraftDeferred())

    private fun hasSettingsDraft() = cloudflarePrepared != null || hasApplicableSettingsDraft()

    private fun settingsApplyAvailable() = hasApplicableSettingsDraft() && screen == Screen.SETTINGS &&
        cloudflareSetup == null &&
        !tunnelRestoration.awaitingStorage &&
        !savingTunnelConfig && !exports.busy && !providerSettings.busy &&
        (!hasApplicableTunnelDraft() || tunnelSettingsAvailable()) &&
        (!cloudflareModeDraft.isDirty || tunnelSettingsAvailable()) &&
        (!themeDraft.isDirty || themeSettingsAvailable()) &&
        (!providerSettings.hasDraft || (providerSettingsAvailable() && providerSettings.readyForDraftApply)) &&
        (selectedClientTokenRotation() == null || (preparedToken == null && canRotateLocalClientToken(this)))

    private fun canApplyTunnelDraft() = foreground && hasWindowFocus() && settingsApplyAvailable()

    private fun onSettingsEdited() = resetSettingsStatus(draftChanged = true)

    private fun settingsLaterDiscardWarning() = getString(
        R.string.rc_settings_discard_later_warning,
        getString(R.string.rc_onboarding_connection_later),
    )

    private fun dismissSettingsDiscardWarning() {
        dismissFeedback(R.string.rc_settings_discard_warning)
        dismissFeedback(settingsLaterDiscardWarning())
    }

    private fun resetSettingsStatus(draftChanged: Boolean) {
        settingsBackConfirmation.reset()
        ++settingsBackRevision
        recheckRouteBack()
        settingsHeader.clearPendingCue()
        dismissSettingsDiscardWarning()
        if (draftChanged) {
            dismissFeedback(R.string.rc_settings_integration_apply_failed)
            dismissFeedback(R.string.rc_tunnel_apply_failed)
        }
    }

    private fun dismissTunnelKeyboard() {
        chatGptFields.dismissKeyboard()
        namedDetails.fields.dismissKeyboard()
        localFields.dismissKeyboard()
    }

    private fun resetTunnelDraft() {
        if (!foreground || !hasWindowFocus() || savingTunnelConfig || !hasSettingsDraft()) return
        onSettingsEdited()
        discardCloudflareSetup()
        dismissTunnelKeyboard()
        hideTunnelCredentials()
        tunnelRestoration.discard()
        dismissFeedback(R.string.rc_tunnel_read_failed_retained)
        clearTunnelValidation()
        tunnelDraft.discard()
        cloudflareModeDraft.discard()
        themeDraft.discard()
        requestDraft.discard()
        historyDraft.discard()
        providerSettings.discardDraft()
        clientTokenDraft.discard()
        hideClientToken()
        if (savedTunnelInputs == null) readTunnelInputs()
        publishAppearance()
        render()
    }

    private fun tunnelProviderVisible(provider: TunnelProvider) =
        provider == selectedTunnelProvider() || provider == validationProvider

    private fun tunnelValidationMessage(resourceId: Int): String =
        if (resourceId == R.string.rc_cloudflare_owner_invalid)
            getString(resourceId, getString(R.string.rc_cloudflare_rotate_fallback_credentials))
        else getString(resourceId)

    private fun clearTunnelValidation(keepProviderVisible: Boolean = false) {
        val previous = tunnelValidation
        tunnelValidation = null
        if (!keepProviderVisible) validationProvider = null
        previous?.let { dismissFeedback(tunnelValidationMessage(it.message)) }
    }

    private fun showTunnelValidation(failure: PhoneTunnelValidationFailure) {
        onSettingsEdited()
        dismissTunnelKeyboard()
        hideTunnelCredentials()
        hideClientToken()
        tunnelValidation = failure
        // Expose the invalid pair without replacing the user's pending provider selection.
        validationProvider = failure.provider
        val message = tunnelValidationMessage(failure.message)
        showFeedback(message, NativeFeedbackTone.ERROR)
        render()
        val form = when (failure.provider) {
            TunnelProvider.LOCAL -> localFields.view
            TunnelProvider.CHATGPT -> chatGptForm
            TunnelProvider.CLOUDFLARE -> cloudflareForm
        }
        val focus = focusGeneration
        form.doOnLayout {
            if (tunnelValidation !== failure || focusGeneration != focus ||
                !canEditTunnelSettings() || !form.isShown) return@doOnLayout
            form.requestFocus(View.FOCUS_FORWARD)
            form.requestRectangleOnScreen(Rect(0, 0, form.width, minOf(form.height, dp(48))), true)
            form.announceForAccessibility(message)
        }
    }

    private fun applyTunnelSettings() {
        if (!canApplyTunnelDraft() || cloudflareSetup != null) return
        val provider = selectedTunnelProvider().takeIf { tunnelDraft.hasProviderChange }
        val theme = themeDraft.selected
        val historyLimit = historyDraft.selected
        val requests = requestDraft.selected
        val cloudflareMode = cloudflareModeDraft.selected
        val deferNamed = preparedNamedDraftDeferred()
        val rotation = clientTokenDraft.forRoute(deferNamed)
        val preparedCloudflare = cloudflarePrepared.takeUnless { deferNamed }
        val preparedJournal = cloudflareSetupJournal.takeUnless { deferNamed }
        val preparedOwnerKey = tunnelValues[PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY]
        val preparedClientBearer = visibleClientToken()
        val edited = TunnelProvider.entries.filter(::hasApplicableTunnelEdits).associateWith { kind ->
            tunnelValues.snapshot(kind).map(String::trim)
        }
        val validationInputs = if (provider == TunnelProvider.LOCAL && provider !in edited)
            edited + (provider to tunnelValues.snapshot(provider)) else edited
        val invalid = phoneTunnelValidationFailure(validationInputs)
        if (invalid != null) {
            showTunnelValidation(invalid)
            return
        }
        val localEndpoint = edited[TunnelProvider.LOCAL]?.let { (host, port, publicOrigin) ->
            checkNotNull(LocalMcpEndpoint.fromFields(host, port, publicOrigin))
        }
        val chatGpt = edited[TunnelProvider.CHATGPT]?.let { (id, key) ->
            checkNotNull(ChatGptTunnelConfig.fromFields(id, key, null))
        }
        val cloudflare = edited[TunnelProvider.CLOUDFLARE]?.first()
        val cloudflareOAuth = edited[TunnelProvider.CLOUDFLARE]?.let { values ->
            checkNotNull(CloudflareOAuthConfig.fromFields(values[1], values[2]))
        }
        if (cloudflareOAuth != null && cloudflareOAuth.ownerKey == visibleClientToken()) {
            showTunnelValidation(PhoneTunnelValidationFailure(TunnelProvider.CLOUDFLARE,
                R.string.rc_cloudflare_owner_invalid, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY))
            return
        }
        clearTunnelValidation()
        onSettingsEdited()
        dismissTunnelKeyboard()
        hideTunnelCredentials()
        hideClientToken()
        savingTunnelConfig = true
        providerSettings.verifyDraft { integrations ->
            if (integrations == null) {
                savingTunnelConfig = false
                showFeedback(R.string.rc_settings_integration_apply_failed)
                render()
                return@verifyDraft
            }
            if (rotation != null && (preparedToken != null || exports.busy)) {
                savingTunnelConfig = false
                showFeedback(R.string.rc_tunnel_apply_failed)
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
                val acknowledge: (() -> Unit)? = if (preparedCloudflare != null && preparedJournal != null) ({
                    preparedJournal.acknowledgeCommitted(preparedCloudflare.binding) {
                        preparedClientBearer != null && TunnelConfigStore(app).confirmsPreparedNamedSetup(
                            preparedCloudflare, preparedOwnerKey, preparedClientBearer)
                    }
                }) else null
                val saved = applyPhoneSettingsAndAcknowledge(commit = {
                    if (provider != null || cloudflareMode != null || edited.isNotEmpty()) {
                        check(PhoneSession.current == null && !CrossAppSessionService.ownsSession &&
                            BridgeAvailabilityService.profileId(app) == null && PhoneTunnel.state == PhoneTunnel.State.STOPPED)
                    }
                    if (rotation != null) check(canRotateLocalClientToken(app))
                    if (provider != null || theme != null || edited.isNotEmpty() || integrations.isNotEmpty() ||
                        rotation != null || requests != null || cloudflareMode != null || historyLimit != null) {
                        persistPhoneSettings(app, theme, provider, chatGpt, cloudflare, integrations, rotation,
                            requestPreferences = requests,
                            cloudflareOAuth = cloudflareOAuth, cloudflareMode = cloudflareMode, historyLimit = historyLimit,
                            localEndpoint = localEndpoint)
                    }
                }, acknowledge = acknowledge)
                resultHandler.post {
                    if (inFlightSettingsApply === operation) inFlightSettingsApply = null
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
                cdp.refreshBackend()
                showScreen(Screen.HOME)
                if (!controllerMetadataReady) readController()
                applyCommittedAppearance()
                operation.successFeedback?.let { showFeedback(it, NativeFeedbackTone.SUCCESS) }
            } else {
                showFeedback(operation.failureFeedback ?: R.string.rc_tunnel_apply_failed, NativeFeedbackTone.ERROR)
                if (savedTunnelInputs == null) readTunnelInputs()
                render()
            }
        }
    }

    private fun applyCommittedAppearance() {
        publishAppearance()
        render()
    }

    /**
     * Reverb separates preview from persistence. The current Control widget factories
     * capture immutable themes, so replace their presentation without recreating this
     * Activity (which would pause/revoke foreground-only sessions). No draft is applied.
     */
    private fun publishAppearance(preserveViewport: Boolean = true) {
        if (publishingAppearance || !::screenFrame.isInitialized) return
        if (savingTunnelConfig || exports.busy || providerSettings.busy) {
            appearancePending = true
            return
        }
        appearancePending = false
        val selected = if (screen == Screen.SETTINGS) themeDraft.displayed(PhoneTheme.mode(this))
            else PhoneTheme.mode(this)
        if (!appearance.select(selected)) return
        retireRouteBack()
        publishingAppearance = true
        try {
            val integrations = providerSettings.retainDraft()
            val transcript = commandTranscript.save()
            val revision = ++appearanceRevision
            val route = screen
            val viewport = if (preserveViewport)
                PhoneAppearanceViewport.capture(controlsScroll, chatGptForm, cloudflareForm, localFields.view, origin, secret) else null
            val permissionViewport = if (preserveViewport && route == Screen.ONBOARDING)
                PhoneAppearanceViewport.capture(onboarding.pageViewport) else null
            val originalOrigin = origin.text.toString()
            val originalSecret = secret.text.toString()
            screenFrame.cancelTransition()
            closeAbout()
            dismissCloudflareRemoval()
            // These owners contain only the replaced presentation or an idle Settings
            // discovery operation. Input admission excludes an in-flight provider apply.
            providerSettings.close()
            closeThemeSettings()
            sharedFilesCard.close()
            onboarding.closeSharedFiles()
            permissionRows.close()
            requestNotificationPermission.close()
            requestOverlayPermission.close()
            tunnelProviderChoice.close()
            cloudflareModeChoice.close()
            quickConnection.close()
            closeAccessSettings()
            chatGptFields.close()
            namedDetails.fields.close()
            localFields.close()
            providerGuide.close()
            historyLimitSetting.close()
            style.refreshAppearance()
            browser?.refreshAppearance()
            buildAppearanceContent(rebinding = true)
            // Keep an existing tab Undo expiry/callback; only its native surface changes.
            tabUndoNotice?.let { notice ->
                if (browserTabUndoRemaining(tabUndoDeadlineElapsed, SystemClock.elapsedRealtime()) == null)
                    hideTabUndo()
                else {
                    notice.close()
                    tabUndoNotice = createTabUndoNotice()
                }
            }
            providerSettings.restoreDraft(integrations)
            origin.setText(originalOrigin)
            secret.setText(originalSecret)
            commandTranscript.restore(transcript)
            // No PhoneSession, PhoneExecution, OwnedCdpSession, draft/value owner, import
            // operation or observer is replaced. Credential bind reuses the same values.
            render()
            viewport?.restore(controlsScroll, chatGptForm, cloudflareForm, localFields.view, origin, secret) {
                appearanceRevision == revision && screen == route
            }
            val targetOnboarding = onboarding
            permissionViewport?.restore(targetOnboarding.pageViewport) {
                !isFinishing && !isDestroyed && appearanceRevision == revision &&
                    screen == Screen.ONBOARDING && onboarding === targetOnboarding &&
                    targetOnboarding.isAttachedToWindow
            }
            ViewCompat.requestApplyInsets(screenFrame)
        } finally {
            publishingAppearance = false
        }
    }

    private fun replaceAppearanceView(previous: View, next: View) {
        val parent = previous.parent as android.view.ViewGroup
        val index = parent.indexOfChild(previous)
        val params = previous.layoutParams
        next.visibility = previous.visibility
        parent.removeView(previous)
        parent.addView(next, index, params)
    }

    private fun restoreAppearanceSession(): Boolean {
        if (!foreground) return false
        val retained = incomingAppearanceSession ?: return false
        incomingAppearanceSession = null
        if (pairing != null) return false
        if (!retained.session.finishAppearanceRecreation(retained.token, sessionPresentation)) return false
        pairing = retained.session
        showReconnectNotice = false
        return true
    }

    private fun renderSettingsActions() {
        if (screen != Screen.SETTINGS) return
        val pending = hasSettingsDraft() || savingTunnelConfig
        settingsHeader.bind(
            theme = headerTheme,
            title = getString(if (firstConnectionSetup) R.string.rc_onboarding_connection_title else R.string.rc_settings_title),
            back = ReverbHeaderAction(getString(if (firstConnectionSetup)
                smallthingz.ui.R.string.onboarding_back else R.string.rc_back_to_control),
                onClick = { backWithinRc() }),
            undo = if (pending) ReverbHeaderAction(
                getString(R.string.rc_settings_undo), ::resetTunnelDraft, enabled = !savingTunnelConfig,
            ) else null,
            apply = ReverbHeaderAction(getString(R.string.rc_settings_apply), ::applyTunnelSettings,
                enabled = settingsApplyAvailable()),
        )
    }

    private fun renderTunnelSettings() {
        val provider = selectedTunnelProvider()
        providerGuide.view.visibility = if (firstConnectionSetup) View.VISIBLE else View.GONE
        if (firstConnectionSetup) providerGuide.bind(provider, selectedCloudflareMode())
        val available = tunnelSettingsAvailable()
        tunnelProviderChoice.bind(getString(R.string.rc_settings_tunnel), tunnelChoices, provider, available,
            settingsEnvironment, disabledReason = if (!available && savedTunnelInputs == null && savedClientToken == null)
                getString(R.string.rc_client_token_loading) else null)
        chatGptForm.visibility = if (tunnelProviderVisible(TunnelProvider.CHATGPT)) View.VISIBLE else View.GONE
        cloudflareForm.visibility = if (tunnelProviderVisible(TunnelProvider.CLOUDFLARE)) View.VISIBLE else View.GONE
        localFields.view.visibility = if (tunnelProviderVisible(TunnelProvider.LOCAL)) View.VISIBLE else View.GONE
        val named = selectedCloudflareMode() == CloudflareConnectionMode.NAMED
        cloudflareSignIn.visibility = if (named) View.VISIBLE else View.GONE
        style.bindButton(cloudflareSignIn, cloudflareSetupAvailable(), label = getString(R.string.rc_cloudflare_sign_in))
        quickConnection.bind(!named && tunnelProviderVisible(TunnelProvider.CLOUDFLARE))
        cloudflareModeChoice.bind(getString(R.string.rc_cloudflare_mode_title), cloudflareModeChoices,
            selectedCloudflareMode(), available, settingsEnvironment)
        // Keep credential drafts for Apply and Undo, but only present managed fields in Named mode.
        val hasNamedValues = tunnelValues.snapshot(TunnelProvider.CLOUDFLARE).any(String::isNotEmpty)
        namedDetails.view.visibility = if (named && hasNamedValues) View.VISIBLE else View.GONE
        style.bindButton(namedDetails.rotate, cloudflareFallbackRotationAvailable(),
            label = getString(R.string.rc_cloudflare_rotate_fallback_credentials))
        val savedNamedConnection = savedTunnelInputs?.get(TunnelProvider.CLOUDFLARE)?.any(String::isNotEmpty) == true
        removeCloudflareButton.visibility = if (named && savedNamedConnection) cloudflareForm.visibility else View.GONE
        style.bindButton(removeCloudflareButton, savedNamedConnection && cloudflareRemovalAvailable(),
            label = getString(R.string.rc_cloudflare_remove))
        bindTunnelCredentials(TunnelProvider.CHATGPT)
        renderClientToken()
        renderSettingsActions()
    }

    private fun ensureTunnelConfigured(expectedLocal: LocalMcpEndpoint? = null, use: () -> Unit) {
        val admission = AtomicBoolean(true)
        val app = applicationContext
        val provider = PhoneTunnel.provider(app)
        controllerStart = admission
        render()
        worker.execute {
            val configured = PhoneTunnel.hasConfiguration(app, provider)
            val localEndpoint = if (configured && provider == TunnelProvider.LOCAL)
                runCatching { TunnelConfigStore(app).localEndpoint() }.getOrNull() else null
            handler.post {
                if (controllerStart !== admission) return@post
                controllerStart = null
                if (!admission.get() || !canStartController(local = true) || provider != PhoneTunnel.provider(app)) {
                    render()
                    return@post
                }
                if (expectedLocal != null && localEndpoint != expectedLocal) {
                    render()
                    return@post
                }
                if (configured && localEndpoint != null && PhoneLocalNetworkAccess.missing(app, localEndpoint)) {
                    if (expectedLocal == null) requestLocalNetworkStart(LocalNetworkStartReceipt.Host(localEndpoint))
                    else showFeedback(R.string.rc_local_network_permission_required, NativeFeedbackTone.ERROR)
                    render()
                } else if (configured) use()
                else {
                    showScreen(Screen.SETTINGS)
                    val message = when (provider) {
                        TunnelProvider.LOCAL -> R.string.rc_local_host_invalid
                        TunnelProvider.CHATGPT -> R.string.rc_tunnel_setup_chatgpt
                        TunnelProvider.CLOUDFLARE -> R.string.rc_cloudflare_setup_oauth
                    }
                    showFeedback(message, NativeFeedbackTone.ERROR)
                    tunnelProviderChoice.doOnLayout { choice ->
                        if (screen == Screen.SETTINGS) choice.requestRectangleOnScreen(Rect(0, 0, 1, choice.height), true)
                    }
                }
            }
        }
    }

    private fun requestLocalNetworkStart(receipt: LocalNetworkStartReceipt) {
        if (!foreground || !hasWindowFocus() || screen != Screen.HOME || localNetworkStartPending != null) return
        localNetworkStartPending = receipt
        if (runCatching { requestPermissions(arrayOf(PhoneLocalNetworkAccess.permission),
                LOCAL_NETWORK_PERMISSION_REQUEST) }.isFailure) {
            localNetworkStartPending = null
            showFeedback(R.string.rc_local_network_permission_required, NativeFeedbackTone.ERROR)
        }
    }

    private fun continueLocalNetworkStart() {
        val receipt = localNetworkStartApproved ?: return
        if (!foreground || !hasWindowFocus()) return
        localNetworkStartApproved = null
        if (screen != Screen.HOME || !canStartController(local = receipt is LocalNetworkStartReceipt.Host)) return
        when (receipt) {
            is LocalNetworkStartReceipt.Host ->
                ensureTunnelConfigured(expectedLocal = receipt.endpoint) { startConfigured(local = true) }
            is LocalNetworkStartReceipt.External -> {
                if (controllerStoreRevision != receipt.revision || origin.text.toString().trim() != receipt.draft ||
                    externalBridge.not() || PhoneLocalNetworkAccess.missingForExternalBridge(this, receipt.address)) return
                if (receipt.profile == null) {
                    // The token remains only in the existing protected user-editable field
                    // during its own OS permission dialog. A changed or retired draft is not replayed.
                    if (externalTokenRevision == receipt.tokenRevision && secret.text.isNotBlank()) startConfigured(local = false)
                    else showFeedback(R.string.rc_local_network_connect_again)
                } else if (controllerForNormalStart(false) == receipt.profile && receipt.profile.origin == receipt.address)
                    startConfigured(local = false)
            }
        }
    }

    private fun retainsExternalPermissionDraft(): Boolean {
        val pending = (localNetworkStartPending ?: localNetworkStartApproved) as? LocalNetworkStartReceipt.External
            ?: return false
        return pending.profile == null && screen == Screen.HOME && !isChangingConfigurations &&
            externalTokenRevision == pending.tokenRevision && controllerStoreRevision == pending.revision &&
            origin.text.toString().trim() == pending.draft && secret.text.isNotBlank()
    }

    private fun retireExternalPermissionDraft() {
        val receipt = (localNetworkStartPending ?: localNetworkStartApproved) as? LocalNetworkStartReceipt.External
        if (receipt != null && receipt.profile == null) {
            localNetworkStartPending = null
            localNetworkStartApproved = null
            secret.text.clear()
        }
    }

    private fun showAbout() {
        if (!foreground || !hasWindowFocus() || isFinishing || isDestroyed || screen != Screen.HOME) return
        if (!runCatching { productHeader.openAbout() }.getOrDefault(false)) {
            closeAbout()
            showFeedback(R.string.rc_about_unavailable)
            render()
        }
    }

    private fun closeAbout() = productHeader.closeAbout()

    private fun permissionSettingsAvailable() = !isFinishing && !isDestroyed && !requestingNotifications &&
        (screen == Screen.ONBOARDING || (screen == Screen.SETTINGS && !exports.busy && !savingTunnelConfig))

    private fun canOpenPermissions() =
        foreground && hasWindowFocus() && !visitingPermissionSettings && permissionSettingsAvailable()

    private fun renderPermissions() {
        val notifications = BridgeAvailabilityService.canNotify(this)
        val accessibility = crossAppPermissionGranted()
        val batteryExempt = batteryOptimization.exempt()
        val shared = SharedFilesAccess.cardState(this)
        sharedFilesCard.bind(shared, permissionSettingsAvailable(), shown = screen == Screen.SETTINGS)
        onboarding.bindSharedFiles(shared, permissionSettingsAvailable())
        permissionRows.bind(notifications, accessibility, batteryExempt, permissionSettingsAvailable(),
            shown = screen == Screen.SETTINGS)
        onboarding.bind(notifications, accessibility, batteryExempt, permissionSettingsAvailable(), !requestingNotifications)
        val footer = when {
            screen == Screen.ONBOARDING -> OnboardingFooterPresentation(
                page = 0, backLabel = getString(smallthingz.ui.R.string.onboarding_back),
                continueLabel = getString(R.string.rc_onboarding_continue),
                backEnabled = false, continueEnabled = !requestingNotifications,
                emphasized = notifications && accessibility == true && batteryExempt == true,
            )
            firstConnectionSetup -> OnboardingFooterPresentation(
                page = 1, backLabel = getString(smallthingz.ui.R.string.onboarding_back),
                continueLabel = getString(R.string.rc_onboarding_connection_later),
                backEnabled = settingsInputsAvailable(),
                continueEnabled = settingsInputsAvailable(),
            )
            else -> null
        }
        screenFrame.bindOnboardingFooter(footer)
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
            .onSuccess { if (screen == Screen.ONBOARDING) onboarding.permissionUiOpened() }
            .onFailure {
                requestingNotifications = false
                if (screen == Screen.ONBOARDING) onboarding.showUnavailable()
                else showFeedback(R.string.rc_cross_app_prerequisite_unavailable)
                render()
            }
    }

    private fun reconcileNotificationPermission() {
        if (requestingNotifications && foreground && !isFinishing && !isDestroyed &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            requestingNotifications = false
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

    private fun openSharedFilesPermission() {
        if (!canOpenPermissions() || SharedFilesAccess.cardState(this) != false) return
        val uri = android.net.Uri.fromParts("package", packageName, null)
        if (Build.VERSION.SDK_INT >= 30) {
            if (!launchPermissionSettings(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri))) {
                openPermissionSettings(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            val missing = SharedFilesAccess.missingLegacy(this)
            if (missing.isNotEmpty()) {
                if (getPreferences(MODE_PRIVATE).getBoolean("requestedLegacyStorage", false) &&
                    missing.none(::shouldShowRequestPermissionRationale)) {
                    openPermissionSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
                } else {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("requestedLegacyStorage", true).apply()
                    requestPermissions(missing.toTypedArray(), SHARED_FILES_REQUEST)
                }
            }
        }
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
            if (it) {
                if (screen == Screen.ONBOARDING) onboarding.permissionUiOpened()
            } else visitingPermissionSettings = false
        }
    }

    private fun showPermissionSettingsUnavailable() {
        if (screen == Screen.ONBOARDING) onboarding.showUnavailable()
        else {
            showFeedback(R.string.rc_cross_app_prerequisite_unavailable)
            render()
        }
    }

    private fun bindCommandTranscript(entries: PhoneCommandSnapshot) {
        commandTranscript.bind(entries)
    }

    private fun render() {
        if (appearancePending && !publishingAppearance) publishAppearance()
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
        val inBrowser = screen == Screen.BROWSER && browser != null
        val inSettings = screen == Screen.SETTINGS
        val inOnboarding = screen == Screen.ONBOARDING
        val inHome = screen == Screen.HOME
        val showTranscript = inHome && running
        val canEdit = !running && !openingController
        val inIntegrations = screen == Screen.INTEGRATIONS
        productHeader.visibility = visible(inHome)
        providerHeader.visibility = visible(inIntegrations)
        providerSettings.view.visibility = visible(inIntegrations)
        settingsHeaderHost.visibility = visible(inSettings)
        settingsHeader.visibility = visible(inSettings && settingsPage == null)
        pageHeaders.forEach { (page, view) -> view.visibility = visible(inSettings && settingsPage == page) }
        pageBodies.forEach { (page, view) -> view.visibility = visible(inSettings && settingsPage == page) }
        if (inHome) {
            productHeader.showApps(LocalApps.isEnabled(this))
            productHeader.showBrowser(browserAvailable && !ControlExports.browserBusy)
        }
        if (inSettings) {
            val appsEnabled = LocalApps.isEnabled(this)
            val canEditBrowser = settingsInputsAvailable() && !ControlExports.browserBusy
            val preferences = readCommittedBrowserContentPreferences(this, browserContentPreferences(this))
            browserChoices.forEach { (row, read) -> style.bindToggle(row, read(preferences), canEditBrowser) }
            pageLinks.values.forEach { it.view.isEnabled = settingsInputsAvailable() }
            manageScripts.view.isEnabled = canEditBrowser
            pinBrowser.view.isEnabled = canEditBrowser && builtInBrowserAvailable()
            defaultBrowser.view.isEnabled = pinBrowser.view.isEnabled
            browserCredentials.view.isEnabled = pinBrowser.view.isEnabled
            browserDropdowns.bindTheme(style.reverbTheme.controls)
            searchChoice.bind(searchOptions(preferences.searchEngine))
            filterInterval.bind(filterOptions())
            searchChoice.view.isEnabled = canEditBrowser
            filterInterval.view.isEnabled = canEditBrowser && preferences.blockAds
            style.bindToggle(localAppsChoice, appsEnabled, settingsInputsAvailable())
            appPermissions.view.isEnabled = appsEnabled && settingsInputsAvailable()
        }
        renderScriptSettings(if (inSettings) settingsPage else null)
        onboarding.visibility = visible(inOnboarding)
        browserHost.visibility = visible(inBrowser)
        val browserPrompt = inBrowser && debugConfirmation
        controlsScroll.visibility = visible((!inBrowser && !inOnboarding && !showTranscript && managerView == null) || browserPrompt)
        commandTranscript.setShown(showTranscript)
        controlsScroll.showBrowserDisclosure(browserPrompt)
        setup.visibility = visible(inHome && !showTranscript)
        screenFrame.showPrimaryAction(inHome)
        browser?.applySafeInsets(screenFrame.browserSafeInsets)
        settingsPanel.visibility = visible(inSettings && settingsPage == null)
        accessSettingsSection.visibility = visible(!firstConnectionSetup)
        normalSettingsSections.visibility = visible(!firstConnectionSetup)
        requestSettingsSection.visibility = visible(!firstConnectionSetup)
        renderRequestSettings()
        renderThemeSettings()
        renderTunnelSettings()
        providerSettings.render()
        bindFeedback()
        exports.renderSettings()
        refreshTunnelFeedback()
        fields.visibility = visible(externalBridge && !running)
        renderPermissions()

        val shizuku = execution.shizukuAccess()
        val capabilities = availability(shizuku)
        val activeTargets = capabilities.sessionTargets(allowed, rootShellOptIn, selectedShizukuUid)
        val unavailable = buildSet {
            if (execution.rootState() == "unavailable") add("root")
            when (capabilities.termuxInstallation) {
                TermuxInstallation.NOT_FOUND, TermuxInstallation.DISABLED, TermuxInstallation.NO_LAUNCH_ACTIVITY -> add("termux")
                TermuxInstallation.UNKNOWN, TermuxInstallation.READY -> Unit
            }
        }
        val requested = buildSet {
            addAll(activeTargets)
            if ("termux" in allowed) add("termux")
            if (rootShellOptIn) add("root")
        }
        val display = displayPhoneTargets(
            PhoneTargetSelection(activeTargets, shizuku.uid.takeIf { capabilities.canOfferShizukuCommands }),
            pairing?.let { PhoneTargetSelection(it.targets, it.admittedShizukuUid) }
                ?: PhoneTargetSelection(emptySet(), null).takeIf { appControlOwned },
            BridgeAvailabilityService.approvedTargetSelection().takeIf { running },
            requested = PhoneTargetSelection(requested, shizuku.uid.takeIf { capabilities.canOfferShizukuCommands }),
            unavailable = unavailable,
        )
        val shizukuTitle = getString(when (display.shizukuUid) {
            ROOT_UID -> R.string.rc_shizuku_mode_root
            ANDROID_SHELL_UID -> R.string.rc_shizuku_mode_shell
            else -> R.string.rc_shizuku_mode_unspecified
        })
        val rootAvailable = execution.rootState() != "unavailable"
        rootShellChoice.visibility = visible(rootAvailable || rootShellOptIn || "root" in display.checked)
        bindTargetChoice("root", rootShellChoice, getString(R.string.rc_main_root), display, canEdit && (rootShellOptIn || (!verifyingRoot && rootAvailable)))
        for ((key, choice) in targetChoices) {
            val offered = when (key) {
                "termux" -> "termux" in allowed || (capabilities.termuxInstallation.installed && !verifyingTermux)
                "shizuku" -> !requestingShizuku && capabilities.canOfferShizukuCommands
                else -> true
            }
            val title = if (key == "shizuku") shizukuTitle else targets.getValue(key)
            bindTargetChoice(key, choice, title, display, canEdit && offered)
        }
        val canStart = activeTargets.isNotEmpty() && tunnelAllowsStart(local = true) &&
            PhoneSession.current == null && !openingController && !targetVerificationPending
        val sessionLabel = when {
            running -> R.string.rc_home_stop
            openingController || targetVerificationPending -> R.string.rc_home_preparing
            else -> R.string.rc_home_start
        }
        bindStartButton(running || canStart, getString(sessionLabel))
        rememberControllerChoice.visibility = visible(!running && externalBridge)
        style.bindToggle(rememberControllerChoice, rememberController, canEdit)
        val termuxSelected = "termux" in allowed && capabilities.canUse("termux")
        val termuxPermitted = termuxSelected && TermuxWorkspace.permitted(this)
        if (termuxPermitted) termuxPermissionNotice = null

        val debugAvailable = browser?.canEnableCdp == true && "android" in allowed &&
            capabilities.canOfferBrowserDebugging && savedBrowserBackend() == BrowserBackend.BUILT_IN
        if (!debugAvailable) debugConfirmation = false
        browser?.onBrowserDebugging = if (inBrowser && (cdp.isEnabled || debugAvailable)) ::toggleDebugging else null
        debuggingPanel.visibility = visible(inBrowser && debugConfirmation)
        updateWindowProtection()
        renderController()
        // Controller metadata and credential reads finish independently after recreation.
        // Deliver a retained Prepared only after both are usable, outside this render stack.
        scheduleCloudflareSetupAttachment()
        screenFrame.transitionTo(when {
            // Both onboarding steps retain one stationary footer; only the page body changes.
            inOnboarding || firstConnectionSetup -> "ONBOARDING"
            inSettings && settingsPage != null -> "SETTINGS_${settingsPage}"
            showTranscript -> "HOME_TRANSCRIPT"
            browserPrompt -> "BROWSER_DISCLOSURE"
            else -> screen.name
        })
        if (!foreground || !hasWindowFocus()) screenFrame.cancelTransition()
        updateRouteBack()
    }

    private fun bindStartButton(enabled: Boolean, label: String) {
        // Preparation disables Start across worker turns. Remember only the keyboard
        // focus displaced by that binding, never an unrelated target or touch focus.
        val capture = !enabled && screen == Screen.HOME && foreground && hasWindowFocus() &&
            startButton.isShown && startButton.isEnabled && startButton.isFocused && !startButton.isInTouchMode &&
            startButton.label.getText() == getString(R.string.rc_home_start)
        style.bindButton(startButton, enabled, primary = true, label = label)
        if (capture) startFocusReturn = StartFocusReturn(startButton, currentFocus)
        val restore = startFocusReturn ?: return
        if (!enabled) return
        startFocusReturn = null
        if (restore.button === startButton && currentFocus === restore.fallback &&
            screen == Screen.HOME && foreground && hasWindowFocus() && !isFinishing && !isDestroyed &&
            startButton.isAttachedToWindow && startButton.isShown && startButton.isEnabled && !startButton.isInTouchMode) {
            startButton.requestFocus()
        }
    }

    private fun bindTargetChoice(key: String, row: NativeToggleRow, title: String, display: PhoneTargetDisplay, enabled: Boolean) {
        val status = when {
            key in display.unavailable -> getString(R.string.browser_unavailable)
            key in display.pending -> getString(R.string.rc_target_pending)
            else -> null
        }
        val pendingTitle = status?.let { getString(R.string.rc_target_state, title, it) }
        val label = targetLabels.getValue(key)
        val text = if (key in display.unavailable || display.showsPendingLabel(key)) requireNotNull(pendingTitle) else title
        if (!text.contentEquals(label.text)) label.text = text
        if (row.contentDescription != pendingTitle) row.contentDescription = pendingTitle
        style.bindToggle(row, key in display.checked, enabled)
    }

    private fun updateWindowProtection() {
        if (protectWhilePaused || clientTokenVisible || tunnelKeysVisible ||
            (screen == Screen.SETTINGS && (hasTunnelInput() || (pairing == null && externalBridge)))) {
            browser?.setPreviewRetentionAllowed(false)
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            browser?.setPreviewRetentionAllowed(true)
        }
    }

    private fun effectiveTargets(): Set<String> = availability().sessionTargets(allowed, rootShellOptIn, selectedShizukuUid)

    private fun renderController() {
        if (!externalBridge) {
            controllerSection.visibility = View.GONE
            return
        }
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
        persistRootPreference(rootPreference().request(enabled))
        if (!enabled) {
            rootProbe.reset()
            execution.cancelRootVerification()
            render()
            return
        }
        verifyRoot()
        render()
    }

    private fun rootPreference(): RootTargetPreference = RootTargetPreference.restore(
        if (selectionPreferences.contains(ROOT_REQUESTED_PREFERENCE))
            selectionPreferences.getBoolean(ROOT_REQUESTED_PREFERENCE, false) else null,
        selectionPreferences.getBoolean(ROOT_SELECTED, false),
    )

    private fun persistRootPreference(preference: RootTargetPreference) {
        rootShellOptIn = preference.requested
        selectionPreferences.edit()
            .putBoolean(ROOT_REQUESTED_PREFERENCE, preference.requested)
            .putBoolean(ROOT_SELECTED, preference.previouslyVerified).apply()
    }

    private fun verifyRoot() {
        if (!rootShellOptIn || verifyingRoot || !foreground || pairing != null ||
            BridgeAvailabilityService.restoringSession() || execution.rootState() == "unavailable") return
        val ticket = rootProbe.begin()
        render()
        execution.verifyRoot rootCheck@ { verification ->
            if (!rootProbe.finish(ticket, verification) || isDestroyed || isFinishing || !rootShellOptIn) return@rootCheck
            if (verification.identity == RootShell.Identity.VERIFIED) {
                persistRootPreference(rootPreference().verified())
            } else {
                showFeedback(verification.displayMessage(this))
            }
            render()
        }
    }

    private fun start(local: Boolean = !externalBridge) {
        if (!controllerMetadataReady && !controllerChanging) { readController(); render(); return }
        if (!canStartController(local)) {
            showFeedback(getString(R.string.rc_main_start_failed))
            render(); return
        }
        if (local) ensureTunnelConfigured { startConfigured(local = true) }
        else {
            val profile = controllerForNormalStart(false)
            val draft = origin.text.toString().trim()
            val address = profile?.origin ?: draft
            if (PhoneLocalNetworkAccess.missingForExternalBridge(this, address)) {
                requestLocalNetworkStart(LocalNetworkStartReceipt.External(address, draft, profile, controllerStoreRevision, externalTokenRevision))
                render()
            } else startConfigured(local = false)
        }
    }

    private fun startConfigured(local: Boolean) {
        val effective = effectiveTargets()
        if (effective.isEmpty()) { render(); return }
        val profile = controllerForNormalStart(local)
        if (profile != null) {
            loadController(local, { admitted -> controllerStore.loadForStart(profile, admitted) }) { saved ->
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
                        showFeedback(R.string.rc_controller_save_failed)
                    } else if (preparedToken === bearer) {
                        val profile = savedController(RememberedControllerKind.ON_DEVICE_MCP)
                        if (profile != null && canStartController(local = true)) {
                            startPairing(effectiveTargets(), mcp = bearer, backgroundController = profile)
                        } else clearPreparation()
                    }
                }
                render()
            } else if (controllerRead == RememberedControllerRead.Unavailable) {
                showFeedback(getString(R.string.rc_main_controller_unavailable)); render(); return
            } else {
                val label = getString(R.string.rc_controller_local)
                loadController(local, { admitted -> controllerStore.loadOrCreateNative(label, admitted) { randomToken() } }) { saved ->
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
            showFeedback(getString(R.string.rc_main_targets_unavailable))
            render()
            return
        }
        val local = mcp != null
        val endpoint = address ?: PhoneRuntimeEndpoints.current.pairOrigin
        if (!local && PhoneLocalNetworkAccess.missingForExternalBridge(this, endpoint)) {
            showFeedback(R.string.rc_local_network_permission_required, NativeFeedbackTone.ERROR)
            render()
            return
        }
        val token = if (local) randomToken() else requireNotNull(bridgeBearer)
        val api = try { PhoneTransport(endpoint, token) }
            catch (e: IllegalArgumentException) { showFeedback(e.localizedMessage); render(); return }
        rememberController = false
        clearPreparation()
        val notificationsMissing = backgroundController != null && !BridgeAvailabilityService.canNotify(this)
        val session = PhoneSession(applicationContext, api, activeTargets, uid, execution, mcp, notificationsMissing)
        check(session.attach(sessionPresentation))
        showReconnectNotice = false
        pairing = session
        secret.text.clear()
        dismissFeedback()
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

    private fun reviewTicket(intent: Intent): String? =
        if (intent.action == BridgeAvailabilityService.INTEGRATION_REVIEW_ACTION)
            intent.getStringExtra(BridgeAvailabilityService.INTEGRATION_REVIEW_TICKET) else null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (this is InstalledWebAppActivity) return
        retireSensitiveBrowserLinks()
        pendingBrowserLinkError = null
        if (intent.action == Intent.ACTION_VIEW) {
            // Android has admitted a new task arrival; an older external
            // tab cannot identify this arrival's previous task.
            browser?.retireExternalReturn()
            receiveBrowserLink(intent)
        } else {
            // An explicit normal relaunch takes over this task, including
            // an ordinary link still awaiting foreground delivery.
            if (intent.action == Intent.ACTION_MAIN || intent.action == OPEN_BROWSER) {
                pendingBrowserLink?.receipt?.retire()
                pendingBrowserLink = null
                pendingBrowserLinkError = null
                browser?.retireExternalReturn()
            }
            setIntent(intent)
        }
        integrationArrival.receive(intent.action == BridgeAvailabilityService.INTEGRATION_REVIEW_ACTION,
            reviewTicket(intent), BridgeAvailabilityService.Companion::takeIntegrationReview)
        if (!uiStopped) pairing?.integrationNotificationChanged()
        if (foreground) {
            handler.post { deliverBrowserLink() }
            attachIntegrationArrivalSession()
            refreshIntegrationApproval()
        }
    }

    private fun attachIntegrationArrivalSession() {
        if (!integrationArrival.marked) {
            attachServiceSession()
            return
        }
        val review = integrationArrival.target ?: return
        if (review.session.integrationReviewAvailable(review.offer)) attachServiceSession(review.session)
    }

    private fun refreshIntegrationApproval() {
        val session = pairing
        integrationArrival.present(session, session?.integrationOffer,
            foreground && hasWindowFocus() && !isFinishing && !isDestroyed,
            PhoneSession::integrationReviewAvailable, integrationApproval::refresh)
    }

    private val oauthConsent: PhoneOAuthConsent by lazy {
        PhoneOAuthConsent(this,
            admitted = { owner -> pairing === owner && foreground && !isFinishing && !isDestroyed },
            decide = { owner, surface, consent, allow ->
                oauthConsent.ownsSurface(owner, surface, consent) &&
                    owner.respondToOAuthConsent(sessionPresentation, this, surface, consent, allow)
            })
    }

    private val sessionPresentation = object : PhoneSession.Presentation {
        override val foreground get() = this@PhoneActivity.foreground
        override fun canPresentIntegrationOffer(session: PhoneSession, offer: PhoneIntegrationOffer) =
            !uiStopped && integrationArrival.canPresent(session, offer)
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
            oauthConsent.pause()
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
            if (pairing === session) refreshIntegrationApproval()
        }

        override fun onOAuthConsentChanged(session: PhoneSession, consent: PendingOAuthConsent?) {
            if (pairing === session) oauthConsent.refresh(session, consent)
        }

        override fun ownsOAuthConsentSurface(session: PhoneSession, surface: View, consent: PendingOAuthConsent): Boolean =
            pairing === session && oauthConsent.ownsSurface(session, surface, consent)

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

    private fun attachServiceSession(expected: PhoneSession? = null) {
        if (pairing != null || !foreground) return
        val session = expected ?: BridgeAvailabilityService.currentSession() ?: PhoneSession.current ?: return
        if (!session.serviceBackedForIntegrationReview() || !session.attach(sessionPresentation)) return
        showReconnectNotice = false
        pairing = session
        dismissFeedback()
    }

    private fun bindFeedback() {
        if (::feedback.isInitialized) feedback.bind(headerTheme,
            foreground && !isFinishing && !isDestroyed, screen,
            bottomClearanceDp = if (screen == Screen.HOME) 104 else 20)
    }

    private fun showFeedback(resourceId: Int, tone: NativeFeedbackTone = NativeFeedbackTone.INFO) =
        showFeedback(getString(resourceId), tone)

    private fun showFeedback(message: CharSequence?, tone: NativeFeedbackTone = NativeFeedbackTone.INFO) {
        if (message.isNullOrBlank() || isFinishing || isDestroyed || !::feedback.isInitialized) return
        feedback.show(message, tone)
    }

    private fun dismissFeedback() {
        if (::feedback.isInitialized) feedback.dismiss()
    }

    private fun dismissFeedback(resourceId: Int) = dismissFeedback(getString(resourceId))

    private fun dismissFeedback(message: CharSequence) {
        if (::feedback.isInitialized) feedback.dismiss(message)
    }

    private fun refreshTunnelFeedback() {
        val current = if (pairing?.mcp == null) null else when (val state = PhoneTunnel.state) {
            PhoneTunnel.State.RETRYING, PhoneTunnel.State.MISSING, PhoneTunnel.State.NOT_CONFIGURED -> state
            else -> null
        }
        if (displayedTunnelError != current) {
            displayedTunnelError?.let { dismissFeedback(it.label(this)) }
            displayedTunnelError = current
            if (current != null) showFeedback(current.label(this))
        }
    }

    private fun refreshBackgroundPresentation() {
        attachIntegrationArrivalSession()
        val recoveryMessage = BridgeAvailabilityService.recoveryMessage().takeIf { pairing == null }
        val previous = displayedRecoveryMessage
        if (recoveryMessage != previous) {
            displayedRecoveryMessage = recoveryMessage
            previous?.let(::dismissFeedback)
            if (recoveryMessage != null) showFeedback(recoveryMessage)
        }
    }

    private fun dispatchVisibleAction(session: PhoneSession, action: PhoneAction, focus: Long, deadline: Long) {
        if (pairing !== session || !session.canUsePresentation(sessionPresentation, action, focus) ||
            SystemClock.elapsedRealtime() >= deadline) {
            session.result(action.id, "cancelled")
            return
        }
        if (action.name == "browser_open_external") {
            val opened = BrowserBackend.openPublicHttps(this, action.browserPackage, action.argument) {
                foreground && hasWindowFocus() && !isFinishing && !isDestroyed && pairing === session &&
                    session.canUsePresentation(sessionPresentation, action, focus) && SystemClock.elapsedRealtime() < deadline
            }
            session.result(action.id, if (opened) "completed" else "unavailable")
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
                if (screen != Screen.SETTINGS || !hasSettingsDraft()) showScreen(Screen.HOME)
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

    private fun receiveBrowserLink(incoming: Intent) {
        pendingBrowserLink?.receipt?.retire()
        val returnMode = externalReturnMode(incoming)
        val raw = incoming.dataString
        val normalized = browserLink(raw)
        val retainedResponse = BrowserIncomingLink.matchesRetainedResponse(raw, normalized) {
            browser?.isRetainedOAuthResponse(it) == true
        }
        val receipt = BrowserIncomingLink.receive(raw, normalized, SystemClock.elapsedRealtime(), retainedResponse)
        pendingBrowserLink = receipt?.let { PendingBrowserArrival(it, returnMode) }
        pendingBrowserLinkError = if (receipt == null) when (BrowserIncomingLink.rejectedEntry(raw, normalized, retainedResponse)) {
            BrowserIncomingLink.RejectedEntry.CALLBACK_NOT_REDIRECT -> R.string.browser_oauth_navigation_not_redirect
            BrowserIncomingLink.RejectedEntry.MALFORMED_AUTHORIZATION -> R.string.browser_oauth_malformed_url
            BrowserIncomingLink.RejectedEntry.UNSUPPORTED_ADDRESS -> R.string.browser_external_link_unsupported
        } else null
        // Do not retain raw sensitive or unsupported Intent data/extras in
        // our Activity or Bundle. The OS owns the original delivered Intent.
        setIntent(retainedBrowserIntent(incoming, normalized, retainedResponse))
        if (receipt == null) {
            if (::feedback.isInitialized && foreground && !isFinishing && !isDestroyed)
                handler.post { deliverBrowserLink() }
            return
        }
        if (receipt?.sensitive == true) handler.postDelayed({
            if (pendingBrowserLink?.receipt === receipt) {
                pendingBrowserLink = null
                receipt.retire()
                if (foreground && !isFinishing && !isDestroyed)
                    showFeedback(R.string.browser_google_auth_expired)
            }
            if (reviewingGoogleBrowserLink === receipt) {
                retireIncomingGoogleReview(receipt)
                if (foreground && !isFinishing && !isDestroyed)
                    showFeedback(R.string.browser_google_auth_expired)
            }
        }, receipt.remaining(SystemClock.elapsedRealtime()))
    }

    private fun retireSensitiveBrowserLinks() {
        pendingBrowserLink?.takeIf { it.receipt.sensitive }?.let {
            pendingBrowserLink = null
            it.receipt.retire()
        }
        reviewingGoogleBrowserLink?.let(::retireIncomingGoogleReview)
    }

    private fun retireIncomingGoogleReview(receipt: BrowserIncomingLink) {
        if (reviewingGoogleBrowserLink !== receipt) return
        reviewingGoogleBrowserLink = null
        receipt.retire()
        browser?.retireIncomingGoogleAuthorization(receipt)
    }

    private fun deliverBrowserLink() {
        if (pendingBrowserLink == null && pendingBrowserLinkError == null) return
        if (!foreground || !hasWindowFocus() || screen !in setOf(Screen.HOME, Screen.BROWSER) ||
            ControlExports.browserBusy || isFinishing || isDestroyed) return
        pendingBrowserLinkError?.let {
            pendingBrowserLinkError = null
            showFeedback(it)
            return
        }
        val arrival = pendingBrowserLink ?: return
        val receipt = arrival.receipt
        pendingBrowserLink = null
        val now = SystemClock.elapsedRealtime()
        if (receipt.kind == BrowserIncomingLink.Kind.INVALID_GOOGLE || !receipt.live(now)) {
            receipt.retire()
            showFeedback(R.string.browser_google_auth_expired)
            return
        }
        if (receipt.kind == BrowserIncomingLink.Kind.GOOGLE) {
            val target = openBrowser()
            if (target == null) {
                receipt.retire()
                showFeedback(R.string.browser_unavailable)
                return
            }
            reviewingGoogleBrowserLink = receipt
            target.offerIncomingGoogleAuthorization(receipt,
                admitted = {
                    reviewingGoogleBrowserLink === receipt && browser === target && screen == Screen.BROWSER &&
                        foreground && !ControlExports.browserBusy && !isFinishing && !isDestroyed
                },
                retired = {
                    if (reviewingGoogleBrowserLink === receipt) reviewingGoogleBrowserLink = null
                    receipt.retire()
                })
            return
        }
        val url = receipt.takeNavigation(now) ?: return
        val target = openBrowser()
        if (target == null) showFeedback(R.string.browser_unavailable)
        else target.openIncomingLink(url, arrival.returnMode)
    }

    private fun openBrowser(restoreTabs: Boolean = true): PhoneBrowserView? {
        if (this is InstalledWebAppActivity && installedApp == null) return null
        if (!builtInBrowserAvailable()) return null
        ControlExports.markBrowserStarted()
        val view = browser ?: PhoneBrowserView(
            this, style, closedBrowserTab,
            onTabClosed = ::showTabUndo,
            onReopenClosedTab = ::reopenClosedTab,
            dismissTabUndo = ::hideTabUndo,
            onTabCountChanged = ::render,
        ).also {
            browser = it
            val owner = it
            if (intent.action == OPEN_BROWSER || this is InstalledWebAppActivity) owner.onLastBlankBack = { finish() }
            owner.onExternalBack = { mode ->
                if (browser === owner && screen == Screen.BROWSER && !isFinishing && !isDestroyed) {
                    if (intent.action == Intent.ACTION_VIEW) setIntent(Intent(Intent.ACTION_MAIN))
                    // The admitted launch (not the current Activity's root
                    // status or mutable Intent) determines the task return.
                    when (mode) {
                        BrowserExternalReturnMode.SAME_TASK -> finish()
                        BrowserExternalReturnMode.SEPARATE_TASK ->
                            if (!moveTaskToBack(true)) showFeedback(R.string.browser_return_app_unavailable)
                    }
                }
            }
            owner.onControlHome = {
                if (browser === owner && screen == Screen.BROWSER && !isFinishing && !isDestroyed) {
                    owner.onLastBlankBack = null
                    owner.retireExternalReturn()
                    if (browserShortcut) setIntent(Intent(intent).setAction(Intent.ACTION_MAIN).setData(null))
                    showScreen(Screen.HOME)
                }
            }
            it.onFeedback = { message ->
                if (browser === owner && screen == Screen.BROWSER && !isFinishing && !isDestroyed) showFeedback(message)
            }
            it.onFeedbackRetired = {
                if (browser === owner && screen == Screen.BROWSER) dismissFeedback()
            }
            it.onBackTargetChanged = {
                if (browser === owner && screen == Screen.BROWSER) recheckRouteBack()
            }
            it.applySafeInsets(screenFrame.browserSafeInsets)
            it.setPreviewRetentionAllowed(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            it.setBrowserForeground(foreground)
            if (this is InstalledWebAppActivity) it.standalone = installedApp
            else it.connectTabStore(restoreTabs)
            it.attachToBrowserHost(browserHost)
        }
        showScreen(Screen.BROWSER)
        return view
    }

    private fun showTabUndo() {
        hideTabUndo()
        if (!foreground || !closedBrowserTab.available) return
        val accessibility = getSystemService(AccessibilityManager::class.java)
        val timeout = if (Build.VERSION.SDK_INT >= 29 && accessibility != null) {
            accessibility.getRecommendedTimeoutMillis(5000,
                AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
        } else 5000
        browserTabUndoDeadline(SystemClock.elapsedRealtime(), timeout.toLong())?.let(::attachTabUndo)
    }

    private fun attachTabUndo(deadline: Long) {
        val remaining = browserTabUndoRemaining(deadline, SystemClock.elapsedRealtime()) ?: return
        if (!foreground || !closedBrowserTab.available || tabUndoNotice != null) return
        tabUndoDeadlineElapsed = deadline
        tabUndoNotice = createTabUndoNotice()
        // Only track layout while the transient notice exists: the browser toolbar can
        // slide, the overview dock can wrap, and the navigation/IME inset can change.
        screenContent.viewTreeObserver.let { observer ->
            tabUndoLayoutObserver = observer
            observer.addOnGlobalLayoutListener(tabUndoLayoutListener)
        }
        handler.postDelayed(dismissTabUndo, remaining)
    }

    private fun restoreRetainedTabUndo() {
        pausedTabUndoDeadline = null
        val retained = incomingTabUndo.also { incomingTabUndo = null } ?: return
        if (!foreground || !builtInBrowserAvailable() || ControlExports.browserBusy || pairing != null ||
            integrationArrival.marked || pendingBrowserLink != null || (screen != Screen.HOME && screen != Screen.BROWSER) ||
            browserTabUndoRemaining(retained.deadline, SystemClock.elapsedRealtime()) == null ||
            !closedBrowserTab.restoreTransferred(retained.entry)) return
        attachTabUndo(retained.deadline)
    }

    private fun createTabUndoNotice(): ReverbBrowserChromeUndoNotice {
        lateinit var notice: ReverbBrowserChromeUndoNotice
        notice = ReverbBrowserChromeUndoNotice(
            this, headerTheme, getString(R.string.browser_tab_closed),
            getString(R.string.browser_undo_close_tab),
            onUndo = {
                if (tabUndoNotice === notice) {
                    if (browserTabUndoRemaining(tabUndoDeadlineElapsed, SystemClock.elapsedRealtime()) == null)
                        hideTabUndo()
                    else reopenClosedTab()
                }
            },
            onDismiss = { if (tabUndoNotice === notice) hideTabUndo() },
        )
        notice.attachToContentHost(screenContent, tabUndoObstruction())
        return notice
    }

    private fun tabUndoObstruction(): Int = if (screen == Screen.HOME) {
        screenFrame.primaryActionDock.height + screenFrame.browserSafeInsets.bottom
    } else browser?.tabUndoBottomInset ?: screenFrame.browserSafeInsets.bottom

    private fun updateTabUndoPlacement() {
        tabUndoNotice?.updateBottomObstruction(tabUndoObstruction())
    }

    private fun hideTabUndo() {
        handler.removeCallbacks(dismissTabUndo)
        tabUndoDeadlineElapsed = null
        pausedTabUndoDeadline = null
        val notice = tabUndoNotice
        tabUndoNotice = null
        tabUndoLayoutObserver?.let { if (it.isAlive) it.removeOnGlobalLayoutListener(tabUndoLayoutListener) }
        tabUndoLayoutObserver = null
        notice?.close()
    }

    private fun reopenClosedTab() {
        if (!foreground || !hasWindowFocus() || !closedBrowserTab.available || ControlExports.browserBusy || !builtInBrowserAvailable() ||
            (screen != Screen.HOME && screen != Screen.BROWSER)) return
        hideTabUndo()
        openBrowser()?.reopenClosedTab()
    }

    private fun closeBrowser() {
        val view = browser ?: return
        if (screen == Screen.BROWSER) retireRouteBack()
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
        oauthConsent.close()
        reviewing = null
        cdp.disable()
        cancelTermuxProbe(invalidate = verifyingTermux)
        val unobservedBrowserInput = browser?.invalidateSharedPage() == true
        hideClientToken()
        secret.text.clear()
        val recoveryMessage = BridgeAvailabilityService.recoveryMessage()?.takeIf { message.isEmpty() }
        displayedRecoveryMessage = recoveryMessage
        if (recoveryMessage != null) showFeedback(recoveryMessage) else showFeedback(message)
        refreshDeferredRequestedTargets()
        render()
        if (session?.active == true && pendingReview != null) {
            session.result(pendingReview.id, if (unobservedBrowserInput) "unknown" else "cancelled")
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The activation's Enter UP may follow the disabling render; it is not
        // subsequent navigation. A later DOWN withdraws before its target handles it.
        if (event.action == KeyEvent.ACTION_DOWN) startFocusReturn = null
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_SCROLL) {
            startFocusReturn = null
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_SCROLL) {
            startFocusReturn = null
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) {
            startFocusReturn = null
            retireRouteBack()
        }
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::execution.isInitialized) refreshIntegrationApproval()
        if (hasFocus && ::execution.isInitialized && foreground && !isDestroyed) {
            reconcileNotificationPermission()
            visitingPermissionSettings = false
            if (!controllerMetadataReady && !controllerChanging) readController()
            restoreAppearanceSession()
            attachIntegrationArrivalSession()
            pairing?.appControlReadinessChanged()
            refreshIntegrationApproval()
            providerSettings.refresh(force = true)
            refreshRequestedTargets()
            render()
            continueLocalNetworkStart()
            requestFirstRunNotifications()
            deliverBrowserLink()
        }
        if (!hasFocus) {
            pairing?.markAppControlSettingsVisitAway(sessionPresentation)
            if (::chatGptFields.isInitialized && ::namedDetails.isInitialized) hideTunnelCredentials()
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

    internal fun requestCenteralScriptSyncPermission(): Boolean {
        if (!foreground || screen != Screen.SETTINGS || settingsPage != SettingsPage.SYNC || isFinishing || isDestroyed)
            return false
        return runCatching { requestPermissions(arrayOf(
            dev.aicore.app.phone.browser.CenteralPortableClient.PERMISSION), CENTERAL_SCRIPT_SYNC_PERMISSION_REQUEST) }.isSuccess
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        integrationArrival.childReturned()
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCAL_NETWORK_PERMISSION_REQUEST) {
            val receipt = localNetworkStartPending
            localNetworkStartPending = null
            if (receipt != null && !isFinishing && !isDestroyed) {
                val granted = permissions.singleOrNull() == PhoneLocalNetworkAccess.permission &&
                    grantResults.singleOrNull() == PackageManager.PERMISSION_GRANTED &&
                    checkSelfPermission(PhoneLocalNetworkAccess.permission) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    localNetworkStartApproved = receipt
                    continueLocalNetworkStart()
                } else showFeedback(R.string.rc_local_network_permission_required, NativeFeedbackTone.ERROR)
                render()
            }
            return
        }
        if (requestCode == CENTERAL_SCRIPT_SYNC_PERMISSION_REQUEST) {
            if (!isFinishing && !isDestroyed) {
                val granted = permissions.singleOrNull() == dev.aicore.app.phone.browser.CenteralPortableClient.PERMISSION &&
                    grantResults.singleOrNull() == PackageManager.PERMISSION_GRANTED
                scriptManager.centeralPermissionResult(granted, ::refreshScripts)
            }
            return
        }
        if (requestCode == SHARED_FILES_REQUEST) {
            if (!isFinishing && !isDestroyed) render()
            return
        }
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
        if (requestCode != TERMUX_PERMISSION_REQUEST || isFinishing || isDestroyed || "termux" !in allowed) return
        if (permissions.isNotEmpty() && permissions.singleOrNull() != TermuxWorkspace.permission) return
        termuxPermissionNotice = when {
            grantResults.isEmpty() -> TermuxPermissionNotice.CANCELLED
            permissions.size != 1 || grantResults.size != 1 -> return
            grantResults[0] == PackageManager.PERMISSION_GRANTED -> null
            grantResults[0] == PackageManager.PERMISSION_DENIED -> TermuxPermissionNotice.DENIED
            else -> return
        }
        if (termuxPermissionNotice == null) checkTermux(requestAccess = false)
        else {
            showFeedback(when (termuxPermissionNotice) {
                TermuxPermissionNotice.CANCELLED -> R.string.rc_termux_permission_cancelled
                else -> if (shouldShowRequestPermissionRationale(TermuxWorkspace.permission))
                    R.string.rc_termux_permission_denied else R.string.rc_termux_permission_settings
            })
            render()
        }
    }

    @Suppress("DEPRECATION")
    internal fun launchBrowserFilePicker(intent: Intent, onResult: (Int, Intent?) -> Unit): AutoCloseable? {
        if (!foreground || screen != Screen.BROWSER || isFinishing || isDestroyed || browserFilePicker != null) return null
        val requestCode = BROWSER_FILE_PICKER_PREFIX or (nextBrowserPickerCode.getAndIncrement() and BROWSER_FILE_PICKER_MASK)
        val transport = BrowserFilePickerTransport(requestCode, onResult)
        browserFilePicker = transport
        val cancellation = AutoCloseable { retireBrowserFilePicker(transport) }
        if (runCatching { startActivityForResult(intent, requestCode) }.isFailure) {
            cancellation.close()
            return null
        }
        return cancellation
    }

    /** Retire only this launch; old handles cannot clear a replacement or retain its callback. */
    private fun retireBrowserFilePicker(transport: BrowserFilePickerTransport): ((Int, Intent?) -> Unit)? {
        if (browserFilePicker === transport) browserFilePicker = null
        return transport.callback.also { transport.callback = null }
    }

    @Deprecated("Uses the platform Activity document picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        integrationArrival.childReturned()
        super.onActivityResult(requestCode, resultCode, data)
        if ((requestCode and BROWSER_FILE_PICKER_MASK.inv()) == BROWSER_FILE_PICKER_PREFIX) {
            val request = browserFilePicker?.takeIf { it.requestCode == requestCode } ?: return
            val callback = retireBrowserFilePicker(request)
            if (!isFinishing && !isDestroyed) callback?.invoke(resultCode, data)
            return
        }
        if (integrationApproval.onActivityResult(requestCode, resultCode)) return
        if (providerSettings.onActivityResult(requestCode, resultCode)) return
        exports.onActivityResult(requestCode, resultCode, data)
    }

    override fun onStart() {
        super.onStart()
        val packages = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, appPackagesChanged, packages, ContextCompat.RECEIVER_NOT_EXPORTED)
        uiStopped = false
        pairing?.integrationNotificationChanged()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        integrationArrival.userLeaving()
        retireExternalPermissionDraft()
    }

    override fun onStop() {
        retireExternalPermissionDraft()
        integrationArrival.stopped(isChangingConfigurations)
        unregisterReceiver(appPackagesChanged)
        termuxPackageTransition.receiverGap()
        // A replacement may have occurred while the receiver was unregistered.
        // Retain the request but not an Activity-local proof across that gap.
        if (termuxVerified || verifyingTermux) cancelTermuxProbe()
        super.onStop()
        uiStopped = true
        pairing?.integrationNotificationChanged()
        // A paused/unfocused floating window can still be visible. Release disposable artwork
        // only once this Activity is hidden, keeping tabs, drafts and the live service intact.
        browser?.trimBackgroundResources()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (uiStopped && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            browser?.trimBackgroundResources()
            // The process-hidden signal covers Activities; retain grain for an independently
            // owned request overlay, including an overlay whose removal has not been confirmed.
            if (!AgentRequests.retainsUiWindow()) smallthingz.ui.graphics.NoiseTexture.releaseUiResources()
        }
    }

    override fun onResume() {
        super.onResume()
        val wasMarked = integrationArrival.marked
        integrationArrival.resume()
        if (wasMarked && !integrationArrival.marked) {
            setIntent(Intent(this, PhoneActivity::class.java))
            pairing?.integrationNotificationChanged()
        }
        foreground = true
        if (phoneActionUnlocked() && !firstConnectionSetup && ::appsRepositorySettings.isInitialized) {
            appsRepositorySettings.onResume()
            scriptManager.onResume(::refreshScripts,::scriptsForegroundEligible)
            BrowserFilters.start(applicationContext)
        }
        protectWhilePaused = false
        reconcileNotificationPermission()
        bindFeedback()
        if (showReconnectNotice) {
            showReconnectNotice = false
            showFeedback(R.string.rc_session_reconnect)
        }
        visitingPermissionSettings = false
        exports.onResume()
        if (screen == Screen.SETTINGS && savedTunnelInputs == null && !savingTunnelConfig && !exports.busy) readTunnelInputs()
        providerSettings.refresh(force = screen == Screen.INTEGRATIONS)
        val retainedAppearanceSession = restoreAppearanceSession()
        refreshBackgroundPresentation()
        refreshIntegrationApproval()
        if (!retainedAppearanceSession && pairing?.let { !it.staysConnectedWithoutActivity() } == true) {
            showReconnectNotice = true
            revoke(getString(R.string.rc_session_left_foreground))
        }
        pairing?.integrationHostResumed(sessionPresentation)
        pairing?.refreshOAuthConsent(sessionPresentation)
        pairing?.appControlReadinessChanged()
        browser?.setBrowserForeground(true)
        if (pendingBrowserLink != null || pendingBrowserLinkError != null) handler.post { deliverBrowserLink() }
        if (!integrationArrival.marked) BridgeAvailabilityService.resume(this, worker) {
            foreground && !isFinishing && !isDestroyed && !integrationArrival.marked
        }
        refreshShizukuRequest()
        if (!controllerMetadataReady && !controllerChanging) readController()
        refreshRequestedTargets()
        render()
        continueLocalNetworkStart()
        restoreRetainedTabUndo()
        requestFirstRunNotifications()
        settingsApplyOperation?.let(::observeSettingsApply)
        attachCloudflareSetup()
    }
    override fun onPause() {
        deferredTargetRefresh.retire()
        retireSensitiveBrowserLinks()
        startFocusReturn = null
        retireRouteBack()
        detachCloudflareSetup()
        if (::feedback.isInitialized) feedback.bind(headerTheme, false, screen)
        dismissCloudflareRemoval()
        screenFrame.cancelTransition()
        pairing?.markAppControlSettingsVisitAway(sessionPresentation)
        if(scriptManagerDelegate.isInitialized())scriptManager.onPause()
        foreground = false
        oauthConsent.pause()
        pairing?.refreshOAuthConsent(sessionPresentation)
        // Framework relaunch marks isChangingConfigurations before pausing.
        // A normal background pause must not become eligible merely because
        // an unrelated configuration change follows while already hidden.
        val retainedDeadline = tabUndoDeadlineElapsed.takeIf { isChangingConfigurations &&
            tabUndoNotice != null && browserTabUndoRemaining(it, SystemClock.elapsedRealtime()) != null }
        hideTabUndo()
        pausedTabUndoDeadline = retainedDeadline
        integrationApproval.pause()
        settingsApplyOperation?.detach(this)
        settingsBackConfirmation.reset()
        settingsHeader.clearPendingCue()
        dismissSettingsDiscardWarning()
        providerSettings.onPause()
        exports.dismissConfirmation()
        browser?.setBrowserForeground(false)
        cancelControllerStart()
        protectWhilePaused = clientTokenVisible || secret.text.isNotEmpty() || hasTunnelInput() || tunnelKeysVisible
        hideClientToken()
        if (!retainsExternalPermissionDraft()) secret.text.clear()
        hideTunnelCredentials()
        cdp.disable()
        if (pairing?.let { !it.staysConnectedWithoutActivity() } == true) {
            showReconnectNotice = true
            revoke(getString(R.string.rc_session_left_foreground))
        } else render()
        super.onPause()
    }

    override fun onDestroy() {
        if(scriptManagerDelegate.isInitialized())scriptManager.onPause()
        deferredTargetRefresh.retire()
        retireSensitiveBrowserLinks()
        startFocusReturn = null
        retireRouteBack()
        detachCloudflareSetup()
        if (!isChangingConfigurations) discardCloudflareSetup()
        if (::feedback.isInitialized) feedback.close()
        dismissCloudflareRemoval()
        incomingAppearanceSession = null
        incomingTabUndo = null
        pausedTabUndoDeadline = null
        screenFrame.cancelTransition()
        screenFrame.closeOnboardingFooter()
        browserPermissionResult = null
        browserFilePicker?.let(::retireBrowserFilePicker)
        closeAbout()
        settingsApplyOperation?.detach(this)
        settingsHeader.clearPendingCue()
        providerSettings.close()
        integrationApproval.close()
        oauthConsent.close()
        screen = Screen.HOME
        cancelControllerStart()
        val retainExecution = PhoneSession.current?.retainExecutionAfterDestroy(execution) == true
        pairing?.let { session ->
            val transfersAppearance = isChangingConfigurations && appearanceSession?.let {
                it.session === session && session.ownsAppearanceRecreation(it.token, sessionPresentation)
            } == true
            if (session.backgroundActive() || transfersAppearance) session.detach(sessionPresentation) else session.stop("")
        }
        cancelTermuxProbe()
        if (verifyingRoot) {
            rootProbe.reset()
            execution.cancelRootVerification()
        }
        appControlObserver?.close()
        commandObserver?.close()
        backgroundObserver?.close()
        exports.close()
        closeThemeSettings()
        sharedFilesCard.close()
        onboarding.closeSharedFiles()
        permissionRows.close()
        requestNotificationPermission.close()
        requestOverlayPermission.close()
        tunnelProviderChoice.close()
        cloudflareModeChoice.close()
        quickConnection.close()
        closeAccessSettings()
        chatGptFields.close()
        namedDetails.fields.close()
        localFields.close()
        providerGuide.close()
        tunnelValues.clear()
        revealedTunnelFields.clear()
        clientTokenDraft.discard()
        savedTunnelInputs = null
        savedCloudflareOAuth = null
        savedClientToken = null
        tunnelRestoration.discard()
        historyLimitSetting.close()
        clearPreparation()
        hideTabUndo()
        closedBrowserTab.clear()
        closeBrowser()
        if (!retainExecution) execution.close()
        super.onDestroy()
    }

    internal companion object {
        const val OPEN_BROWSER = "app.smallthingz.control.OPEN_BROWSER"
        private const val REVIEW_ARRIVAL = "integration_review_arrival"
        private const val REVIEW_TICKET = "integration_review_arrival_ticket"
        const val TERMUX_PERMISSION_REQUEST = 11
        private const val BACKGROUND_NOTIFICATION_REQUEST = 12
        private const val BROWSER_PERMISSION_REQUEST = 13
        private const val CENTERAL_SCRIPT_SYNC_PERMISSION_REQUEST = 14
        private const val LOCAL_NETWORK_PERMISSION_REQUEST = 15
        private const val BROWSER_FILE_PICKER_PREFIX = 0x2000
        private const val BROWSER_FILE_PICKER_MASK = 0x1fff
        private val nextBrowserPickerCode = AtomicInteger()
        private const val ONBOARDING_COMPLETE = "complete"
        private const val SHARED_FILES_REQUEST = 4872
        const val TERMUX_PERMISSION_NOTICE = "rc.setup.termuxPermissionNotice"
        const val SELECTED_TARGETS = "rc.setup.selectedTargets"
        private const val SELECTED_SHIZUKU_UID = "rc.setup.selectedShizukuUid"
        const val SETTINGS_PAGE = "rc.settingsPage"
        const val SETTINGS_OPEN = "rc.settingsOpen"
        const val INTEGRATIONS_OPEN = "rc.integrationsOpen"
        private const val INTEGRATIONS_ACCESSIBILITY_RETURN = "rc.integrationsAccessibilityReturn"
        const val ROOT_SELECTED = "rc.rootSelected"
        const val RECONNECT_AFTER_FOREGROUND_SESSION = "rc.foregroundSession.showReconnectNotice"
        @Volatile var controllerStoreRevision = 0L
        private var inFlightSettingsApply: SettingsApplyOperation? = null
        private var clientTokenGeneration = 0L
        val worker: ExecutorService = newIdleSerialWorker()
        val random = SecureRandom()
        fun randomToken(bytes: Int = 32) = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
