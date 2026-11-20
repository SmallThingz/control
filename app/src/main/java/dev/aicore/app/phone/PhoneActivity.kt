package dev.aicore.app.phone

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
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
import androidx.core.widget.doAfterTextChanged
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
    }

    private data class StandaloneBrowserState(val controlsExpanded: Boolean, val content: PhoneBrowserView.RecreationState)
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
    private var rootShellOptIn = false
    private lateinit var rootShellChoice: NativeChip
    private lateinit var backgroundChoice: NativeChip
    private lateinit var setupGroup: View
    private lateinit var approvalGroup: View
    private lateinit var controlsScroll: ControlsScroll
    private lateinit var header: View
    private lateinit var controlsDisclosure: View
    private var browserControlsExpanded = false
    private lateinit var setup: LinearLayout
    private val style by lazy { PhoneStyle(this) }
    private var externalBridge = false
    private val allowed = linkedSetOf<String>()
    private val targetChoices = mutableMapOf<String, NativeChip>()
    private val targets = linkedMapOf("termux" to "Termux", "android" to "Android", "shizuku" to "Shizuku")
    private lateinit var execution: PhoneExecution
    private lateinit var cdp: OwnedCdpSession
    private lateinit var shizukuButton: View
    private lateinit var shizukuNote: TextView
    private var debugConfirmation = false
    private lateinit var debugNote: TextView
    private lateinit var cancelDebug: View
    private lateinit var cdpButton: NativeMaterialButtonView
    private lateinit var checkButton: NativeMaterialButtonView
    private lateinit var startButton: NativeMaterialButtonView
    private lateinit var fields: LinearLayout
    private lateinit var launchBrowser: NativeMaterialButtonView
    private lateinit var termuxAccess: View
    private lateinit var termuxNote: TextView
    private var termuxPermissionNotice: TermuxPermissionNotice? = null
    private lateinit var origin: EditText
    private lateinit var secret: EditText
    private lateinit var status: TextView
    private lateinit var approval: LinearLayout
    private lateinit var summary: TextView
    private lateinit var stop: View
    private var tokenOptionsExpanded = false
    private lateinit var tokenDisclosure: NativeMaterialButtonView
    private lateinit var tokenOptions: LinearLayout
    private lateinit var prepare: NativeMaterialButtonView
    private lateinit var supply: View
    private lateinit var adbSetup: NativeMaterialButtonView
    private lateinit var suppliedTokenForm: View
    private lateinit var suppliedTokenField: NativeLabeledTextField
    private lateinit var discard: View
    private lateinit var reveal: NativeMaterialButtonView
    private lateinit var credential: TextView
    private lateinit var copyCredential: View
    private lateinit var browserHost: FrameLayout
    private lateinit var browserSessionBar: View
    private lateinit var browserSessionStatus: TextView
    private lateinit var connection: TextView
    private lateinit var entryActions: View
    private lateinit var appControlEntry: NativeMaterialButtonView
    private lateinit var appControlPanel: LinearLayout
    private lateinit var appControlNote: TextView
    private lateinit var appControlPermission: NativeMaterialButtonView
    private lateinit var appControlChoose: NativeMaterialButtonView
    private lateinit var appControlStart: NativeMaterialButtonView
    private lateinit var appControlOpen: View
    private lateinit var appControlStop: NativeMaterialButtonView
    private lateinit var rememberControllerChoice: NativeChip
    private lateinit var controllerNote: TextView
    private lateinit var forgetControllerButton: NativeMaterialButtonView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showReconnectNotice = savedInstanceState?.getBoolean(RECONNECT_AFTER_FOREGROUND_SESSION) == true
        tokenOptionsExpanded = savedInstanceState?.getBoolean(TOKEN_OPTIONS_EXPANDED) == true
        val savedTermuxPermissionNotice = savedInstanceState?.getString(TERMUX_PERMISSION_NOTICE)
        termuxPermissionNotice = TermuxPermissionNotice.entries.firstOrNull { it.name == savedTermuxPermissionNotice }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        title = "Remote Control"
        val body = column().apply { setBackgroundColor(style.componentPalette.surface) }
        ViewCompat.setOnApplyWindowInsetsListener(body) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        header = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16), dp(4), dp(8), dp(4))
            addView(style.text("Remote Control", heading = true), LinearLayout.LayoutParams(0, -2, 1f))
            controlsDisclosure = style.icon(R.drawable.rc_session_controls, "Hide session controls", ::toggleBrowserControls).apply {
                ViewCompat.setStateDescription(this, "Expanded")
            }
            addView(controlsDisclosure, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(style.icon(R.drawable.rc_close, "Close Remote Control") {
                CrossAppSessionService.stop(); finish()
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        body.addView(header)
        browserSessionBar = createBrowserSessionBar().also { bar ->
            body.addView(bar, LinearLayout.LayoutParams(-1, -2).apply {
                marginStart = dp(12); marginEnd = dp(12); topMargin = dp(4); bottomMargin = dp(4)
            })
        }
        val panel = column().apply { setPaddingRelative(dp(12), dp(4), dp(12), dp(12)) }
        controlsScroll = ControlsScroll(this).apply { addView(panel) }
        body.addView(controlsScroll, LinearLayout.LayoutParams(-1, -2))
        browserHost = FrameLayout(this)
        body.addView(browserHost, LinearLayout.LayoutParams(-1, 0, 2f))
        setContentView(body)
        fun group(content: View, index: Int = panel.childCount): View = NativeSurface(this, NativeSurfaceStyle(
            style.componentPalette.raised, cornerRadiusDp = 14f,
            outlineColor = style.componentPalette.outline, outlineWidthDp = 1f,
        )).apply {
            addView(content, FrameLayout.LayoutParams(-1, -2))
            panel.addView(this, index, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        fun block() = column().apply { setPaddingRelative(dp(12), dp(10), dp(12), dp(10)) }
        val state = block(); group(state)
        val initialStatus = if (showReconnectNotice) getString(R.string.rc_session_reconnect) else "Not connected"
        status = style.text(initialStatus).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            doAfterTextChanged { text -> if (browserSessionStatus.isShown) browserSessionStatus.text = text }
        }; state.addView(status)
        connection = style.text(secondary = true); state.addView(connection)
        setup = block(); setupGroup = group(setup)
        setup.addView(style.text("Allowed targets").apply { isAccessibilityHeading = true })
        val targetRows = NativeGroupLayout(this, cornerRadiusDp = 10f).apply {
            val palette = style.componentPalette
            setPaletteImmediately(palette.surface, palette.outline)
        }
        setup.addView(targetRows, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        for ((key, label) in targets) {
            val choice = style.checkbox(label).apply {
                isChecked = key in allowed
                onCheckedChange = { checked ->
                    if (checked) allowed.add(key) else allowed.remove(key)
                    if (key == "android" && !checked) {
                        debugConfirmation = false
                        cdp.disable()
                        browser?.invalidateSharedPage()
                    }
                    render()
                }
            }
            targetRows.addRow(choice, NativeGroupLayout.LayoutParams(-1, -2).apply {
                dividerTop = targetChoices.isNotEmpty()
            })
            targetChoices[key] = choice
        }
        rootShellChoice = style.checkbox(getString(R.string.rc_shizuku_root_opt_in)).apply {
            filterTouchesWhenObscured = true
            onCheckedChange = { rootShellOptIn = it }
        }
        setup.addView(rootShellChoice)
        launchBrowser = button("Open browser") {
            if (adbOffer == null && !editingMcpToken && !CrossAppSessionService.ownsSession) openBrowser()
        }
        shizukuNote = style.text(secondary = true); setup.addView(shizukuNote)
        shizukuButton = button("Request Shizuku access") {
            runCatching { execution.requestPermission() }.onFailure {
                status.setText(if (execution.shizukuNeedsPermissionSettings()) R.string.rc_shizuku_access_help else R.string.rc_shizuku_request_failed)
            }
        }; setup.addView(shizukuButton)
        debugNote = style.text(secondary = true)
        state.addView(debugNote)
        cancelDebug = button("Cancel debugging setup") { debugConfirmation = false; render() }; state.addView(cancelDebug)
        cdpButton = button("Enable browser debugging") { toggleDebugging() }; state.addView(cdpButton)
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
        setup.addView(style.text("Connection").apply {
            isAccessibilityHeading = true
            setPaddingRelative(0, dp(8), 0, dp(4))
        })
        setup.addView(choices("On this phone", "Existing bridge") {
            cancelControllerStart()
            rememberController = false
            externalBridge = it
            if (it) clearPreparation()
            render()
        })
        fields = column(); setup.addView(fields)
        origin = field("Bridge origin", false)
        secret = field("Pairing token", true)
        origin.nextFocusForwardId = secret.id
        rememberControllerChoice = style.checkbox(getString(R.string.rc_controller_remember)).apply {
            onCheckedChange = { checked -> rememberController = checked }
        }; setup.addView(rememberControllerChoice)
        startButton = button("Start session", true) { start() }; setup.addView(startButton)
        tokenDisclosure = button(getString(R.string.rc_token_options)) {
            tokenOptionsExpanded = !tokenOptionsExpanded
            render()
        }; setup.addView(tokenDisclosure)
        tokenOptions = column(); setup.addView(tokenOptions)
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
            }).apply { setSupportingText("Enter a fresh 64-character lowercase hexadecimal token generated on your host.") }
            addView(suppliedTokenField)
            addView(button("Use token", primary = true) { acceptSuppliedMcpToken() })
            addView(button("Cancel token entry") { closeMcpTokenInput(dismissKeyboard = true); render(); supply.requestFocus() })
        }; tokenOptions.addView(suppliedTokenForm)
        adbSetup = button("Allow ADB setup") {
            if (adbOffer == null) beginAdbSetup() else { cancelAdbSetup(R.string.rc_adb_canceled); render() }
        }; tokenOptions.addView(adbSetup)
        discard = button("Discard MCP token") { clearPreparation(); status.text = "Token discarded"; render() }
        tokenOptions.addView(discard)
        checkButton = button("Test connection") {
            val token = clientToken?.value
            val p = pairing
            if (token != null && p != null) {
                style.bindButton(checkButton, false)
                status.text = "Checking local MCP connection…"
                request(p, { runCatching { PhoneMcpCheck.check(token) }.getOrDefault("Local MCP check failed.") }) {
                    status.text = it
                    style.bindButton(checkButton, true)
                }
            }
        }; state.addView(checkButton)
        reveal = button("Show MCP token") {
            if (credential.text.isEmpty()) (clientToken ?: preparedToken)?.disclosure?.let(::showToken) else credential.text = ""
            render()
        }; state.addView(reveal)
        credential = style.text().apply { isSaveEnabled = false }; state.addView(credential)
        copyCredential = button(getString(R.string.rc_token_copy)) { copyGeneratedMcpToken() }; state.addView(copyCredential)
        stop = button(getString(R.string.rc_session_stop)) { revoke("Stopped") }; state.addView(stop)
        buildAppControl(state)
        controllerNote = style.text(secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        state.addView(controllerNote)
        backgroundChoice = style.checkbox(getString(R.string.rc_background_enable)).apply {
            filterTouchesWhenObscured = true
            onCheckedChange = ::setBackgroundAvailability
        }
        state.addView(backgroundChoice)
        forgetControllerButton = button(getString(R.string.rc_controller_forget)) { forgetController() }; state.addView(forgetControllerButton)
        approval = block(); approvalGroup = group(approval, index = 0)
        approval.addView(style.text(getString(R.string.rc_review_request)).apply { isAccessibilityHeading = true })
        summary = style.text().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE }; approval.addView(summary)
        approval.addView(style.actionPair(button("Allow once", true) { decide(true) }, button("Deny") { decide(false) }),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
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
        allowed.addAll(availability().initialSelection(restoredTargets))
        appControlObserver = CrossAppSessionService.observe { if (foreground && !isDestroyed) render() }
        readController()
        val retainedBrowser = lastNonConfigurationInstance as? StandaloneBrowserState
        when {
            retainedBrowser != null -> openBrowser(retainedBrowser.controlsExpanded)
                .restoreAfterRecreation(retainedBrowser.content)
            savedInstanceState?.containsKey(EMPTY_BROWSER_CONTROLS_EXPANDED) == true ->
                openBrowser(savedInstanceState.getBoolean(EMPTY_BROWSER_CONTROLS_EXPANDED))
            else -> render()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(SELECTED_TARGETS, ArrayList(allowed))
        outState.putBoolean(TOKEN_OPTIONS_EXPANDED, tokenOptionsExpanded)
        termuxPermissionNotice?.let { outState.putString(TERMUX_PERMISSION_NOTICE, it.name) }
        // A restored activity can explain the ended session without retaining its authority or page.
        if (showReconnectNotice || pairing != null) outState.putBoolean(RECONNECT_AFTER_FOREGROUND_SESSION, true)
        if (!protectWhilePaused && isStandaloneBrowser() && browser?.canRestoreEmptyBrowser == true) {
            // The key's presence means the empty standalone browser was open.
            outState.putBoolean(EMPTY_BROWSER_CONTROLS_EXPANDED, browserControlsExpanded)
        }
    }

    override fun onRetainNonConfigurationInstance(): Any? {
        val view = browser ?: return null
        if (protectWhilePaused || !isStandaloneBrowser() || view.canRestoreEmptyBrowser) return null
        // Browser history and address drafts stay in memory across configuration changes.
        return StandaloneBrowserState(browserControlsExpanded, view.captureForRecreation())
    }

    private fun createBrowserSessionBar(): View {
        val palette = style.componentPalette
        val details = column().apply {
            addView(style.text(getString(R.string.rc_browser_session)))
            browserSessionStatus = style.text(secondary = true).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(browserSessionStatus)
        }
        val stopSession = button(getString(R.string.rc_browser_stop)) { revoke("Stopped") }.apply {
            contentDescription = getString(R.string.rc_session_stop)
            tooltipText = contentDescription
        }
        val row = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(12), 0, dp(4), 0)
            addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            addView(stopSession, LinearLayout.LayoutParams(-2, -2))
        }
        return NativeSurface(this, NativeSurfaceStyle(palette.raised, cornerRadiusDp = 12f,
            outlineColor = palette.outline, outlineWidthDp = 1f)).apply {
            visibility = View.GONE
            addView(row, FrameLayout.LayoutParams(-1, -2))
        }
    }

    private fun toggleBrowserControls() {
        val expanding = !browserControlsExpanded
        val moveFocus = controlsDisclosure.hasFocus() || browser?.sessionControlsHasFocus() == true ||
            (!expanding && controlsScroll.hasFocus())
        browserControlsExpanded = expanding
        render()
        if (moveFocus) {
            if (expanding) controlsDisclosure.requestFocus() else browser?.focusSessionControls()
        }
    }

    private fun toggleDebugging() {
        val view = browser ?: return
        if (cdp.isEnabled) { cdp.disable(); render(); return }
        val availability = availability()
        if (!foreground || !hasWindowFocus() || "android" !in allowed || !availability.canOfferBrowserDebugging) return
        if (!debugConfirmation) { debugConfirmation = true; render(); return }
        debugConfirmation = false
        render()
        cdp.enable(view) { enabled ->
            if (foreground && browser === view) {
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

    private fun controllerForNormalStart(): RememberedControllerProfile? = if (externalBridge) {
        savedController(RememberedControllerKind.EXISTING_BRIDGE_PAIRING)?.takeIf {
            val enteredOrigin = origin.text.toString().trim()
            secret.text.isBlank() && (enteredOrigin.isEmpty() || enteredOrigin == it.origin)
        }
    } else savedController(RememberedControllerKind.ON_DEVICE_MCP)?.takeIf { preparedToken == null }

    private fun canStartController() = foreground && hasWindowFocus() && !isFinishing && !isDestroyed && pairing == null &&
        !editingMcpToken && adbOffer == null && !CrossAppSessionService.ownsSession && !controllerChanging &&
        ordinarySessionOwner?.get() == null && controllerMetadataReady && controllerStart == null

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
                if (!admitted() || !canStartController()) { readController(); render(); return@post }
                if (loaded is RememberedControllerRead.Ready) use(loaded.value)
                else {
                    controllerMessage = R.string.rc_controller_load_failed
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
                        else if (launchBrowser.isShown) launchBrowser.requestFocus()
                        else if (controlsDisclosure.isShown) controlsDisclosure.requestFocus()
                    }
                }
            }
        }
    }

    private fun canSupplyMcpToken() = foreground && hasWindowFocus() && !isFinishing && !isDestroyed &&
        pairing == null && !externalBridge && browser == null && !editingMcpToken && !CrossAppSessionService.ownsSession &&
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

    private fun buildAppControl(state: LinearLayout) {
        appControlEntry = button(getString(R.string.rc_cross_app_open_setup)) {
            appControlExpanded = !appControlExpanded
            if (!appControlExpanded) cancelControllerStart()
            render()
        }
        entryActions = style.actionPair(launchBrowser, appControlEntry)
        state.addView(entryActions, state.indexOfChild(connection) + 1, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        appControlPanel = column().apply {
            appControlNote = style.text(secondary = true).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            addView(appControlNote)
            appControlPermission = button("") { openAppControlSettings() }; addView(appControlPermission)
            appControlChoose = button(getString(R.string.rc_cross_app_choose)) { chooseAppControlTarget() }; addView(appControlChoose)
            appControlStart = button(getString(R.string.rc_cross_app_start), true) { startAppControl() }; addView(appControlStart)
            appControlOpen = button(getString(R.string.rc_cross_app_open_selected)) { openControlledApp() }; addView(appControlOpen)
            appControlStop = button(getString(R.string.rc_cross_app_stop)) { CrossAppSessionService.stop(); render() }; addView(appControlStop)
        }; state.addView(appControlPanel)
    }

    private fun renderAppControl(available: Boolean, owned: Boolean) {
        fun visible(show: Boolean) = if (show) View.VISIBLE else View.GONE
        appControlEntry.visibility = visible(available && !owned)
        appControlEntry.label.setText(getString(if (appControlExpanded) R.string.rc_cross_app_close_setup else R.string.rc_cross_app_open_setup))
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
        appControlStop.visibility = visible(owned)
        style.bindButton(appControlStop, current != CrossAppStatus.STOPPING)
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
        val running = pairing != null
        val appControlOwned = CrossAppSessionService.ownsSession
        val openingController = controllerStart != null || controllerChanging
        fun visible(value: Boolean) = if (value) View.VISIBLE else View.GONE
        val pairedBrowser = running && browser != null
        setupGroup.visibility = visible(!running && !appControlOwned)
        stop.visibility = visible(running && !pairedBrowser)
        renderAppControl(!running && !externalBridge && browser == null && !editingMcpToken && adbOffer == null, appControlOwned)
        fields.visibility = visible(externalBridge)
        val availability = availability()
        val shizuku = availability.shizukuState
        val termux = availability.termuxInstallation
        allowed.retainAll(availability.effective(allowed))
        val offerRootShell = "shizuku" in allowed && availability.shizukuCommandUid(rootOptIn = true) == ROOT_UID
        if (!offerRootShell) rootShellOptIn = false
        rootShellChoice.visibility = visible(offerRootShell && !running)
        rootShellChoice.bindChecked(rootShellOptIn, !openingController)
        for ((key, choice) in targetChoices) {
            val usable = availability.canUse(key)
            val label = targets.getValue(key)
            val state = when (key) {
                "termux" -> when (termux) {
                    TermuxInstallation.NOT_FOUND -> R.string.rc_target_not_found
                    TermuxInstallation.DISABLED -> R.string.rc_target_disabled
                    TermuxInstallation.NO_LAUNCH_ACTIVITY -> R.string.rc_target_no_launch_activity
                    TermuxInstallation.READY -> null
                }
                "shizuku" -> when (shizuku) {
                    "unavailable" -> R.string.rc_target_not_found
                    "disabled" -> R.string.rc_target_disabled
                    "stopped" -> R.string.rc_target_service_stopped
                    "unsupported" -> R.string.rc_target_service_unsupported
                    "permission_required" -> R.string.rc_target_permission_needed
                    "denied" -> R.string.rc_target_permission_denied
                    "granted" -> R.string.rc_shizuku_root_target.takeIf { availability.shizukuUid == ROOT_UID }
                    else -> null
                }
                else -> null
            }
            choice.text = if (state == null) label else getString(R.string.rc_target_state, label, getString(state))
            choice.bindChecked(key in allowed, usable && !running && !openingController)
        }
        style.bindButton(startButton, allowed.isNotEmpty() && !editingMcpToken && adbOffer == null && !appControlOwned &&
            controllerMetadataReady && ordinarySessionOwner?.get() == null && !openingController, primary = true)
        rememberControllerChoice.visibility = visible(!editingMcpToken && adbOffer == null)
        rememberControllerChoice.bindChecked(rememberController, controllerMetadataReady && !openingController)
        val shizukuNeedsSettings = shizuku == "denied" && execution.shizukuNeedsPermissionSettings()
        val shizukuHelp = when {
            shizuku == "stopped" -> R.string.rc_shizuku_start_service
            shizuku == "unsupported" -> R.string.rc_shizuku_update_service
            shizukuNeedsSettings -> R.string.rc_shizuku_access_help
            offerRootShell -> R.string.rc_shizuku_root_identity
            shizuku == "granted" && "shizuku" !in allowed -> R.string.rc_shizuku_select
            else -> null
        }
        shizukuNote.text = shizukuHelp?.let { getString(it) }.orEmpty()
        shizukuNote.visibility = visible(shizukuHelp != null)
        shizukuButton.visibility = visible(shizuku in setOf("permission_required", "denied") && !shizukuNeedsSettings)
        if (!availability.canOfferBrowserDebugging) debugConfirmation = false
        val remoteBrowserAllowed = "android" in allowed
        cdpButton.visibility = visible(browser != null && remoteBrowserAllowed && (cdp.isEnabled || availability.canOfferBrowserDebugging))
        val debugReason = availability.browserDebuggingUnavailableReason
        debugNote.visibility = visible(browser != null && remoteBrowserAllowed && (debugConfirmation || debugReason != null))
        debugNote.text = if (debugConfirmation) getString(R.string.rc_debug_disclosure) else debugReason.orEmpty()
        cancelDebug.visibility = visible(browser != null && remoteBrowserAllowed && debugConfirmation)
        cdpButton.label.setText(when {
            cdp.isEnabled -> "Disable browser debugging"
            debugConfirmation -> "Confirm browser debugging"
            else -> "Enable browser debugging"
        })
        val termuxSelected = "termux" in allowed
        val termuxPermitted = termuxSelected && TermuxWorkspace.permitted(this)
        if (!termuxSelected || termuxPermitted) termuxPermissionNotice = null
        val termuxDenied = termuxPermissionNotice == TermuxPermissionNotice.DENIED
        val canRequestTermux = !termuxDenied || shouldShowRequestPermissionRationale(TermuxWorkspace.permission)
        val termuxHelp = when {
            termux == TermuxInstallation.NOT_FOUND -> R.string.rc_termux_install
            termux == TermuxInstallation.DISABLED -> R.string.rc_termux_enable
            termuxPermitted -> R.string.rc_termux_external_apps
            !termuxSelected -> null
            termuxDenied && !canRequestTermux -> R.string.rc_termux_permission_settings
            termuxDenied -> R.string.rc_termux_permission_denied
            termuxPermissionNotice == TermuxPermissionNotice.CANCELLED -> R.string.rc_termux_permission_cancelled
            else -> R.string.rc_termux_permission_needed
        }
        val termuxMessage = termuxHelp?.let { getString(it) }.orEmpty()
        if (!TextUtils.equals(termuxNote.text, termuxMessage)) termuxNote.text = termuxMessage
        termuxNote.visibility = visible(termuxHelp != null)
        termuxAccess.visibility = visible(termuxSelected && !termuxPermitted && canRequestTermux)
        launchBrowser.visibility = visible(browser == null && !editingMcpToken && adbOffer == null && !appControlOwned && (!running || remoteBrowserAllowed))
        style.bindButton(launchBrowser, !openingController)
        entryActions.visibility = visible(launchBrowser.visibility == View.VISIBLE || appControlEntry.visibility == View.VISIBLE)
        checkButton.visibility = visible(running && clientToken != null)
        val canSetUpBearer = !running && !externalBridge && !editingMcpToken && !appControlOwned && !openingController
        val canPrepare = canSetUpBearer && adbOffer == null
        tokenDisclosure.visibility = visible(canPrepare)
        tokenOptions.visibility = visible(editingMcpToken || adbOffer != null || (canSetUpBearer && tokenOptionsExpanded))
        tokenDisclosure.label.setText(getString(if (tokenOptionsExpanded) R.string.rc_token_options_hide else R.string.rc_token_options))
        ViewCompat.setStateDescription(tokenDisclosure, getString(if (tokenOptionsExpanded)
            R.string.rc_controls_expanded else R.string.rc_controls_collapsed))
        prepare.visibility = visible(canPrepare)
        prepare.label.setText(if (preparedToken == null) "Prepare MCP token" else "Replace MCP token")
        supply.visibility = visible(canPrepare && browser == null)
        adbSetup.visibility = visible(canSetUpBearer && browser == null)
        adbSetup.label.setText(adbOffer?.let { getString(R.string.rc_adb_active_label, it.code) } ?: "Allow ADB setup")
        suppliedTokenForm.visibility = visible(editingMcpToken)
        discard.visibility = visible(canPrepare && preparedToken != null)
        reveal.visibility = visible(!editingMcpToken && adbOffer == null && (clientToken ?: preparedToken)?.disclosure != null)
        reveal.label.setText(if (credential.text.isEmpty()) "Show MCP token" else "Hide MCP token")
        credential.visibility = visible(credential.text.isNotEmpty())
        copyCredential.visibility = credential.visibility
        val standaloneBrowser = isStandaloneBrowser()
        val requiresControls = pairedBrowser && (pending != null || debugConfirmation || cdp.isEnabled ||
            credential.text.isNotEmpty())
        val compactBrowser = (standaloneBrowser || pairedBrowser) && !browserControlsExpanded && !requiresControls
        header.visibility = visible(!compactBrowser)
        controlsDisclosure.visibility = visible((standaloneBrowser || pairedBrowser) && browserControlsExpanded && !requiresControls)
        browser?.showCompactSessionActions(compactBrowser)
        controlsScroll.limitPercent = when {
            browser == null -> 100
            pending != null -> 75
            else -> 45
        }
        controlsScroll.visibility = visible(!compactBrowser)
        browserSessionBar.visibility = visible(pairedBrowser)
        browserSessionStatus.visibility = visible(pairedBrowser && compactBrowser)
        status.visibility = visible(!appControlOwned && (!pairedBrowser || !compactBrowser))
        if (pairedBrowser && compactBrowser && !TextUtils.equals(browserSessionStatus.text, status.text)) {
            browserSessionStatus.text = status.text
        }
        if (protectWhilePaused || editingMcpToken || (!running && externalBridge) || credential.visibility == View.VISIBLE) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        approvalGroup.visibility = visible(pending != null)
        val offered = pairing?.targets ?: allowed
        val usable = availability.effective(offered)
        val authorized = usable.mapNotNull(targets::get).joinToString(", ")
        val lost = (offered - usable).mapNotNull(targets::get).joinToString(", ")
        connection.visibility = visible(running || appControlOwned)
        connection.text = if (appControlOwned) {
            val selection = CrossAppSessionService.currentSelection
            "http://127.0.0.1:8766/mcp\n" + (selection?.let { getString(R.string.rc_cross_app_choice, it.label, it.packageName) }
                ?: getString(R.string.rc_cross_app_mode))
        }
        else (if (externalBridge) pairing?.address ?: origin.text.toString().ifBlank {
            savedController(RememberedControllerKind.EXISTING_BRIDGE_PAIRING)?.origin ?: "Existing bridge"
        } else "http://127.0.0.1:8766/mcp") +
            "\n" + authorized.ifEmpty { if (running) "No available targets" else "Choose a target" } +
            if (lost.isEmpty()) "" else "\nUnavailable: $lost"
        renderController()
        summary.text = pending?.let { action ->
            val description = action.command?.review(checkNotNull(pendingShellUid), useTermux = action.target == "termux") ?: action.description
            "${targets[action.target]} · $description"
        }.orEmpty()

    }

    private class ControlsScroll(context: android.content.Context) : ScrollView(context) {
        var limitPercent = 100
            set(value) {
                if (field == value) return
                field = value
                requestLayout()
            }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val height = if (limitPercent < 100 && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
                MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec) * limitPercent / 100, MeasureSpec.AT_MOST)
            } else heightMeasureSpec
            super.onMeasure(widthMeasureSpec, height)
        }
    }

    private fun renderController() {
        val stored = savedController()
        val canChangeBackground = pairing == null && !CrossAppSessionService.ownsSession && !externalBridge &&
            !editingMcpToken && adbOffer == null && stored?.kind == RememberedControllerKind.ON_DEVICE_MCP
        backgroundChoice.visibility = if (canChangeBackground) View.VISIBLE else View.GONE
        backgroundChoice.bindChecked(stored != null && BridgeAvailabilityService.profileId(this) == stored.id,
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

    private fun isStandaloneBrowser() = browser != null && pairing == null && pending == null && reviewing == null &&
        !externalBridge && !editingMcpToken && !cdp.isEnabled && !debugConfirmation && credential.text.isEmpty()

    private fun start() {
        if (!controllerMetadataReady && !controllerChanging) { readController(); render(); return }
        if (!canStartController()) return
        val effective = availability().effective(allowed)
        if (effective.isEmpty()) { render(); return }
        val profile = controllerForNormalStart()
        if (profile != null) {
            loadController(profile) { saved ->
                if (controllerForNormalStart() != profile) { render(); return@loadController }
                val refreshed = availability().effective(allowed)
                if (refreshed.isEmpty()) { render(); return@loadController }
                val address = saved.profile.origin
                if (address == null) startPairing(refreshed, mcp = requireNotNull(McpBearer.supplied(saved.bearer)))
                else startPairing(refreshed, address = address, bridgeBearer = saved.bearer)
            }
        } else if (externalBridge) {
            startPairing(effective, address = origin.text.toString().trim(), bridgeBearer = secret.text.toString().trim(), save = rememberController)
        } else {
            val bearer = preparedToken
            if (bearer == null && controllerRead == RememberedControllerRead.Unavailable) {
                controllerMessage = R.string.rc_controller_choose_new; render(); return
            }
            startPairing(effective, mcp = bearer ?: McpBearer.generated(randomToken()), save = rememberController)
        }
    }

    private fun startPairing(effective: Set<String>, mcp: McpBearer? = null, address: String? = null,
        bridgeBearer: String? = null, save: Boolean = false) {
        val local = mcp != null
        val endpoint = address ?: "http://127.0.0.1:8765"
        val token = if (local) randomToken() else requireNotNull(bridgeBearer)
        val api = try { PhoneTransport(endpoint, token) }
            catch (e: IllegalArgumentException) { status.text = e.localizedMessage; render(); return }
        rememberController = false
        clearPreparation()
        val shizukuCommandUid = if ("shizuku" in effective) availability().shizukuCommandUid(rootShellOptIn) else null
        val p = Pairing(api, effective, endpoint, shizukuCommandUid)
        rootShellOptIn = false
        style.bindButton(checkButton, true)
        showReconnectNotice = false
        pairing = p
        ordinarySessionOwner = WeakReference(this)
        secret.text.clear()
        clientToken = mcp; status.text = "Connecting…"
        if (save) {
            val kind = if (local) RememberedControllerKind.ON_DEVICE_MCP else RememberedControllerKind.EXISTING_BRIDGE_PAIRING
            rememberController(kind, address, mcp?.value ?: token)
        }
        render()
        request(p, {
            if (local) {
                val pairingToken = checkNotNull(LocalPhoneBridge.shared.open(p, requireNotNull(mcp).value, token)) {
                    "On-device bridge could not start."
                }
                p.ownsBridge = true
                p.api = PhoneTransport(endpoint, pairingToken)
            }
            if (!p.active.get()) return@request
            val session = api.post("session", targets = p.targets)
            val id = session.getString("session")
            require(id.matches(Regex("[0-9a-f]{32}"))) { "Invalid bridge session." }
            p.session = id
            p.workspaceUnknownSupported = session.optBoolean("workspace_unknown", false)
            p.rootShellSupported = session.optBoolean("root_shell", false)
        }, failureMessage = if (local) "Could not start the on-device session." else "Could not connect to the selected bridge.") {
            status.text = "Connected · waiting for a request"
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

    private fun poll(p: Pairing) {
        request(p, { p.api.post("poll", p.session).optJSONObject("request") }) { raw ->
            if (raw == null) {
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
            if (!hasWindowFocus() || action.target !in p.targets ||
                (action.command != null && approvalFocus != focusGeneration)) {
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
                if (view == null) { result(p, action.id, "unavailable"); return@request }
                status.text = "Review in RC browser"
                reviewing = action
                keepReviewAlive(p, action)
                handler.postDelayed({
                    if (pairing === p && reviewing === action) {
                        reviewing = null
                        view.invalidateSharedPage()
                        result(p, action.id, "cancelled", "Browser approval expired")
                    }
                }, remaining)
                if (action.name == "browser_links") {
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
                val owner = pairing
                val page = browser
                if (page != null && !browserControlsExpanded) {
                    browserControlsExpanded = true
                    render()
                }
                controlsScroll.doOnLayout {
                    if (foreground && pairing === owner && browser === page && pending == null &&
                        controlsScroll.isShown && (page == null || browserControlsExpanded)) {
                        controlsScroll.smoothScrollTo(0, 0)
                    }
                }
                true
            }
            "browser_open" -> openBrowser().navigate(action.argument)
            "browser_back" -> browser?.goBack()
            "browser_forward" -> browser?.goForward()
            "browser_reload" -> browser?.reload()
            "browser_scroll" -> browser?.scrollPage(if (action.argument == "up") -1 else 1)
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

    private fun openBrowser(controlsExpanded: Boolean = false): PhoneBrowserView = browser ?: PhoneBrowserView(
        this, style, onClose = ::closeBrowser, onShowSessionControls = ::toggleBrowserControls, onExit = ::finish,
    ).also {
        browserControlsExpanded = controlsExpanded
        browser = it; browserHost.addView(it, FrameLayout.LayoutParams(-1, -1))
        render()
    }

    private fun closeBrowser() {
        val view = browser ?: return
        debugConfirmation = false
        cdp.disable()
        browser = null; view.invalidateSharedPage(); browserHost.removeView(view); view.dispose()
        render()
    }

    private fun revoke(message: String) {
        val p = pairing
        p?.active?.set(false)
        if (ordinarySessionOwner?.get() === this) ordinarySessionOwner = null
        execution.cancel()
        cdp.disable()
        TermuxWorkspace.cancel(this)
        pairing = null; pending = null; pendingShellUid = null; reviewing = null; clientToken = null
        credential.text = ""; secret.text.clear()
        closeBrowser(); status.text = message; render()
        if (p != null) worker.execute {
            val disconnected = runCatching { p.session?.let { p.api.post("disconnect", it) } != null }.getOrDefault(false)
            if (p.ownsBridge) LocalPhoneBridge.shared.close(p, disconnected)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::execution.isInitialized && foreground) {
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

    override fun onResume() {
        super.onResume(); foreground = true; protectWhilePaused = false
        BridgeAvailabilityService.resume(this)
        if (!controllerMetadataReady && !controllerChanging) readController()
        render()
    }
    override fun onPause() {
        foreground = false
        rootShellOptIn = false
        cancelControllerStart()
        protectWhilePaused = editingMcpToken || credential.text.isNotEmpty() || (!secret.text.isNullOrEmpty())
        closeMcpTokenInput()
        cancelAdbSetup(R.string.rc_adb_canceled)
        credential.text = ""
        secret.text.clear()
        cdp.disable()
        if (pairing != null) {
            showReconnectNotice = true
            revoke("Session ended when Remote Control left the foreground.")
        } else render()
        super.onPause()
    }

    override fun onDestroy() {
        cancelControllerStart()
        if (pairing != null) revoke("Stopped")
        appControlObserver?.close()
        appChooser?.dismiss(); appChooser = null
        clearPreparation(); closeBrowser(); execution.close(); super.onDestroy()
    }

    private companion object {
        const val TOKEN_OPTIONS_EXPANDED = "tokenOptionsExpanded"
        const val TERMUX_PERMISSION_REQUEST = 11
        const val TERMUX_PERMISSION_NOTICE = "rc.setup.termuxPermissionNotice"
        const val SELECTED_TARGETS = "rc.setup.selectedTargets"
        const val EMPTY_BROWSER_CONTROLS_EXPANDED = "rc.emptyBrowser.controlsExpanded"
        const val RECONNECT_AFTER_FOREGROUND_SESSION = "rc.foregroundSession.showReconnectNotice"
        // Confined to the main thread, including multiple app windows.
        var ordinarySessionOwner: WeakReference<PhoneActivity>? = null
        @Volatile var controllerStoreRevision = 0L
        val worker = Executors.newSingleThreadExecutor()
        val random = SecureRandom()
        fun randomToken(bytes: Int = 32) = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
