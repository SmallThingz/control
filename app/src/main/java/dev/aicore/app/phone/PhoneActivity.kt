package dev.aicore.app.phone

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
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.aicore.app.phone.browser.PhoneBrowserView
import dev.aicore.app.R
import dev.aicore.app.phone.browser.cdp.OwnedCdpSession
import dev.aicore.app.phone.crossapp.CrossAppConsent
import dev.aicore.app.phone.crossapp.CrossAppSelection
import dev.aicore.app.phone.crossapp.CrossAppSessionService
import dev.aicore.app.phone.crossapp.CrossAppStatus
import dev.aicore.app.phone.crossapp.NativeCrossAppTransport
import smallthingz.ui.components.*
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** All action execution and all changes to the visible pairing are confined to the main thread. */
class PhoneActivity : Activity() {
    private class Pairing(var api: PhoneTransport, val targets: Set<String>, val address: String, val shizukuCommandUid: Int?) {
        val active = AtomicBoolean(true)
        // Accessed only on the serialized transport worker.
        var session: String? = null
        var ownsBridge = false
        var workspaceUnknownSupported = false
        var rootShellSupported = false
        var tunnelState: PhoneTunnel.State? = null
    }

    private enum class Screen { HOME, SETTINGS, BROWSER }
    private enum class TermuxPermissionNotice { DENIED, CANCELLED }

    private val handler = Handler(Looper.getMainLooper())
    private var pairing: Pairing? = null
    private var pending: PhoneAction? = null
    private var pendingShellUid: Int? = null
    private var reviewing: PhoneAction? = null
    private var foreground = false
    private var focusGeneration = 0L
    private var clientToken: McpBearer? = null
    private var preparedToken: McpBearer? = null
    private var editingMcpToken = false
    private var adbOffer: AdbSetupOffers.Offer? = null
    private val adbExpiry = Runnable { cancelAdbSetup(R.string.rc_adb_expired); render() }
    private var protectWhilePaused = false
    private var showReconnectNotice = false
    private var browser: PhoneBrowserView? = null
    private var appControlExpanded = false
    private var appControlApp: CrossAppSelection? = null
    private var appControlObserver: AutoCloseable? = null
    private var appChooser: NativeFloatingDialog? = null
    private val controllerStore by lazy { RememberedControllerStore(applicationContext) }
    private var controllerRead: RememberedControllerRead<RememberedControllerProfile>? = null
    private var controllerReadRevision = -1L
    private var controllerPeekRevision = -1L
    private val controllerMetadataReady get() = controllerRead != null && controllerReadRevision == controllerStoreRevision
    private var controllerStart: AtomicBoolean? = null
    private var controllerRevision = 0L
    private var controllerChanging = false
    private var controllerMessage = 0
    private var rememberController = false
    private val selectionPreferences by lazy { getSharedPreferences("rc.target-selection", MODE_PRIVATE) }
    private var rootShellOptIn = false
    private var verifyingRoot = false
    private lateinit var rootShellChoice: NativeToggleRow
    private lateinit var backgroundChoice: NativeToggleRow
    private lateinit var approvalGroup: View
    private lateinit var controlsScroll: ControlsScroll
    private lateinit var header: View
    private lateinit var headerTitle: TextView
    private lateinit var headerBack: View
    private lateinit var settingsButton: View
    private lateinit var browserButton: View
    private lateinit var settingsPanel: View
    private lateinit var exports: ControlExports
    private lateinit var exportButtons: Map<ControlExports.Kind, NativeMaterialButtonView>
    private lateinit var exportNote: TextView
    private lateinit var themeSelector: NativeThemeSelector
    private lateinit var tunnelProviderChoice: NativeSegmentedChoice
    private lateinit var cloudflareForm: View
    private lateinit var cloudflareToken: NativeTextField
    private lateinit var cloudflareSave: NativeMaterialButtonView
    private lateinit var tunnelSettingsNote: TextView
    private var savingTunnelConfig = false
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
    private val targets = linkedMapOf("termux" to "Termux", "android" to "Android", "shizuku" to "Shizuku")
    private lateinit var execution: PhoneExecution
    private lateinit var cdp: OwnedCdpSession
    private lateinit var shizukuButton: View
    private lateinit var shizukuNote: TextView
    private var debugConfirmation = false
    private lateinit var startButton: NativeMaterialButtonView
    private lateinit var fields: LinearLayout
    private lateinit var termuxAccess: View
    private lateinit var termuxNote: TextView
    private var termuxPermissionNotice: TermuxPermissionNotice? = null
    private lateinit var origin: EditText
    private lateinit var secret: EditText
    private lateinit var status: TextView
    private lateinit var approval: LinearLayout
    private lateinit var summary: TextView
    private var tokenOptionsExpanded = false
    private lateinit var tokenDisclosure: NativeMaterialButtonView
    private lateinit var tokenOptions: LinearLayout
    private lateinit var prepare: NativeMaterialButtonView
    private lateinit var supply: View
    private lateinit var suppliedTokenForm: View
    private lateinit var suppliedTokenField: NativeLabeledTextField
    private lateinit var discard: View
    private lateinit var reveal: NativeMaterialButtonView
    private lateinit var credential: TextView
    private lateinit var copyCredential: View
    private lateinit var browserHost: FrameLayout
    private lateinit var appControlEntry: NativeSettingsRow
    private val appControlEntryIcon by lazy { getDrawable(R.drawable.rc_app_control)?.mutate() }
    private lateinit var appControlPanel: LinearLayout
    private lateinit var appControlNote: TextView
    private lateinit var appControlPermission: NativeMaterialButtonView
    private lateinit var appControlChoose: NativeMaterialButtonView
    private lateinit var appControlStart: NativeMaterialButtonView
    private lateinit var appControlOpen: View
    private lateinit var rememberControllerChoice: NativeChip
    private lateinit var controllerNote: TextView
    private lateinit var forgetControllerButton: NativeMaterialButtonView

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(PhoneTheme.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        exports = ControlExports(this, savedInstanceState, ::closeBrowser, { preparedToken?.value }, ::render)
        PhoneTunnel.initialize(this)
        showReconnectNotice = savedInstanceState?.getBoolean(RECONNECT_AFTER_FOREGROUND_SESSION) == true
        tokenOptionsExpanded = savedInstanceState?.getBoolean(TOKEN_OPTIONS_EXPANDED) == true
        screen = if (savedInstanceState?.getBoolean(SETTINGS_OPEN) == true) Screen.SETTINGS else Screen.HOME
        val savedTermuxPermissionNotice = savedInstanceState?.getString(TERMUX_PERMISSION_NOTICE)
        termuxPermissionNotice = TermuxPermissionNotice.entries.firstOrNull { it.name == savedTermuxPermissionNotice }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = resources.getBoolean(R.bool.rc_light_bars)
            isAppearanceLightNavigationBars = resources.getBoolean(R.bool.rc_light_bars)
        }
        title = getString(R.string.app_name)
        val body = column().apply { setBackgroundColor(style.componentPalette.surface) }
        ViewCompat.setOnApplyWindowInsetsListener(body) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        header = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPaddingRelative(dp(12), 0, dp(8), 0)
            headerBack = style.icon(R.drawable.rc_back, getString(R.string.rc_back_to_control)) { showScreen(Screen.HOME) }
            addView(headerBack, LinearLayout.LayoutParams(dp(48), dp(48)))
            headerTitle = style.text(getString(R.string.app_name), heading = true)
            addView(headerTitle, LinearLayout.LayoutParams(0, -2, 1f))
            browserButton = style.icon(R.drawable.rc_browser, "Browser") {
                if (!ControlExports.browserBusy) openBrowser()
            }
            addView(browserButton, LinearLayout.LayoutParams(dp(48), dp(48)))
            settingsButton = style.icon(R.drawable.rc_settings, getString(R.string.rc_settings_title)) { showScreen(Screen.SETTINGS) }
            addView(settingsButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        body.addView(header)
        val panel = column().apply { setPaddingRelative(dp(16), dp(8), dp(16), dp(16)) }
        controlsScroll = ControlsScroll(this).apply { addView(panel) }
        browserHost = FrameLayout(this)
        val screenContent = FrameLayout(this).apply {
            addView(browserHost, FrameLayout.LayoutParams(-1, -1))
            addView(controlsScroll, FrameLayout.LayoutParams(-1, -1))
        }
        body.addView(screenContent, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(body)
        fun group(content: View, index: Int = panel.childCount): View = NativeSurface(this, NativeSurfaceStyle(
            style.componentPalette.raised, cornerRadiusDp = 14f,
            outlineColor = style.componentPalette.outline, outlineWidthDp = 1f,
        )).apply {
            addView(content, FrameLayout.LayoutParams(-1, -2))
            panel.addView(this, index, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        fun block() = column().apply { setPaddingRelative(dp(12), dp(10), dp(12), dp(10)) }
        approval = block(); approvalGroup = group(approval)
        approval.addView(style.text(getString(R.string.rc_review_request)).apply { isAccessibilityHeading = true })
        summary = style.text().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE }; approval.addView(summary)
        approval.addView(style.actionPair(button("Allow once", true) { decide(true) }, button("Deny") { decide(false) }),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val initialStatus = if (showReconnectNotice) getString(R.string.rc_session_reconnect) else "Stopped"
        status = style.text(initialStatus, secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPaddingRelative(dp(4), dp(4), dp(4), 0)
        }; panel.addView(status)
        setup = column(); panel.addView(setup)
        startButton = button("Start", true, ::toggleSession)
        setup.addView(startButton)
        val targetRows = NativeGroupLayout(this, cornerRadiusDp = 16f).apply {
            val palette = style.componentPalette
            setPaletteImmediately(palette.raised, palette.outline)
        }
        setup.addView(targetRows, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        for ((key, label) in targets) {
            val choice = style.toggle(label) { selected ->
                if (selected) allowed.add(key) else allowed.remove(key)
                selectionPreferences.edit().putStringSet(SELECTED_TARGETS, allowed.toSet()).apply()
                if (key == "android" && !selected) {
                    debugConfirmation = false
                    cdp.disable()
                    browser?.invalidateSharedPage()
                }
                render()
            }
            targetRows.addRow(choice, NativeGroupLayout.LayoutParams(-1, -2).apply {
                dividerTop = targetChoices.isNotEmpty()
            })
            targetChoices[key] = choice
        }
        rootShellChoice = style.toggle("Root", ::chooseRoot)
        targetRows.addRow(rootShellChoice, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
        val settings = column(); settingsPanel = settings; panel.addView(settings)
        val appearance = settingsSection(settings, R.string.rc_settings_appearance)
        themeSelector = NativeThemeSelector(this, style.componentPalette, PhoneTheme.mode(this), inputAllowed = ::canChangeTheme) { mode ->
            if (!canChangeTheme()) false else {
                if (mode != PhoneTheme.mode(this)) {
                    PhoneTheme.select(this, mode)
                    recreate()
                }
                true
            }
        }.apply { filterTouchesWhenObscured = true }
        appearance.addRow(themeSelector, NativeGroupLayout.LayoutParams(-1, -2))
        val appControlGroup = settingsSection(settings, R.string.rc_settings_access)
        buildAppControl(appControlGroup)
        buildTunnelSettings(settingsSection(settings, R.string.rc_settings_tunnel))
        buildExportSettings(settings)
        val state = column()
        settingsSection(settings, R.string.rc_settings_controller).addRow(state, NativeGroupLayout.LayoutParams(-1, -2))
        shizukuButton = button("Grant Shizuku access") {
            runCatching { execution.requestPermission() }.onFailure {
                status.setText(if (execution.shizukuNeedsPermissionSettings()) R.string.rc_shizuku_access_help else R.string.rc_shizuku_request_failed)
            }
        }; setup.addView(shizukuButton)
        shizukuNote = style.text(secondary = true); setup.addView(shizukuNote)
        val debug = block()
        debuggingPanel = group(debug, index = 1)
        debug.addView(style.text(getString(R.string.rc_debug_disclosure)))
        val cancelDebug = button("Cancel") { debugConfirmation = false; render() }
        val cdpButton = button("Enable debugging", true, ::toggleDebugging)
        debug.addView(style.actionPair(cdpButton, cancelDebug))
        termuxNote = style.text(secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        setup.addView(termuxNote)
        termuxAccess = button(getString(R.string.rc_termux_grant)) {
            if (TermuxWorkspace.permitted(this)) {
                render()
            } else {
                requestPermissions(arrayOf(TermuxWorkspace.permission), TERMUX_PERMISSION_REQUEST)
            }
        }
        setup.addView(termuxAccess)
        fields = column(); state.addView(fields)
        origin = field("Bridge origin", false)
        secret = field("Pairing token", true)
        origin.nextFocusForwardId = secret.id
        rememberControllerChoice = style.checkbox(getString(R.string.rc_controller_remember)).apply {
            onCheckedChange = { checked -> rememberController = checked }
        }; state.addView(rememberControllerChoice)
        fields.addView(button("Connect to bridge", true) { start(local = false) })
        tokenDisclosure = button(getString(R.string.rc_token_options)) {
            tokenOptionsExpanded = !tokenOptionsExpanded
            render()
        }; state.addView(tokenDisclosure)
        tokenOptions = column(); state.addView(tokenOptions)
        prepare = button("Prepare MCP token") {
            if (pairing == null && !externalBridge && foreground && !editingMcpToken && adbOffer == null &&
                !CrossAppSessionService.ownsSession) {
                val token = McpBearer.generated(randomToken())
                stagePreparedMcpToken(token)
                showToken(token.value)
                render()
            }
        }; tokenOptions.addView(prepare)
        supply = button("Use supplied MCP token") { beginMcpTokenInput() }; tokenOptions.addView(supply)
        suppliedTokenForm = column().apply {
            suppliedTokenField = style.labeledInput("MCP token", setupEditor(password = true).apply {
                filterTouchesWhenObscured = true
                setFreezesText(false)
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
                setOnEditorActionListener { _, actionId, event ->
                    if (event != null) {
                        if (event.keyCode != KeyEvent.KEYCODE_ENTER && event.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER)
                            return@setOnEditorActionListener false
                        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) acceptSuppliedMcpToken()
                        return@setOnEditorActionListener true
                    }
                    if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
                    acceptSuppliedMcpToken()
                    true
                }
            }).apply { setSupportingText("Enter a 64-character lowercase hexadecimal MCP token.") }
            addView(suppliedTokenField)
            addView(button("Use token", primary = true) { acceptSuppliedMcpToken() })
            addView(button("Cancel token entry") { closeMcpTokenInput(dismissKeyboard = true); render(); supply.requestFocus() })
        }; tokenOptions.addView(suppliedTokenForm)
        discard = button("Discard MCP token") { clearPreparation(); status.text = "Token discarded"; render() }
        tokenOptions.addView(discard)
        reveal = button("Show MCP token") {
            if (credential.text.isEmpty()) (clientToken ?: preparedToken)?.disclosure?.let(::showToken) else credential.text = ""
            render()
        }; state.addView(reveal)
        credential = style.text().apply { isSaveEnabled = false }; state.addView(credential)
        copyCredential = button(getString(R.string.rc_token_copy)) { copyGeneratedMcpToken() }; state.addView(copyCredential)
        controllerNote = style.text(secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        state.addView(controllerNote)
        backgroundChoice = style.toggle("Keep listener available in background", ::setBackgroundAvailability)
        state.addView(backgroundChoice)
        forgetControllerButton = button(getString(R.string.rc_controller_forget)) { forgetController() }; state.addView(forgetControllerButton)
        cdp = OwnedCdpSession(this) {
            handler.post {
                if (foreground && !isFinishing && !isDestroyed && !cdp.isEnabled) {
                    if (getString(R.string.rc_debug_enabled).contentEquals(status.text)) status.setText(R.string.rc_debug_ended)
                    render()
                }
            }
        }
        execution = PhoneExecution(this) { handler.post { if (foreground && !isDestroyed) render() } }
        val restoredTargets = savedInstanceState?.getStringArrayList(SELECTED_TARGETS)
            ?: selectionPreferences.getStringSet(SELECTED_TARGETS, null)?.toList()
        allowed.addAll(restoredTargets?.filter(targets::containsKey) ?: availability().initialSelection())
        rootShellOptIn = selectionPreferences.getBoolean(ROOT_SELECTED, false)
        appControlObserver = CrossAppSessionService.observe { if (foreground && !isDestroyed) render() }
        readController()
        (lastNonConfigurationInstance as? PhoneBrowserView.RecreationState)?.let {
            if (!ControlExports.browserBusy) openBrowser().restoreAfterRecreation(it) else render()
        } ?: render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        exports.saveState(outState)
        outState.putStringArrayList(SELECTED_TARGETS, ArrayList(allowed))
        outState.putBoolean(SETTINGS_OPEN, screen == Screen.SETTINGS)
        outState.putBoolean(TOKEN_OPTIONS_EXPANDED, tokenOptionsExpanded)
        termuxPermissionNotice?.let { outState.putString(TERMUX_PERMISSION_NOTICE, it.name) }
        if (showReconnectNotice || pairing != null) outState.putBoolean(RECONNECT_AFTER_FOREGROUND_SESSION, true)
    }

    override fun onRetainNonConfigurationInstance(): Any? =
        browser?.takeIf { screen == Screen.BROWSER && !protectWhilePaused && pairing == null }?.captureForRecreation()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        render()
    }

    private fun backWithinRc(): Boolean {
        if (screen == Screen.HOME) return false
        if (screen != Screen.BROWSER || browser?.goBack() != true) showScreen(Screen.HOME)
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
        if (screen == Screen.HOME) {
            routeBack?.let(onBackInvokedDispatcher::unregisterOnBackInvokedCallback)
            routeBack = null
        } else if (routeBack == null) {
            val callback = OnBackInvokedCallback { backWithinRc() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            routeBack = callback
        }
    }

    private fun showScreen(next: Screen) {
        if (next != screen) {
            if (screen == Screen.SETTINGS) {
                cloudflareToken.text.clear()
                closeMcpTokenInput(dismissKeyboard = true)
                cancelAdbSetup(R.string.rc_adb_canceled)
                credential.text = ""
                secret.text.clear()
            }
            if (screen == Screen.BROWSER) {
                debugConfirmation = false
                cdp.disable()
                browser?.invalidateSharedPage()
            }
            screen = next
            controlsScroll.scrollTo(0, 0)
        }
        render()
    }

    private fun toggleSession() {
        when {
            CrossAppSessionService.ownsSession -> { CrossAppSessionService.stop(); render() }
            pairing != null -> revoke("Stopped")
            else -> start(local = true)
        }
    }

    private fun toggleDebugging() {
        val view = browser ?: return
        if (cdp.isEnabled) { cdp.disable(); render(); return }
        val availability = availability()
        if (!foreground || !hasWindowFocus() || "android" !in allowed || !availability.canOfferBrowserDebugging || !view.canEnableCdp) return
        if (!debugConfirmation) { debugConfirmation = true; render(); return }
        debugConfirmation = false
        render()
        cdp.enable(view) { enabled ->
            if (foreground && visibleBrowser() === view) {
                status.setText(when {
                    enabled -> R.string.rc_debug_enabled
                    availability.shizukuState in setOf("permission_required", "denied") -> R.string.rc_debug_needs_permission
                    else -> R.string.rc_debug_unavailable
                })
                render()
            }
        }
    }

    private fun showToken(token: String) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        credential.doOnNextLayout { view ->
            if (view.isShown && credential.text.isNotEmpty()) {
                view.requestRectangleOnScreen(android.graphics.Rect(0, 0, view.width, view.height), true)
            }
        }
        credential.text = token
        credential.requestLayout()
    }

    private fun copyGeneratedMcpToken() {
        if (!foreground || !hasWindowFocus() || !credential.isShown) return
        val token = (clientToken ?: preparedToken)?.disclosure ?: return
        if (!token.contentEquals(credential.text)) return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(getString(R.string.rc_token_clipboard_label), token).apply {
            // The sensitive preview hint can be supplied on older Android versions too.
            description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        try {
            clipboard.setPrimaryClip(clip)
        } catch (_: SecurityException) {
            status.setText(R.string.rc_token_copy_failed)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.rc_token_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearPreparation() {
        closeMcpTokenInput()
        cancelAdbSetup(R.string.rc_adb_canceled)
        preparedToken = null
        credential.text = ""
    }

    private fun readController() {
        val store = controllerStore
        val revision = controllerRevision
        val storedRevision = controllerStoreRevision
        if (controllerPeekRevision == storedRevision) return
        controllerPeekRevision = storedRevision
        val localLabel = getString(R.string.rc_controller_local)
        worker.execute {
            val stored = store.peekWithReleaseController(localLabel)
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
        !editingMcpToken && adbOffer == null && !CrossAppSessionService.ownsSession && !controllerChanging &&
        ordinarySessionOwner?.get() == null && controllerMetadataReady && controllerStart == null && !exports.busy

    private fun loadController(profile: RememberedControllerProfile, use: (RememberedControllerCredentials) -> Unit) {
        val admission = AtomicBoolean(true)
        val storedRevision = controllerStoreRevision
        fun admitted() = admission.get() && controllerStoreRevision == storedRevision
        val store = controllerStore
        controllerStart = admission
        controllerMessage = R.string.rc_controller_loading
        render()
        worker.execute {
            val loaded = store.loadForStart(profile, ::admitted)
            handler.post {
                if (controllerStart !== admission) return@post
                controllerStart = null
                controllerMessage = 0
                if (!admitted() || !canStartController()) {
                    status.text = "Start cancelled. Try again from Control."
                    readController(); render(); return@post
                }
                if (loaded is RememberedControllerRead.Ready) use(loaded.value)
                else {
                    controllerMessage = R.string.rc_controller_load_failed
                    status.text = "Could not read the saved credential. Check Settings."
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

    private fun rememberController(kind: RememberedControllerKind, address: String?, bearer: String) {
        val store = controllerStore
        val label = getString(if (kind == RememberedControllerKind.ON_DEVICE_MCP) R.string.rc_controller_local else R.string.rc_controller_bridge)
        val revision = ++controllerRevision
        val storedRevision = ++controllerStoreRevision
        controllerChanging = true
        controllerMessage = R.string.rc_controller_saving
        worker.execute {
            val saved = store.save(label, kind, address, bearer)
            if (saved is RememberedControllerRead.Ready && BridgeAvailabilityService.profileId(applicationContext) != null) {
                BridgeAvailabilityService.disable(applicationContext)
            }
            val latest = if (saved is RememberedControllerRead.Ready) saved else store.peek()
            handler.post {
                if (revision == controllerRevision && !isDestroyed) {
                    controllerChanging = false
                    controllerMessage = if (saved is RememberedControllerRead.Ready) 0 else R.string.rc_controller_save_failed
                    acceptControllerMetadata(latest, storedRevision)
                    render()
                }
            }
        }
    }

    private fun forgetController() {
        if (!foreground || !hasWindowFocus() || isFinishing || isDestroyed) return
        if (!controllerMetadataReady) { readController(); render(); return }
        val wasFocused = forgetControllerButton.hasFocus()
        cancelControllerStart()
        rememberController = false
        BridgeAvailabilityService.disable(this)
        ordinarySessionOwner?.get()?.revoke("Stopped")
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
                        else if (settingsButton.isShown) settingsButton.requestFocus()
                    }
                }
            }
        }
    }

    private fun canSupplyMcpToken() = foreground && hasWindowFocus() && !isFinishing && !isDestroyed &&
        pairing == null && !externalBridge && screen == Screen.SETTINGS && !editingMcpToken && !CrossAppSessionService.ownsSession &&
            controllerStart == null && !controllerChanging

    private fun beginMcpTokenInput() {
        if (!canSupplyMcpToken() || adbOffer != null) return
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        credential.text = ""
        editingMcpToken = true
        render()
        suppliedTokenField.editor.requestFocus()
    }

    private fun acceptSuppliedMcpToken() {
        if (!editingMcpToken || !foreground || !hasWindowFocus() || pairing != null || externalBridge) return
        val token = McpBearer.supplied(suppliedTokenField.editor.text)
        if (token == null) {
            suppliedTokenField.setError("Enter exactly 64 lowercase hexadecimal characters.")
            return
        }
        closeMcpTokenInput(dismissKeyboard = true)
        stagePreparedMcpToken(token)
        render()
        startButton.requestFocus()
    }

    private fun closeMcpTokenInput(dismissKeyboard: Boolean = false) {
        if (!editingMcpToken) return
        val editor = suppliedTokenField.editor
        if (dismissKeyboard) getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(editor.windowToken, 0)
        editor.text.clear()
        editor.clearFocus()
        suppliedTokenField.setError(null)
        editingMcpToken = false
    }

    private fun stagePreparedMcpToken(token: McpBearer) {
        preparedToken = token
        status.text = "Token ready for the next local session"
    }

    private fun beginAdbSetup() {
        if (!canSupplyMcpToken() || adbOffer != null) return
        val owner = WeakReference(this)
        val offer = AdbSetupOffers.Offer(
            randomToken(8), SystemClock.elapsedRealtime() + AdbMcpSetupProvider.OFFER_MILLIS,
        ) { completed, bearer -> owner.get()?.finishAdbSetup(completed, bearer) }
        credential.text = ""
        adbOffer = offer
        status.setText(R.string.rc_adb_waiting)
        render()
        AdbMcpSetupProvider.offers.arm(offer)
        handler.postDelayed(adbExpiry, AdbMcpSetupProvider.OFFER_MILLIS)
    }

    private fun finishAdbSetup(offer: AdbSetupOffers.Offer, bearer: McpBearer?) {
        if (adbOffer !== offer || !canSupplyMcpToken()) return
        val active = AdbMcpSetupProvider.offers.isActive(offer, SystemClock.elapsedRealtime())
        cancelAdbSetup(if (active) 0 else R.string.rc_adb_expired)
        if (active && bearer != null) stagePreparedMcpToken(bearer)
        else if (active) status.setText(R.string.rc_adb_failed)
        render()
    }

    private fun cancelAdbSetup(message: Int) {
        val offer = adbOffer ?: return
        AdbMcpSetupProvider.offers.stop(offer)
        adbOffer = null
        handler.removeCallbacks(adbExpiry)
        if (message != 0) status.setText(message)
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = style.dp(value)
    private fun choices(first: String, second: String, selected: (Boolean) -> Unit): NativeSegmentedChoice {
        val entries = listOf(NativeChoice("first", first), NativeChoice("second", second))
        return NativeSegmentedChoice(this, style.componentPalette, NativeChoiceStyle(radiusDp = 12f), gapDp = 8f,
            arrangement = ChoiceArrangement.Wrap).apply {
            bind(entries, "first")
            onSelectionRequest = { key -> bind(entries, key); selected(key == "second"); true }
        }
    }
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
    private fun availability() = TargetAvailability(TermuxWorkspace.installation(this), execution.shizukuState(), cdp.shizukuUid)

    private fun settingsSection(parent: LinearLayout, label: Int): NativeGroupLayout {
        parent.addView(style.sectionLabel(label))
        return style.settingsGroup().also { parent.addView(it, LinearLayout.LayoutParams(-1, -2)) }
    }

    private fun canExport() = foreground && screen == Screen.SETTINGS && !isFinishing && !isDestroyed &&
        ordinarySessionOwner?.get() == null && !CrossAppSessionService.ownsSession &&
        controllerMetadataReady && controllerStart == null && !controllerChanging && !savingTunnelConfig && !editingMcpToken && adbOffer == null

    private fun buildExportSettings(parent: LinearLayout) {
        val group = settingsSection(parent, R.string.rc_settings_exports)
        exportButtons = ControlExports.Kind.entries.associateWith { kind ->
            lateinit var entry: NativeMaterialButtonView
            entry = button(kind.title) {
                if (hasWindowFocus()) exports.confirm(entry, kind, ::canExport)
            }.apply { filterTouchesWhenObscured = true }
            group.addRow(entry, NativeGroupLayout.LayoutParams(-1, -2).apply {
                dividerTop = kind != ControlExports.Kind.BROWSER
            })
            entry
        }
        exportNote = style.text(secondary = true).apply {
            setPaddingRelative(dp(16), dp(8), dp(16), dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        group.addRow(exportNote, NativeGroupLayout.LayoutParams(-1, -2))
    }

    private fun renderExportSettings() {
        val enabled = canExport() && !exports.busy
        exportButtons.forEach { (kind, button) -> style.bindButton(button, enabled, label = kind.title) }
        exportNote.text = exports.status
        exportNote.visibility = if (exports.status.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun canChangeTheme() = foreground && hasWindowFocus() && screen == Screen.SETTINGS &&
        pairing == null && !CrossAppSessionService.ownsSession && controllerStart == null && !controllerChanging &&
        preparedToken == null && !editingMcpToken && adbOffer == null && !savingTunnelConfig &&
        cloudflareToken.text.isEmpty() && secret.text.isEmpty()

    private fun canEditTunnelSettings() = foreground && screen == Screen.SETTINGS &&
        ordinarySessionOwner?.get() == null && !CrossAppSessionService.ownsSession &&
        BridgeAvailabilityService.profileId(this) == null && PhoneTunnel.state == PhoneTunnel.State.STOPPED &&
        controllerMetadataReady && controllerStart == null && !controllerChanging && !savingTunnelConfig && !editingMcpToken && adbOffer == null

    private fun buildTunnelSettings(group: NativeGroupLayout) {
        val content = column().apply { setPaddingRelative(dp(12), dp(12), dp(12), dp(12)) }
        tunnelProviderChoice = NativeSegmentedChoice(this, style.componentPalette, NativeChoiceStyle(radiusDp = 12f),
            gapDp = 8f, arrangement = ChoiceArrangement.Wrap).apply {
            filterTouchesWhenObscured = true
            onSelectionRequest = { key ->
                val provider = TunnelProvider.entries.firstOrNull { it.name == key }
                if (provider == null || !hasWindowFocus() || !canEditTunnelSettings()) false else {
                    if (provider != PhoneTunnel.provider(this@PhoneActivity)) {
                        cloudflareToken.text.clear()
                        tunnelSettingsNote.text = ""
                        PhoneTunnel.setProvider(this@PhoneActivity, provider)
                        render()
                    }
                    true
                }
            }
        }
        content.addView(tunnelProviderChoice)
        cloudflareForm = column().apply {
            setPaddingRelative(0, dp(12), 0, 0)
            cloudflareToken = setupEditor(password = true).apply {
                filterTouchesWhenObscured = true
                isSaveEnabled = false
                setFreezesText(false)
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
            }
            addView(style.labeledInput(getString(R.string.rc_tunnel_cloudflare_token), cloudflareToken))
            cloudflareSave = button(getString(R.string.rc_tunnel_cloudflare_save), true, ::saveCloudflareToken)
            addView(cloudflareSave)
        }
        content.addView(cloudflareForm)
        tunnelSettingsNote = style.text(secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(tunnelSettingsNote)
        group.addRow(content, NativeGroupLayout.LayoutParams(-1, -2))
    }

    private fun saveCloudflareToken() {
        if (!hasWindowFocus() || !canEditTunnelSettings() || PhoneTunnel.provider(this) != TunnelProvider.CLOUDFLARE) return
        val rawToken = cloudflareToken.text.toString()
        if (rawToken.isBlank()) {
            tunnelSettingsNote.setText(R.string.rc_tunnel_cloudflare_empty)
            tunnelSettingsNote.visibility = View.VISIBLE
            cloudflareToken.requestFocus()
            return
        }
        cloudflareToken.text.clear()
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(cloudflareToken.windowToken, 0)
        savingTunnelConfig = true
        tunnelSettingsNote.setText(R.string.rc_tunnel_cloudflare_saving)
        render()
        val app = applicationContext
        worker.execute {
            val saved = TunnelConfigStore(app).saveCloudflare(rawToken)
            if (saved) PhoneTunnel.refresh()
            handler.post {
                if (isDestroyed) return@post
                savingTunnelConfig = false
                tunnelSettingsNote.setText(if (saved) R.string.rc_tunnel_cloudflare_saved else R.string.rc_tunnel_cloudflare_failed)
                render()
            }
        }
    }

    private fun renderTunnelSettings() {
        val provider = PhoneTunnel.provider(this)
        val canEdit = canEditTunnelSettings()
        tunnelProviderChoice.isEnabled = canEdit
        tunnelProviderChoice.bind(tunnelChoices, provider.name)
        cloudflareForm.visibility = if (provider == TunnelProvider.CLOUDFLARE) View.VISIBLE else View.GONE
        cloudflareToken.isEnabled = canEdit
        style.bindButton(cloudflareSave, canEdit, primary = true)
        tunnelSettingsNote.visibility = if (tunnelSettingsNote.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun buildAppControl(state: NativeGroupLayout) {
        appControlEntry = NativeSettingsRow(this, style.componentPalette).apply {
            filterTouchesWhenObscured = true
        }
        state.addRow(appControlEntry, NativeGroupLayout.LayoutParams(-1, -2))
        appControlPanel = column().apply {
            setPaddingRelative(dp(12), dp(8), dp(12), dp(12))
            appControlNote = style.text(secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            addView(appControlNote)
            appControlPermission = button("") { openAppControlSettings() }; addView(appControlPermission)
            appControlChoose = button(getString(R.string.rc_cross_app_choose)) { chooseAppControlTarget() }; addView(appControlChoose)
            appControlStart = button(getString(R.string.rc_cross_app_start), true) { startAppControl() }; addView(appControlStart)
            appControlOpen = button(getString(R.string.rc_cross_app_open_selected)) { openControlledApp() }; addView(appControlOpen)
        }; state.addRow(appControlPanel, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
    }

    private fun renderAppControl(available: Boolean, owned: Boolean) {
        fun visible(show: Boolean) = if (show) View.VISIBLE else View.GONE
        val appControlAction: (() -> Unit)? = if (available && !owned) ({
            appControlExpanded = !appControlExpanded
            render()
        }) else null
        appControlEntry.bind(getString(R.string.rc_cross_app_mode), getString(R.string.rc_settings_app_control_detail),
            icon = appControlEntryIcon, onClick = appControlAction)
        appControlEntry.visibility = visible(!owned)
        ViewCompat.setStateDescription(appControlEntry, if (appControlAction == null) null else getString(
            if (appControlExpanded) R.string.rc_controls_expanded else R.string.rc_controls_collapsed))
        val expanded = owned || (available && appControlExpanded)
        appControlPanel.visibility = visible(expanded)
        if (!expanded) return
        val needsSetup = if (owned) null else CrossAppSessionService.setupStatus(this)
        val current = CrossAppSessionService.status
        val selection = if (owned) CrossAppSessionService.currentSelection else appControlApp
        val hasBearer = preparedToken != null || savedController(RememberedControllerKind.ON_DEVICE_MCP) != null
        val ready = controllerMetadataReady && controllerStart == null && !controllerChanging
        appControlChoose.visibility = visible(!owned)
        style.bindButton(appControlChoose, ready, label = selection?.let { getString(R.string.rc_cross_app_choice, it.label, it.packageName) }
            ?: getString(R.string.rc_cross_app_choose))
        appControlPermission.visibility = visible(needsSetup != null)
        style.bindButton(appControlPermission, ready, label = getString(if (needsSetup == CrossAppStatus.ACCESSIBILITY_REQUIRED)
            R.string.rc_cross_app_accessibility_settings else R.string.rc_cross_app_notification_settings))
        appControlStart.visibility = visible(!owned)
        style.bindButton(appControlStart, ready && ordinarySessionOwner?.get() == null && needsSetup == null && selection != null && hasBearer, primary = true)
        appControlOpen.visibility = visible(owned && selection != null && current == CrossAppStatus.WAITING_FOR_APP)
        val next = when {
            current == CrossAppStatus.STOPPING -> R.string.rc_cross_app_stopping
            owned && current == CrossAppStatus.WAITING_FOR_APP -> R.string.rc_cross_app_waiting
            owned && current == CrossAppStatus.ACTIVE -> R.string.rc_cross_app_active
            owned -> R.string.rc_cross_app_starting
            needsSetup == CrossAppStatus.ACCESSIBILITY_REQUIRED -> R.string.rc_cross_app_enable_service
            needsSetup == CrossAppStatus.NOTIFICATIONS_REQUIRED -> R.string.rc_cross_app_enable_notification
            selection == null -> R.string.rc_cross_app_select_first
            !hasBearer -> R.string.rc_cross_app_prepare
            else -> R.string.rc_cross_app_consent
        }
        val previous = when (current) {
            CrossAppStatus.START_FAILED -> R.string.rc_cross_app_failed
            CrossAppStatus.DISCONNECTED -> R.string.rc_cross_app_disconnected
            else -> 0
        }
        appControlNote.text = if (previous == 0) getString(next) else "${getString(previous)}\n${getString(next)}"
    }

    private fun openAppControlSettings() {
        if (!canSupplyMcpToken() || adbOffer != null) return
        val intent = when (CrossAppSessionService.setupStatus(this)) {
            CrossAppStatus.ACCESSIBILITY_REQUIRED -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            CrossAppStatus.NOTIFICATIONS_REQUIRED -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            else -> return
        }
        runCatching { startActivity(intent) }.onFailure { status.setText(R.string.rc_cross_app_prerequisite_unavailable) }
    }

    private fun chooseAppControlTarget() {
        if (!canSupplyMcpToken() || adbOffer != null || appChooser != null) return
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val choices = packageManager.queryIntentActivities(launcher, 0).mapNotNull { info ->
            val packageId = info.activityInfo?.packageName ?: return@mapNotNull null
            if (packageId == packageName) return@mapNotNull null
            val label = info.loadLabel(packageManager).toString().filterNot {
                it.isISOControl() || it == '\u2028' || it == '\u2029' || Character.getType(it) == Character.FORMAT.toInt()
            }.trim().take(120).ifBlank { packageId }
            CrossAppSelection(packageId, label)
        }.distinctBy { it.packageName }.sortedWith(compareBy({ it.label.lowercase(java.util.Locale.ROOT) }, { it.packageName }))
        if (choices.isEmpty()) { status.setText(R.string.rc_cross_app_no_apps); return }
        lateinit var dialog: NativeFloatingDialog
        fun dismiss() { if (appChooser === dialog) { appChooser = null; dialog.dismiss() } }
        dialog = NativeFloatingDialog(appControlChoose, resources.displayMetrics.density, { dismiss() }) { context, _, _ ->
            val dialogStyle = PhoneStyle(context)
            val padding = dialogStyle.dp(16)
            val cancel = dialogStyle.button(getString(R.string.rc_cross_app_cancel), action = ::dismiss)
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, dialogStyle.dp(8), padding, dialogStyle.dp(8))
                addView(LinearLayout(context).apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(dialogStyle.text(getString(R.string.rc_cross_app_choose), heading = true), LinearLayout.LayoutParams(0, -2, 1f))
                    addView(cancel, LinearLayout.LayoutParams(-2, -2))
                }, LinearLayout.LayoutParams(-1, -2))
                addView(ListView(context).apply {
                    adapter = object : BaseAdapter() {
                        override fun getCount() = choices.size
                        override fun getItem(position: Int) = choices[position]
                        override fun getItemId(position: Int) = position.toLong()
                        override fun getView(position: Int, previous: View?, parent: ViewGroup): View {
                            val app = getItem(position)
                            val row = previous as? TextView ?: dialogStyle.text().apply {
                                minHeight = dp(48)
                                setPadding(dp(8), dp(8), dp(8), dp(8))
                            }
                            row.text = getString(R.string.rc_cross_app_choice, app.label, app.packageName)
                            return row
                        }
                    }
                    setOnItemClickListener { _, _, position, _ ->
                        if (appChooser === dialog) { appControlApp = choices[position]; dismiss(); render() }
                    }
                }, LinearLayout.LayoutParams(-1, 0, 1f))
            }
            val palette = dialogStyle.componentPalette
            val surface = NativeSurface(context, NativeSurfaceStyle(palette.raised, outlineColor = palette.outline)).apply {
                addView(content, FrameLayout.LayoutParams(-1, -2))
            }
            val root = FrameLayout(context).apply {
                setPadding(padding, padding, padding, padding)
                ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                    val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    view.setPadding(edges.left + padding, edges.top + padding, edges.right + padding, edges.bottom + padding)
                    insets
                }
                addView(surface, FrameLayout.LayoutParams(-1, -2))
            }
            NativeFloatingDialogContent(root, surface,
                { ViewCompat.setAccessibilityPaneTitle(surface, getString(R.string.rc_cross_app_choose)) }, cancel::close)
        }
        appChooser = dialog
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.setOnDismissListener { if (appChooser === dialog) appChooser = null }
        dialog.show()
    }

    private fun startAppControl() {
        if (!controllerMetadataReady && !controllerChanging) { readController(); render(); return }
        if (!canSupplyMcpToken() || !canStartController() || CrossAppSessionService.setupStatus(this) != null) return
        val selection = appControlApp ?: return
        val bearer = preparedToken
        if (bearer != null) startAppControl(selection, bearer)
        else savedController(RememberedControllerKind.ON_DEVICE_MCP)?.let { profile ->
            loadController(profile) { loaded ->
                val saved = McpBearer.supplied(loaded.bearer) ?: return@loadController
                if (appControlApp == selection && !externalBridge) startAppControl(selection, saved)
            }
        }
    }

    private fun startAppControl(selection: CrossAppSelection, bearer: McpBearer) {
        if (!appControlExpanded || appControlApp != selection || !canSupplyMcpToken() ||
            CrossAppSessionService.setupStatus(this) != null) return
        if (packageManager.getLaunchIntentForPackage(selection.packageName) == null) {
            status.setText(R.string.rc_cross_app_pick_unavailable); return
        }
        val transport = NativeCrossAppTransport(worker, selection.packageName, bearer.value, randomToken())
        val save = rememberController && preparedToken === bearer
        if (CrossAppSessionService.startFromVisibleRc(this, selection, CrossAppConsent.ATTENDED, transport)) {
            rememberController = false
            clearPreparation()
            if (save) rememberController(RememberedControllerKind.ON_DEVICE_MCP, null, bearer.value)
        }
        render()
    }

    private fun openControlledApp() {
        if (!foreground || !hasWindowFocus() || !CrossAppSessionService.ownsSession ||
            CrossAppSessionService.status != CrossAppStatus.WAITING_FOR_APP) return
        val selected = CrossAppSessionService.currentSelection ?: return
        val launch = packageManager.getLaunchIntentForPackage(selected.packageName)
        if (launch == null || runCatching { startActivity(launch) }.isFailure) appControlNote.setText(R.string.rc_cross_app_pick_unavailable)
    }

    private fun render() {
        val appControlOwned = CrossAppSessionService.ownsSession
        val running = pairing != null || appControlOwned
        val openingController = controllerStart != null || controllerChanging || !controllerMetadataReady
        fun visible(value: Boolean) = if (value) View.VISIBLE else View.GONE
        updateRouteBack()
        val inBrowser = screen == Screen.BROWSER && browser != null
        val inSettings = screen == Screen.SETTINGS
        val canEdit = !running && !openingController
        header.visibility = visible(!inBrowser)
        headerTitle.setText(if (inSettings) R.string.rc_settings_title else R.string.app_name)
        headerBack.visibility = visible(inSettings)
        settingsButton.visibility = visible(!inSettings && !appControlOwned)
        browserButton.visibility = visible(!inSettings && !appControlOwned && !ControlExports.browserBusy)
        browserHost.visibility = visible(inBrowser)
        val browserPrompt = inBrowser && (pending != null || debugConfirmation)
        controlsScroll.visibility = visible(!inBrowser || browserPrompt)
        if (controlsScroll.limited != browserPrompt) {
            controlsScroll.limited = browserPrompt
            controlsScroll.layoutParams = FrameLayout.LayoutParams(-1, if (browserPrompt) -2 else -1)
            controlsScroll.setBackgroundColor(if (browserPrompt) style.componentPalette.surface else android.graphics.Color.TRANSPARENT)
            controlsScroll.isClickable = browserPrompt
        }
        setup.visibility = visible(!inBrowser && (!inSettings || appControlOwned))
        settingsPanel.visibility = visible(inSettings)
        renderTunnelSettings()
        renderExportSettings()
        status.visibility = visible(!inBrowser && status.text.isNotEmpty() &&
            !(inSettings && PhoneTunnel.State.STOPPED.label.contentEquals(status.text)))
        fields.visibility = visible(externalBridge && !running)
        renderAppControl(inSettings && !running && !externalBridge && !editingMcpToken && adbOffer == null, appControlOwned)

        val capabilities = availability()
        val shizuku = capabilities.shizukuState
        val rootAvailable = capabilities.shizukuCommandUid(rootOptIn = true) == ROOT_UID
        rootShellChoice.visibility = visible(rootAvailable || rootShellOptIn || pairing?.shizukuCommandUid == ROOT_UID)
        val rootSelected = if (running) pairing?.shizukuCommandUid == ROOT_UID else rootShellOptIn && rootAvailable
        style.bindToggle(rootShellChoice, rootSelected, canEdit && !verifyingRoot && (rootAvailable || rootShellOptIn))
        for ((key, choice) in targetChoices) {
            val usable = capabilities.canUse(key)
            val active = if (running) key in pairing?.targets.orEmpty() else key in allowed && usable
            style.bindToggle(choice, active, canEdit && usable)
        }
        val canStart = effectiveTargets().isNotEmpty() && !editingMcpToken && adbOffer == null &&
            ordinarySessionOwner?.get() == null && !openingController && !verifyingRoot
        val sessionLabel = when {
            running -> "Stop"
            !controllerMetadataReady || controllerStart != null || verifyingRoot -> "Getting ready…"
            else -> "Start"
        }
        style.bindButton(startButton, running || canStart, primary = true, label = sessionLabel)
        rememberControllerChoice.visibility = visible(!running && (externalBridge || preparedToken != null))
        rememberControllerChoice.bindChecked(rememberController, canEdit)
        val shizukuHelp = when {
            shizuku == "stopped" -> R.string.rc_shizuku_start_service
            shizuku == "unsupported" -> R.string.rc_shizuku_update_service
            shizuku == "denied" && execution.shizukuNeedsPermissionSettings() -> R.string.rc_shizuku_access_help
            else -> null
        }
        val accessNote = when {
            rootShellOptIn && !rootAvailable -> "Root access is currently unavailable. Check Shizuku’s permission and startup mode."
            rootAvailable && "shizuku" in allowed && !rootShellOptIn -> "Shizuku is running as root. Enable Root to use it for this connection."
            else -> shizukuHelp?.let(::getString).orEmpty()
        }
        shizukuNote.text = accessNote
        shizukuNote.visibility = visible(!running && accessNote.isNotEmpty())
        shizukuButton.visibility = visible(canEdit && (shizuku == "permission_required" ||
            (shizuku == "denied" && !execution.shizukuNeedsPermissionSettings())))
        val termuxSelected = "termux" in allowed && capabilities.canUse("termux")
        val termuxPermitted = termuxSelected && TermuxWorkspace.permitted(this)
        if (!termuxSelected || termuxPermitted) termuxPermissionNotice = null
        val canRequestTermux = termuxPermissionNotice != TermuxPermissionNotice.DENIED ||
            shouldShowRequestPermissionRationale(TermuxWorkspace.permission)
        termuxAccess.visibility = visible(canEdit && termuxSelected && !termuxPermitted && canRequestTermux)
        termuxNote.setText(R.string.rc_termux_permission_settings)
        termuxNote.visibility = visible(canEdit && termuxSelected && !termuxPermitted && !canRequestTermux)

        val debugAvailable = browser?.canEnableCdp == true && "android" in allowed && capabilities.canOfferBrowserDebugging
        if (!debugAvailable) debugConfirmation = false
        browser?.onBrowserDebugging = if (inBrowser && (cdp.isEnabled || debugAvailable)) ::toggleDebugging else null
        debuggingPanel.visibility = visible(inBrowser && debugConfirmation && pending == null)
        val canSetUpBearer = canEdit && !externalBridge && !editingMcpToken
        val canPrepare = canSetUpBearer && adbOffer == null
        tokenDisclosure.visibility = visible(canPrepare)
        tokenOptions.visibility = visible(editingMcpToken || adbOffer != null || (canSetUpBearer && tokenOptionsExpanded))
        tokenDisclosure.label.setText(if (tokenOptionsExpanded) "Hide connection options" else "Connection options")
        ViewCompat.setStateDescription(tokenDisclosure, getString(if (tokenOptionsExpanded)
            R.string.rc_controls_expanded else R.string.rc_controls_collapsed))
        prepare.visibility = visible(canPrepare)
        prepare.label.setText(if (preparedToken == null) "Generate controller credential" else "Replace controller credential")
        supply.visibility = visible(canPrepare)
        suppliedTokenForm.visibility = visible(editingMcpToken)
        discard.visibility = visible(canPrepare && preparedToken != null)
        reveal.visibility = visible(!editingMcpToken && adbOffer == null && (clientToken ?: preparedToken)?.disclosure != null)
        reveal.label.setText(if (credential.text.isEmpty()) "Show controller credential" else "Hide controller credential")
        credential.visibility = visible(credential.text.isNotEmpty())
        copyCredential.visibility = credential.visibility
        if (protectWhilePaused || editingMcpToken ||
            (inSettings && ((!running && externalBridge) || cloudflareForm.visibility == View.VISIBLE)) || credential.visibility == View.VISIBLE)
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        renderController()
        approvalGroup.visibility = visible(pending != null)
        summary.text = pending?.let { action ->
            val description = action.command?.review(checkNotNull(pendingShellUid), useTermux = action.target == "termux") ?: action.description
            val target = if (pendingShellUid == ROOT_UID) "Root" else targets[action.target]
            "$target · $description"
        }.orEmpty()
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

    private fun effectiveTargets(): Set<String> = availability().sessionTargets(allowed, rootShellOptIn)

    private fun renderController() {
        val stored = savedController()
        val canChangeBackground = pairing == null && !CrossAppSessionService.ownsSession && !externalBridge &&
            !editingMcpToken && adbOffer == null && stored?.kind == RememberedControllerKind.ON_DEVICE_MCP
        backgroundChoice.visibility = if (canChangeBackground) View.VISIBLE else View.GONE
        style.bindToggle(backgroundChoice, stored != null && BridgeAvailabilityService.profileId(this) == stored.id,
            canChangeBackground && !controllerChanging && controllerStart == null)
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
        style.bindButton(forgetControllerButton, controllerMessage != R.string.rc_controller_forgetting)
    }

    private fun setBackgroundAvailability(enabled: Boolean) {
        if (!canStartController() || externalBridge) { render(); return }
        val local = savedController(RememberedControllerKind.ON_DEVICE_MCP) ?: run { render(); return }
        if (!enabled) BridgeAvailabilityService.disable(this)
        else if (!BridgeAvailabilityService.enable(this, local)) status.setText(R.string.rc_background_failed)
        render()
    }

    private fun chooseRoot(enabled: Boolean) {
        if (!enabled || rootShellOptIn && availability().shizukuCommandUid(true) != ROOT_UID) {
            setRootPreference(false)
            render()
        } else verifyRoot {
            setRootPreference(true)
            status.text = "Root access verified"
            render()
        }
    }

    private fun setRootPreference(enabled: Boolean) {
        rootShellOptIn = enabled
        selectionPreferences.edit().putBoolean(ROOT_SELECTED, enabled).apply()
    }

    private fun verifyRoot(onSuccess: () -> Unit) {
        if (verifyingRoot || !foreground || !hasWindowFocus() || pairing != null) return
        if (availability().shizukuCommandUid(true) != ROOT_UID) {
            status.text = "Grant Control access to root-mode Shizuku first."
            render()
            return
        }
        val focus = focusGeneration
        verifyingRoot = true
        status.text = "Checking root access…"
        render()
        execution.identify("shizuku") { identity ->
            verifyingRoot = false
            if (!foreground || !hasWindowFocus() || focusGeneration != focus || isDestroyed) {
                status.text = "Root check interrupted"
                render()
            } else if (identity?.optInt("uid", -1) == ROOT_UID && availability().shizukuCommandUid(true) == ROOT_UID) {
                onSuccess()
            } else {
                status.text = "Control could not verify root access. Check Shizuku and try again."
                render()
            }
        }
    }

    private fun start(local: Boolean = !externalBridge) {
        if (!controllerMetadataReady && !controllerChanging) { readController(); render(); return }
        if (!canStartController()) {
            status.text = "Could not start. Return to Control and try again."
            render(); return
        }
        val effective = effectiveTargets()
        if (effective.isEmpty()) { render(); return }
        val profile = controllerForNormalStart(local)
        if (profile != null) {
            loadController(profile) { saved ->
                if (controllerForNormalStart(local) != profile) { render(); return@loadController }
                val refreshed = effectiveTargets()
                if (refreshed.isEmpty()) { render(); return@loadController }
                val address = saved.profile.origin
                if (address == null) startPairing(refreshed, mcp = requireNotNull(McpBearer.supplied(saved.bearer)))
                else startPairing(refreshed, address = address, bridgeBearer = saved.bearer)
            }
        } else if (!local) {
            startPairing(effective, address = origin.text.toString().trim(), bridgeBearer = secret.text.toString().trim(), save = rememberController)
        } else {
            val bearer = preparedToken
            if (bearer == null && controllerRead == RememberedControllerRead.Unavailable) {
                status.text = "Controller credential unavailable. Open Settings to reconnect."; render(); return
            }
            startPairing(effective, mcp = bearer ?: McpBearer.generated(randomToken()), save = rememberController)
        }
    }

    private fun startPairing(effective: Set<String>, mcp: McpBearer? = null, address: String? = null,
        bridgeBearer: String? = null, save: Boolean = false, rootVerified: Boolean = false) {
        val uid = if ("shizuku" in effective) availability().shizukuCommandUid(rootShellOptIn) else null
        if (uid == ROOT_UID && !rootVerified) {
            verifyRoot { startPairing(effectiveTargets(), mcp, address, bridgeBearer, save, rootVerified = true) }
            return
        }
        val activeTargets = if (uid == null) effective - "shizuku" else effective
        if (activeTargets.isEmpty()) {
            status.text = "No selected target is available"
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
        val p = Pairing(api, activeTargets, endpoint, uid)
        showReconnectNotice = false
        pairing = p
        ordinarySessionOwner = WeakReference(this)
        secret.text.clear()
        clientToken = mcp; status.text = "Connecting…"
        if (save) {
            val kind = if (local) RememberedControllerKind.ON_DEVICE_MCP else RememberedControllerKind.EXISTING_BRIDGE_PAIRING
            rememberController(kind, address, mcp?.value ?: token)
        }
        showScreen(Screen.HOME)
        request(p, {
            if (local) {
                val pairingToken = checkNotNull(LocalPhoneBridge.shared.open(p, requireNotNull(mcp).value, token)) {
                    "On-device bridge could not start."
                }
                p.ownsBridge = true
                p.api = PhoneTransport(endpoint, pairingToken)
            }
            if (!p.active.get()) return@request
            val session = p.api.post("session", targets = p.targets)
            val id = session.getString("session")
            require(id.matches(Regex("[0-9a-f]{32}"))) { "Invalid bridge session." }
            p.session = id
            p.workspaceUnknownSupported = session.optBoolean("workspace_unknown", false)
            p.rootShellSupported = session.optBoolean("root_shell", false)
        }, failureMessage = if (local) "Could not start Control. Try Start again." else "Could not connect to the selected bridge.") {
            if (local) updateTunnelStatus(p) else status.text = "Bridge connected"
            poll(p)
        }
    }

    private fun <T> request(p: Pairing, work: () -> T, onConflict: (() -> Unit)? = null, failureMessage: String = "Bridge disconnected. Start a new session to reconnect.", complete: (T) -> Unit) {
        worker.execute {
            if (!p.active.get()) return@execute
            val result = runCatching(work)
            handler.post {
                if (pairing === p && foreground) result.fold(complete) { failure ->
                    if (failure is PhoneHttpFailure && failure.code == 409 && onConflict != null) onConflict()
                    else revoke(if (failure is PhoneHttpFailure) "$failureMessage HTTP ${failure.code}." else failureMessage)
                }
            }
        }
    }

    private fun updateTunnelStatus(p: Pairing) {
        if (!p.ownsBridge) return
        val state = PhoneTunnel.state
        if (p.tunnelState == state) return
        p.tunnelState = state
        status.text = if (state == PhoneTunnel.State.STOPPED) PhoneTunnel.State.STARTING.label else state.label
    }

    private fun poll(p: Pairing) {
        request(p, { p.api.post("poll", p.session).optJSONObject("request") }) { raw ->
            if (raw == null) {
                updateTunnelStatus(p)
                handler.postDelayed({ if (pairing === p && foreground) poll(p) }, 500)
            } else {
                val action = runCatching { PhoneAction.parse(raw, p.targets) }.getOrNull()
                if (action == null) {
                    val id = raw.optString("id")
                    if (id.isBlank() || id.length > 128) revoke("Invalid request") else result(p, id, "denied")
                } else if (!availability().canUse(action.target)) {
                    result(p, action.id, "unavailable", "${targets[action.target]} is unavailable")
                } else {
                    val permittedUid = p.shizukuCommandUid?.takeUnless { it == ROOT_UID && !p.rootShellSupported }
                    val shellUid = action.command?.let { execution.reviewShellUid(action.target, permittedUid) }
                    if (action.command != null && shellUid == null) {
                        result(p, action.id, "unavailable", getString(R.string.rc_shell_identity_unavailable))
                        return@request
                    }
                    pendingShellUid = shellUid
                    pending = action; status.text = "Approval requested"; render()
                    approvalGroup.doOnLayout { if (pending === action) controlsScroll.smoothScrollTo(0, it.top) }
                    refreshApproval(p, action)
                }
            }
        }
    }

    private fun refreshApproval(p: Pairing, action: PhoneAction) {
        handler.postDelayed({
            if (pairing === p && pending === action && foreground) {
                request(p, { p.api.post("poll", p.session).optJSONObject("request") }) { raw ->
                    if (pending === action) {
                        if (raw != null && runCatching { PhoneAction.parse(raw, p.targets) }.getOrNull() == action) {
                            refreshApproval(p, action)
                        } else {
                            pending = null; pendingShellUid = null
                            status.text = "Request withdrawn or expired"; render(); poll(p)
                        }
                    }
                }
            }
        }, 4000)
    }

    private fun decide(allow: Boolean) {
        val p = pairing ?: return
        val action = pending ?: return
        if (!foreground || !hasWindowFocus()) return
        val reviewedShellUid = pendingShellUid
        pending = null; pendingShellUid = null; render()
        if (!allow) { result(p, action.id, "denied"); return }
        status.text = "Confirming request…"
        val approvalFocus = focusGeneration
        val claimStart = SystemClock.elapsedRealtime()
        request(p, { p.api.post("claim", p.session, action.id) }, { withdrawn(p) }) { claim ->
            if (!hasWindowFocus() || action.target !in p.targets || approvalFocus != focusGeneration) {
                result(p, action.id, "cancelled"); return@request
            }
            val deadline = claimStart + claim.optLong("remaining_ms", 0L).coerceIn(0L, 120000L) - 1000L
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) { result(p, action.id, "cancelled", getString(R.string.rc_claim_expired)); return@request }
            if (!availability().canUse(action.target)) {
                result(p, action.id, "unavailable", "${targets[action.target]} is unavailable")
                return@request
            }
            val command = action.command
            if (command != null) {
                status.setText(R.string.rc_shell_running)
                execution.runShell(action.target, command, checkNotNull(reviewedShellUid), deadline) { finished ->
                    if (pairing === p && foreground) {
                        val message = when (finished.outcome) {
                            "unknown" -> getString(R.string.rc_shell_unknown)
                            "needs_user" -> getString(R.string.rc_shell_needs_access)
                            else -> "Request ${finished.outcome}"
                        }
                        result(p, action.id, finished.outcome, message, finished.report, "shell_result")
                    }
                }
                return@request
            }
            if (action.name == "execution_status") {
                result(p, action.id, "completed", content = execution.status(), contentKey = "execution")
                return@request
            }
            if (action.name == "shell_identity") {
                val sessionUid = p.shizukuCommandUid?.takeUnless { it == ROOT_UID && !p.rootShellSupported }
                if (action.target == "shizuku" && execution.reviewShellUid(action.target, sessionUid) == null) {
                    result(p, action.id, "unavailable", getString(R.string.rc_shell_identity_unavailable))
                    return@request
                }
                execution.identify(action.target) { identity ->
                    if (pairing === p && foreground) result(p, action.id, if (identity != null) "completed" else "unavailable",
                        content = identity, contentKey = "identity")
                }
                return@request
            }
            if (action.name.startsWith("cdp_")) {
                cdp.execute(action.name, action.argument) { outcome, detail ->
                    if (pairing === p && foreground) result(p, action.id, outcome, content = detail, contentKey = "detail")
                }
                return@request
            }
            if (action.name == "workspace_status") {
                status.text = "Checking the Termux workspace…"
                TermuxWorkspace.check(this, deadline) { outcome, message ->
                    if (pairing === p && foreground) result(p, action.id, outcome, message, legacyWorkspaceResult = true)
                }
                return@request
            }
            if (action.name == "open_termux") {
                result(p, action.id, "needs_user", getString(R.string.rc_termux_manual_handoff))
                return@request
            }
            if (action.name in setOf("browser_links", "browser_follow")) {
                val view = browser
                if (view == null || screen != Screen.BROWSER) { result(p, action.id, "unavailable"); return@request }
                status.text = "Review in Control browser"
                reviewing = action
                keepReviewAlive(p, action)
                handler.postDelayed({
                    if (pairing === p && reviewing === action) {
                        reviewing = null
                        view.invalidateSharedPage()
                        result(p, action.id, "cancelled", "Browser approval expired")
                    }
                }, remaining)
                view.doOnLayout {
                    if (pairing !== p || reviewing !== action) return@doOnLayout
                    if (!foreground || !hasWindowFocus() || focusGeneration != approvalFocus || visibleBrowser() !== view) {
                        reviewing = null
                        result(p, action.id, "cancelled")
                    } else if (action.name == "browser_links") {
                        view.requestVisibleSnapshot { outcome, snapshot ->
                            if (pairing === p && foreground && reviewing === action) {
                                reviewing = null
                                result(p, action.id, outcome, content = snapshot)
                            }
                        }
                    } else view.requestFollowLink(action.argument) { outcome ->
                        if (pairing === p && foreground && reviewing === action) {
                            reviewing = null
                            result(p, action.id, outcome)
                        }
                    }
                }
                return@request
            }
            val outcome = runCatching { perform(action) }.getOrDefault("failed")
            result(p, action.id, outcome)
        }
    }

    private fun keepReviewAlive(p: Pairing, action: PhoneAction) {
        handler.postDelayed({
            if (pairing === p && reviewing === action && foreground) {
                request(p, { p.api.post("poll", p.session) }) { if (reviewing === action) keepReviewAlive(p, action) }
            }
        }, 10000L)
    }

    private fun withdrawn(p: Pairing) {
        status.text = "Request withdrawn or expired"
        poll(p)
    }

    private fun perform(action: PhoneAction): String {
        val done = when (action.name) {
            "show_controls" -> {
                showScreen(Screen.HOME)
                true
            }
            "browser_open" -> !ControlExports.browserBusy && openBrowser().navigate(action.argument)
            "browser_back" -> visibleBrowser()?.goBack()
            "browser_forward" -> visibleBrowser()?.goForward()
            "browser_reload" -> visibleBrowser()?.reload()
            "browser_scroll" -> visibleBrowser()?.scrollPage(if (action.argument == "up") -1 else 1)
            else -> false
        }
        return if (done == true) "completed" else "unavailable"
    }

    private fun result(p: Pairing, id: String, outcome: String, message: String = "Request $outcome", content: JSONObject? = null,
        contentKey: String = "snapshot", legacyWorkspaceResult: Boolean = false) {
        status.text = message
        request(p, {
            // Older bridges record an unobserved workspace verification as failed.
            val reported = if (legacyWorkspaceResult && outcome == "unknown" && !p.workspaceUnknownSupported) "failed" else outcome
            p.api.post("result", p.session, id, reported, content, contentKey)
        }, { withdrawn(p) }) { poll(p) }
    }

    private fun visibleBrowser() = browser?.takeIf { screen == Screen.BROWSER && it.isShown }

    private fun openBrowser(): PhoneBrowserView {
        val view = browser ?: PhoneBrowserView(this, style,
            onBackToRc = { showScreen(Screen.HOME) }, onTabCountChanged = ::render).also {
            browser = it
            it.setBrowserForeground(foreground)
            browserHost.addView(it, FrameLayout.LayoutParams(-1, -1))
        }
        showScreen(Screen.BROWSER)
        return view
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
        val p = pairing
        p?.active?.set(false)
        if (ordinarySessionOwner?.get() === this) ordinarySessionOwner = null
        execution.cancel()
        cdp.disable()
        TermuxWorkspace.cancel(this)
        pairing = null; pending = null; pendingShellUid = null; reviewing = null; clientToken = null
        browser?.invalidateSharedPage()
        credential.text = ""; secret.text.clear()
        status.text = message; render()
        if (p != null) worker.execute {
            val disconnected = runCatching { p.session?.let { p.api.post("disconnect", it) } != null }.getOrDefault(false)
            if (p.ownsBridge) runCatching { LocalPhoneBridge.shared.close(p, disconnected) }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::execution.isInitialized && foreground && !isDestroyed) {
            if (!controllerMetadataReady && !controllerChanging) readController()
            render()
        }
        if (!hasFocus) { focusGeneration++; cancelControllerStart() }
        if (!hasFocus && ::cdp.isInitialized) {
            cancelAdbSetup(R.string.rc_adb_canceled)
            if (::execution.isInitialized) execution.cancelShell()
            cdp.disable(); debugConfirmation = false; render()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != TERMUX_PERMISSION_REQUEST || isFinishing || isDestroyed) return
        if (permissions.isNotEmpty() && permissions.singleOrNull() != TermuxWorkspace.permission) return
        termuxPermissionNotice = when {
            grantResults.isEmpty() -> TermuxPermissionNotice.CANCELLED
            permissions.size != 1 || grantResults.size != 1 -> return
            grantResults[0] == PackageManager.PERMISSION_GRANTED -> null
            grantResults[0] == PackageManager.PERMISSION_DENIED -> TermuxPermissionNotice.DENIED
            else -> return
        }
        render()
    }

    @Deprecated("Uses the platform Activity document picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        exports.onActivityResult(requestCode, resultCode, data)
    }

    override fun onResume() {
        super.onResume(); foreground = true; protectWhilePaused = false
        browser?.setBrowserForeground(true)
        BridgeAvailabilityService.resume(this)
        if (!controllerMetadataReady && !controllerChanging) readController()
        render()
    }
    override fun onPause() {
        foreground = false
        exports.dismissConfirmation()
        browser?.setBrowserForeground(false)
        if (verifyingRoot) {
            verifyingRoot = false
            execution.cancel()
            status.text = "Root check interrupted"
        }
        cancelControllerStart()
        protectWhilePaused = editingMcpToken || credential.text.isNotEmpty() || secret.text.isNotEmpty() || cloudflareToken.text.isNotEmpty()
        closeMcpTokenInput()
        cancelAdbSetup(R.string.rc_adb_canceled)
        credential.text = ""
        secret.text.clear()
        cloudflareToken.text.clear()
        cdp.disable()
        if (pairing != null) {
            showReconnectNotice = true
            revoke(getString(R.string.rc_session_left_foreground))
        } else render()
        super.onPause()
    }

    override fun onDestroy() {
        screen = Screen.HOME
        updateRouteBack()
        cancelControllerStart()
        if (pairing != null) revoke("Stopped")
        appControlObserver?.close()
        appChooser?.dismiss(); appChooser = null
        exports.close()
        exportButtons.values.forEach { it.close() }
        themeSelector.close()
        tunnelProviderChoice.close()
        clearPreparation(); closeBrowser(); execution.close(); super.onDestroy()
    }

    private companion object {
        const val TOKEN_OPTIONS_EXPANDED = "tokenOptionsExpanded"
        const val TERMUX_PERMISSION_REQUEST = 11
        const val TERMUX_PERMISSION_NOTICE = "rc.setup.termuxPermissionNotice"
        const val SELECTED_TARGETS = "rc.setup.selectedTargets"
        const val SETTINGS_OPEN = "rc.settingsOpen"
        const val ROOT_SELECTED = "rc.rootSelected"
        const val RECONNECT_AFTER_FOREGROUND_SESSION = "rc.foregroundSession.showReconnectNotice"
        // Confined to the main thread, including multiple app windows.
        var ordinarySessionOwner: WeakReference<PhoneActivity>? = null
        @Volatile var controllerStoreRevision = 0L
        val worker = Executors.newSingleThreadExecutor()
        val random = SecureRandom()
        fun randomToken(bytes: Int = 32) = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
