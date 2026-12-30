package dev.aicore.app.phone

import java.lang.ref.WeakReference
import android.view.View
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import dev.aicore.app.phone.browser.BrowserBackend
import dev.aicore.app.phone.browser.cdp.OwnedCdpAction
import dev.aicore.app.phone.browser.cdp.InstalledCdpSession
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import dev.aicore.app.R
import dev.aicore.app.phone.crossapp.CrossAppClaim
import dev.aicore.app.phone.crossapp.CrossAppClose
import dev.aicore.app.phone.crossapp.CrossAppConsent
import dev.aicore.app.phone.crossapp.CrossAppSessionService
import dev.aicore.app.phone.crossapp.SessionCrossAppTransport
import dev.aicore.app.phone.crossapp.crossAppPermissionGranted
import dev.aicore.app.phone.crossapp.crossAppScreenOpen
import dev.aicore.app.phone.crossapp.toJson
import dev.aicore.app.phone.crossapp.toWindowInventoryJson
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpRoute
import dev.aicore.app.phone.mcp.AndroidMcpSavedFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Owns one bridge session and its shell executor, with an optional visible Activity. */
internal class PhoneSession(
    context: Context,
    private var api: PhoneTransport,
    targets: Set<String>,
    private var shizukuCommandUid: Int?,
    private val execution: PhoneExecution,
    val mcp: McpBearer?,
    private val backgroundNotificationsMissing: Boolean,
    private var closeExecutionOnStop: Boolean = false,
) {
    interface Presentation {
        val foreground: Boolean
        val focused: Boolean
        fun canPresentIntegrationOffer(session: PhoneSession, offer: PhoneIntegrationOffer): Boolean = foreground
        val focusGeneration: Long
        fun onStatus(session: PhoneSession, message: String)
        fun onDetached(session: PhoneSession, message: String)
        fun onIntegrationApprovalChanged(session: PhoneSession)
        fun onAppControlReadinessChanged(session: PhoneSession) {}
        fun onOAuthConsentChanged(session: PhoneSession, consent: PendingOAuthConsent?) {}
        fun ownsOAuthConsentSurface(session: PhoneSession, surface: View, consent: PendingOAuthConsent): Boolean = false
        fun canRespondToIntegrationAsAgent(offer: PhoneIntegrationOffer): Boolean = false
        fun respondToIntegrationAsAgent(offer: PhoneIntegrationOffer, accept: Boolean): Boolean = false
        fun screenOff(session: PhoneSession): Boolean
        fun dispatch(session: PhoneSession, action: PhoneAction, focus: Long, deadline: Long)
    }

    private var commandTranscript: PhoneSessionTranscript? = null
    var integrationOffer: PhoneIntegrationOffer? = null
        private set
    @Volatile private var consumedIntegrationId: String? = null
    private class IntegrationConsent(val host: Presentation, val active: AtomicBoolean)
    private var integrationConsent: IntegrationConsent? = null

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    // Terminal connector retirement must survive main.removeCallbacksAndMessages(null) on Stop.
    private val retirementMain = Handler(Looper.getMainLooper())
    @Volatile private var installedCdpRevision: String? = null
    private var eventSources: PhoneSessionEventSources? = null
    private val installedCdp = InstalledCdpSession(app, { phoneBrowserSelection(app).packageName }, isActive = {
        active && installedCdpRevision == phoneBrowserSelection(app).revision
    }, allowDirectRoot = {
        "root" in targets && execution.rootState() == "verified" &&
            dev.aicore.app.phone.browser.cdp.installedCdpRootSelected(app)
    }, onChanged = {
        main.post { if (active && current === this) eventSources?.installedCdpChanged() }
    })
    private val ownership = PhoneSessionOwnership<Presentation>()
    private val pendingBinaryTransfers = mutableMapOf<String, () -> Unit>()
    private val processWorker = Executors.newCachedThreadPool()
    private var polling = false
    private var pollAgain = false
    private var externalOfferId: String? = null
    private var settingsDirty = true
    private var catalogDirty = true
    private val catalogRetryGate = PhoneCatalogRetryGate()
    private val routeFacts = PhoneRouteObservationGate()
    private var advisoryWake: PhoneAdvisoryWake? = null
    private var leaseHeartbeat: PhoneLeaseHeartbeat? = null
    private val factNotice = PhoneFactNotice()
    // Set only after the exact same-version pairing ACK, before any poll.
    private var wakeProtocol: PhoneWakeProtocol? = null
    private var lastOfferedId: String? = null
    private val nextPoll = Runnable {
        if (sessionActive()) poll() else if (active) stop(app.getString(R.string.rc_session_left_foreground))
    }
    private val processes = PhoneProcesses(SystemClock::elapsedRealtime, execution::launchProcess)
    private val processObservationWake = Runnable { requestEventPoll() }
    // Only if the OS cannot register the real package event: retain the
    // previous 60s catalog refresh, never a full facts/authorization poll.
    private val catalogRetry = Runnable {
        if (active && current === this && connected) {
            settingsDirty = true
            catalogDirty = true
            pollAgain = true
            if (!polling) { main.removeCallbacks(nextPoll); main.post(nextPoll) }
        }
    }
    private val packageFallback = Runnable {
        if (active && current === this && browserCatalogSupported && eventSources?.packageEventsAvailable == false)
            requestEventPoll(settings = true, catalog = true)
    }
    private val requests = PhoneSessionRequests(
        queueTransport = { task -> worker.execute { task() } },
        queueOwner = { task -> main.post { task() } },
        active = { active },
        admitted = ::sessionActive,
        admissionLost = { stop(app.getString(R.string.rc_session_left_foreground)) },
    )
    private var session: String? = null
    @Volatile private var ownsBridge = false
    @Volatile private var oauthLease: PendingOAuthLease? = null
    @Volatile private var quickOAuth = false
    @Volatile private var quickStarted = false
    private var quickTicket: Long? = null
    @Volatile private var quickRetired = false
    private val oauthConsentPoll = PhoneOAuthConsentPoll<Presentation>()
    private val oauthConsentWake = Runnable { ownership.presentation?.let(::refreshOAuthConsent) }
    @Volatile private var fileRoutesSupported = false
    private var workspaceUnknownSupported = false
    private var commandAdmissionSupported = false
    private var processOutputEndSupported = false
    private var browserCatalogSupported = false
    // Serial poll worker. Advance only after native accepts the catalog.
    private var catalogSelection: PhoneBrowserSelection? = null
    private var catalogReady = false
    private var cdpBackendSupported = false
    private var scriptHistoryLimitSupported = false
    private var userRequestsSupported = false
    private var tunnelState: PhoneTunnel.State? = null
    @Volatile private var connected = false
    @Volatile private var appControlGeneration = 0L
    private var uiRecovery = AppControlRecovery()
    private var uiSettingsVisit: AppControlSettingsVisit<Presentation>? = null
    private val uiPermissionEdge = AppControlPermissionEdge(app.crossAppPermissionGranted())
    private var uiExplicitAppControl = false
    private var uiRevokedEpoch = 0L
    private var uiTransitionRunning = false
    @Volatile private var uiPermanentRevoke = false
    private var uiRevokeAcknowledged = false
    private var uiLateAdmissionAttempted = false
    private var uiLateAdmissionUnavailable = false
    private var uiPollHeld = false
    @Volatile private var uiTransportReady = false
    private var uiRetryScheduled = false
    private val uiRetryToken = Any()
    private var initialDormantAppControl = false
    val stopId: UUID = UUID.randomUUID()
    var quickBackgroundRun = QuickBackgroundRun(stopId)
        private set
    private var targetUpdatePending = false
    private var targetUpdatesUnavailable = false
    private var submittedTargets = targets.toSet()
    @Volatile var targets = targets.toSet()
        private set
    val admittedShizukuUid get() = shizukuCommandUid.takeIf { "shizuku" in targets }
    var backgroundProfile: String? = null
    var appControl: SessionCrossAppTransport? = null
    val appControlAdmitted get() = uiRecovery.admitted && !uiRecovery.needsPersistence && !uiExplicitAppControl
    val appControlRevoked get() = uiPermanentRevoke
    val active get() = ownership.isActive
    private var statusText: () -> String = { app.getString(R.string.rc_diag_connecting) }
    val status: String get() = statusText()

    fun attach(presentation: Presentation): Boolean {
        if (ownership.isRecreatingAppearance(SystemClock.elapsedRealtime())) return ownership.presentation === presentation
        val previous = ownership.presentation
        if (previous != null && previous !== presentation) {
            if (previous.focused) return false
            detach(previous)
        }
        return ownership.attach(presentation).also { attached ->
            if (attached) {
                refreshOAuthConsent(presentation)
                integrationNotificationChanged()
                systemAuthorizationChanged()
            }
        }
    }

    fun detach(presentation: Presentation) {
        if (ownership.presentation === presentation) clearOAuthConsent(presentation)
        if (ownership.detach(presentation)) {
            presentation.onDetached(this, "")
            integrationNotificationChanged()
            // Recheck after any same-turn presentation replacement, not in
            // the middle of detach/attach. No periodic idle owner check.
            main.post { if (active && current === this) handleAuthorizationEvent() }
        }
    }

    fun transferTo(service: BridgeAvailabilityService): Boolean = ownership.transferTo(service).also {
        if (it) systemAuthorizationChanged()
    }

    fun serviceEnded(service: BridgeAvailabilityService) {
        if (ownership.service === service) stop("")
    }

    fun usesExecution(owner: PhoneExecution): Boolean = execution === owner

    fun retainExecutionAfterDestroy(owner: PhoneExecution): Boolean {
        if (!usesExecution(owner) || !backgroundActive() && !ownership.isRecreatingAppearance(SystemClock.elapsedRealtime())) {
            return false
        }
        closeExecutionOnStop = true
        return true
    }

    fun backgroundActive(): Boolean = ownership.service != null && backgroundProfile?.let {
        BridgeAvailabilityService.isRunning(app, it)
    } == true

    fun serviceBackedForIntegrationReview(): Boolean = active && current === this &&
        (backgroundActive() || appControl?.let { CrossAppSessionService.ownsConnectedTransport(it) } == true)

    fun staysConnectedWithoutActivity(): Boolean =
        backgroundActive() || (appControl != null && CrossAppSessionService.ownsSession) ||
            integrationConsent?.let { ownership.presentation === it.host } == true || keepsAppControlSettingsVisit() ||
            ownership.isRecreatingAppearance(SystemClock.elapsedRealtime())

    fun beginAppearanceRecreation(previous: Presentation): PhoneSessionOwnership.AppearanceRecreation<Presentation>? {
        if (!active || current !== this || !previous.foreground) return null
        val token = ownership.beginAppearanceRecreation(previous, SystemClock.elapsedRealtime() + 30_000L) ?: return null
        main.postDelayed({
            if (ownership.clearAppearanceRecreation(token) && !sessionActive()) {
                stop(app.getString(R.string.rc_session_left_foreground))
            }
        }, token, 30_000L)
        return token
    }

    fun ownsAppearanceRecreation(token: PhoneSessionOwnership.AppearanceRecreation<Presentation>, previous: Presentation) =
        ownership.ownsAppearanceRecreation(token, previous, SystemClock.elapsedRealtime())

    fun finishAppearanceRecreation(token: PhoneSessionOwnership.AppearanceRecreation<Presentation>, next: Presentation): Boolean {
        if (current !== this || !next.foreground || !ownership.finishAppearanceRecreation(token, next, SystemClock.elapsedRealtime())) {
            return false
        }
        main.removeCallbacksAndMessages(token)
        refreshOAuthConsent(next)
        integrationNotificationChanged()
        systemAuthorizationChanged()
        return true
    }

    private fun keepsAppControlSettingsVisit() =
        uiSettingsVisit?.covers(ownership.presentation, SystemClock.elapsedRealtime()) == true

    private fun endAppControlSettingsVisit() {
        val visit = uiSettingsVisit ?: return
        uiSettingsVisit = null
        main.removeCallbacksAndMessages(visit)
    }

    fun launchAppControlSettings(presentation: Presentation, launch: () -> Boolean): Boolean {
        if (mcp == null || !active || current !== this || ownership.presentation !== presentation ||
            !presentation.focused || !deviceUnlocked()) return launch()
        val visit = AppControlSettingsVisit(presentation, SystemClock.elapsedRealtime() + 120_000L)
        endAppControlSettingsVisit()
        uiSettingsVisit = visit
        if (!launch()) {
            endAppControlSettingsVisit()
            return false
        }
        main.postDelayed({
            if (uiSettingsVisit === visit) {
                uiSettingsVisit = null
                if (!sessionActive()) stop(app.getString(R.string.rc_session_left_foreground))
            }
        }, visit, 120_000L)
        return true
    }

    fun markAppControlSettingsVisitAway(presentation: Presentation) {
        uiSettingsVisit?.takeIf { it.covers(presentation, SystemClock.elapsedRealtime()) }?.markLeft()
    }

    fun appControlReadinessChanged() {
        if (mcp == null || !active || current !== this) return
        val presentation = ownership.presentation
        val permission = if (deviceUnlocked()) app.crossAppPermissionGranted() else null
        if (uiPermissionEdge.observe(permission)) {
            uiExplicitAppControl = true
            uiLateAdmissionUnavailable = false
        }
        if (permission == false) {
            uiExplicitAppControl = false
            if (!uiPermanentRevoke && knownAppControlAdmission()) {
                revokeAppControlAdmission()
                suspendAppControl()
            } else if (appControl != null) suspendAppControl()
        }
        integrationNotificationChanged()
        if (presentation?.focused == true) {
            if (uiSettingsVisit?.leftControl == true) endAppControlSettingsVisit()
            presentation.onAppControlReadinessChanged(this)
        }
    }

    fun refreshVisibleAppControl(activity: Activity, presentation: Presentation) {
        if (!active || current !== this || ownership.presentation !== presentation || !presentation.focused ||
            !connected || !uiExplicitAppControl || !canContinueAppControl() ||
            !app.crossAppScreenOpen() || app.crossAppPermissionGranted() != true ||
            CrossAppSessionService.setupStatus(app) != null) return
        if (appControl == null && !CrossAppSessionService.ownsSession) {
            val transport = appControlTransport()
            // The visible start may synchronously reject and close its transport.
            if (CrossAppSessionService.startFromVisibleRc(activity, CrossAppConsent.SESSION, transport, stopId)) {
                appControl = transport
            } else return
        }
        if (appControl == null || !uiTransportReady) return
        if (canAdmitAppControl()) requestAppControlAdmission()
        else if (!uiPermanentRevoke) {
            uiRecovery.want(true)
            driveAppControlTransition()
        }
    }

    fun integrationHostResumed(presentation: Presentation) {
        val consent = integrationConsent ?: return
        if (consent.host === presentation && !consent.active.get()) {
            integrationConsent = null
        }
    }

    fun cancelShellWhileForegroundOnly() {
        if (!backgroundActive()) {
            cancelPendingBinaryTransfers()
            execution.cancelShell()
            processes.revokeRuns()
        }
    }

    fun bindRecoveredQuickGrant(id: UUID) {
        check(active && current == null)
        quickBackgroundRun = QuickBackgroundRun(id)
    }

    fun open(endpoint: String, pairingToken: String, restoreAppControl: Boolean = false,
        initialDormantAppControl: Boolean = false, quickRecoveryCurrent: (() -> Boolean)? = null) {
        require(!restoreAppControl || !initialDormantAppControl)
        check(current == null && active)
        this.initialDormantAppControl = initialDormantAppControl
        current = this
        val local = mcp != null
        val dormantAppControl = restoreAppControl || initialDormantAppControl
        val appControlAllowed = appControl != null || dormantAppControl
        val revision = PhoneActivity.controllerStoreRevision
        val openingOwner = BridgeAvailabilityService.openingOwner(this, revision)
        val stagedOpening = openingOwner == null && backgroundProfile != null
        var retryHandshake: (() -> Triple<JSONObject, List<String>?, Long>)? = null
        request({
            retryHandshake?.let { return@request it() }
            try {
                if (openingOwner?.invoke() == false) throw PhoneOpeningWithdrawn()
                var activePairingToken = pairingToken
                if (mcp != null) {
                    quickOAuth = CommittedPhoneSettings.access {
                        PhoneTunnel.provider(app) == TunnelProvider.CLOUDFLARE &&
                            TunnelConfigStore(app).cloudflareMode() == CloudflareConnectionMode.QUICK
                    }
                    if (quickRecoveryCurrent != null) check(quickOAuth && active && quickRecoveryCurrent())
                    if (quickOAuth) {
                        oauthLease = checkNotNull(LocalPhoneBridge.shared.beginPendingOAuth(this, app, mcp.value, pairingToken)) {
                            "On-device OAuth listener is busy or unavailable."
                        }
                        check(active)
                    }
                    val token = checkNotNull(LocalPhoneBridge.shared.open(this, mcp.value, pairingToken)) {
                        "On-device bridge could not start."
                    }
                    ownsBridge = true
                    if (!quickOAuth) oauthLease = PhoneBridgeAuthentication.currentOAuthLease()
                    api = PhoneTransport(oauthLease?.pairOrigin ?: endpoint, token)
                    activePairingToken = token
                }
                check(active)
                val transport = api
                val modes = if (local) execution.processModes(targets) else emptySet()
                val generation = processes.admission().takeIf { local }
                val historyLimit = if (local) phoneHistoryLimit(app) else null
                fun handshake(): Triple<JSONObject, List<String>?, Long> {
                    if (openingOwner?.invoke() == false) throw PhoneOpeningWithdrawn()
                    val sentAt = SystemClock.elapsedRealtime()
                    val connected = try {
                        transport.post("session", targets = targets, appControl = appControlAllowed,
                            appControlSuspended = dormantAppControl, processModes = modes,
                            processGeneration = generation, scriptHistoryLimit = historyLimit)
                    } catch (failure: IOException) {
                        if (!local || quickOAuth) throw failure
                        throw PhoneOpeningAckLost(failure)
                    }
                    val id = connected.getString("session")
                    require(id.matches(Regex("[0-9a-f]{32}"))) { "Invalid bridge session." }
                    session = id
                    require(!appControlAllowed || connected.opt("app_control") == !dormantAppControl) { "App control was not accepted." }
                    if (appControlAllowed) {
                        val epoch = connected.opt("app_control_epoch")
                        require(epoch == 1 || epoch == 1L) { "Invalid App control generation." }
                    }
                    fileRoutesSupported = connected.opt("file_routes") == true
                    workspaceUnknownSupported = connected.optBoolean("workspace_unknown", false)
                    val knownSecrets = runCatching {
                        val controllers = RememberedControllerStore(app)
                        val tunnels = TunnelConfigStore(app)
                        listOfNotNull(pairingToken, activePairingToken, mcp?.value, id,
                            controllers.credentialsForExport(native = false)?.bearer,
                            controllers.credentialsForExport(native = true)?.bearer,
                            tunnels.chatGptForExport()?.apiKey, tunnels.cloudflareTokenForExport(),
                            tunnels.cloudflareOAuthForExport()?.config?.ownerKey).distinct()
                    }.getOrNull()
                    check(active)
                    return Triple(connected, knownSecrets, sentAt)
                }
                retryHandshake = ::handshake
                handshake()
            } catch (failure: Exception) {
                // No connector is launched until the successful pairing completion on main.
                // This also handles cancellation while begin/bind was in flight.
                if (quickOAuth) {
                    oauthLease?.let { lease ->
                        runCatching { lease.closeGate() }
                        runCatching { LocalPhoneBridge.shared.stopOwnedListener(this, lease) }
                    }
                    if (ownsBridge) runCatching { LocalPhoneBridge.shared.close(this, disconnected = false) }
                    ownsBridge = false
                }
                // Named/static ownership stays intact for the existing service-authorized
                // lost-listener and 410 recovery classification in request().
                throw failure
            }
        }, openingRecovery = PhoneOpeningAckRecovery(), openingAdmission = {
            val current = BridgeAvailabilityService.openingOwner(this, revision, stagedOnly = openingOwner == null, requireReady = true)
            current?.let { { openingOwner?.invoke() != false && it() } }
        }, failureMessage = if (local) app.getString(R.string.rc_diag_start_failed) else app.getString(R.string.rc_diag_connect_failed)) {
            (pairing, knownSecrets, sessionSentAt) ->
            if (openingOwner?.invoke() == false || (stagedOpening && !quickOAuth &&
                    !BridgeAvailabilityService.stagedOpeningCurrent(this, revision))) {
                closePairing(app.getString(R.string.rc_diag_start_failed), preserveGrant = true)
                return@request
            }
            val protocol = PhoneWakeProtocol.fromPairing(pairing)
            val originalSession = session
            if (protocol == null || originalSession == null) {
                stop(app.getString(R.string.rc_diag_bridge_update_required))
                return@request
            }
            val originalTransport = api
            wakeProtocol = protocol
            advisoryWake = PhoneAdvisoryWake(
                start = { revision, complete ->
                    originalTransport.waitForWake(originalSession, revision, SystemClock::elapsedRealtime, complete)
                },
                queueOwner = { task -> main.post { task() } },
                wake = { notice ->
                    factNotice.accept(notice)
                    requestEventPoll()
                },
                retire = originalTransport::retireWake,
            )
            connected = true
            val isOriginal = { active && current === this && api === originalTransport &&
                session == originalSession && sessionActive() }
            val heartbeat = PhoneLeaseHeartbeat(SystemClock::elapsedRealtime,
                schedule = { delay, task ->
                    val runnable = Runnable { task() }
                    main.postDelayed(runnable, delay)
                    ({ main.removeCallbacks(runnable) })
                },
                start = { complete -> originalTransport.heartbeat(originalSession, SystemClock::elapsedRealtime, complete) },
                queueOwner = { task -> main.post { task() } },
                admitted = isOriginal,
                prepareRetry = {
                    if (!isOriginal() || ownsBridge && runCatching { !PhoneBridgeNative.isRunning() }.getOrDefault(false)) null
                    else if (quickOAuth) liveBackgroundAdmission() else transportRecoveryAdmission()
                },
                confirmed = { advisoryWake?.leaseConfirmed() },
                unavailable = { failure ->
                    if (active && api === originalTransport && session == originalSession) handleLeaseFailure(failure)
                },
            )
            leaseHeartbeat = heartbeat
            originalTransport.observeLease(originalSession, SystemClock::elapsedRealtime) { sentAt ->
                main.post { if (isOriginal() && leaseHeartbeat === heartbeat) heartbeat.accepted(sentAt) }
            }
            if (quickOAuth) {
                val lease = oauthLease
                quickStarted = true // Main serializes Start against Stop; retirement now owns port release.
                val backgroundRun = quickBackgroundRun
                val started = lease != null && quickRecoveryCurrent?.invoke() != false && runCatching {
                    PhoneTunnel.startQuick(this, lease, quickOwnerPort) {
                        if (!backgroundRun.revokeForRateLimit(BackgroundRunStore(app))) {
                            Log.w("PhoneTunnel", "Could not persist Quick background grant revocation")
                        }
                    }
                }.getOrDefault(false)
                if (!started) {
                    quickStarted = false
                    stop(app.getString(R.string.rc_diag_start_failed))
                    return@request
                }
            }
            ownership.presentation?.let(::refreshOAuthConsent)
            commandAdmissionSupported = pairing.optBoolean("command_admission", false)
            processOutputEndSupported = pairing.opt("process_output_end_v1") == true
            browserCatalogSupported = pairing.optBoolean("browser_catalog_supported", false)
            cdpBackendSupported = pairing.optBoolean("cdp_backend_supported", false)
            scriptHistoryLimitSupported = pairing.opt("script_history_limit_supported") == true
            userRequestsSupported = pairing.opt("user_requests_supported") == true
            eventSources = PhoneSessionEventSources(app,
                onSettingsOrCatalog = { requestEventPoll(settings = true, catalog = true) },
                onTunnel = { state -> if (active && current === this && !quickOAuth) updateTunnelStatus(state) },
                onAuthorization = ::handleAuthorizationEvent,
                onPackage = ::packageEvent,
            ).also { source ->
                val localMcp = mcp
                if (ownsBridge && !quickOAuth && localMcp != null) source.attachStaticTunnel(localMcp.value)
            }
            processes.observeChanges({ task -> processWorker.execute { task() } },
                { main.post(processObservationWake) })
            BridgeAvailabilityService.sessionConnected(this)
            heartbeat.accepted(sessionSentAt)
            commandTranscript = PhoneSessionTranscript(PhoneCommandTranscript.startSession(knownSecrets))
            if (appControlAllowed) {
                if (deviceUnlocked() && app.crossAppPermissionGranted() == false) revokeAppControlAdmission()
                // Only an explicit admitted session ACK can seed future recovery.
                uiRecovery.acknowledgeInitial(!dormantAppControl, pairing.getLong("app_control_epoch"), dormantAppControl,
                    requiresPersistence = initialDormantAppControl)
                if (!restoreAppControl && !uiPermanentRevoke &&
                    BridgeAvailabilityService.appControlAdmissionChanged(this, true)) uiRecovery.confirmPersistence()
                if (uiPermanentRevoke) suspendAppControl()
                else if (!app.crossAppScreenOpen() || appControl == null) uiRecovery.suspend()
                driveAppControlTransition()
            }
            BridgeAvailabilityService.appControlReadinessChanged()
            if (mcp != null) {
                updateTunnelStatus()
                checkLocalMcp(mcp)
            } else updateStatus(::idleStatus)
            poll()
        }
    }

    private val quickOwnerPort = object : PhoneTunnel.QuickOwnerPort {
        override fun ownsLease(lease: PendingOAuthLease): Boolean =
            active && oauthLease === lease && quickOAuth && LocalPhoneBridge.shared.ownsOAuthLease(this@PhoneSession, lease)

        override fun onState(owner: Any, ticket: Long, lease: PendingOAuthLease?, state: PhoneTunnel.State, phase: QuickLinkPhase) {
            if (owner !== this@PhoneSession || !quickOAuth || lease != null && oauthLease !== lease) return
            main.post {
                if (!active || current !== this@PhoneSession || quickTicket?.let { it != ticket } == true) return@post
                quickTicket = ticket
                if (state == PhoneTunnel.State.DISCONNECTED) stop(phase.feedback(app))
                else updateTunnelStatus()
            }
        }

        override fun retireLease(owner: Any, ticket: Long, lease: PendingOAuthLease, phase: QuickLinkPhase, finished: () -> Unit) {
            if (owner !== this@PhoneSession || oauthLease !== lease || !quickOAuth) return
            // This callback is issued only after the owning connector/readers/waiter are reaped.
            retirementMain.post {
                if (oauthLease !== lease || quickTicket?.let { it != ticket } == true) return@post
                if (active) stop(phase.feedback(app))
                retireQuickListener(lease, finished)
            }
        }
    }

    private fun retireQuickListener(lease: PendingOAuthLease, finished: () -> Unit) {
        worker.execute {
            if (oauthLease !== lease || !quickOAuth) return@execute
            if (quickRetired) { finished(); return@execute }
            val retired = runCatching {
                if (!LocalPhoneBridge.shared.stopOwnedListener(this, lease)) return@runCatching false
                LocalPhoneBridge.shared.close(this, disconnected = false)
                ownsBridge = false
                quickRetired = true
                true
            }.getOrDefault(false)
            if (retired) finished()
            else retirementMain.postDelayed({ retireQuickListener(lease, finished) }, 1_000)
        }
    }

    private fun clearOAuthConsent(presentation: Presentation?) {
        val hadOffer = oauthConsentPoll.offer != null
        oauthConsentPoll.invalidate()
        main.removeCallbacks(oauthConsentWake)
        if (hadOffer) presentation?.onOAuthConsentChanged(this, null)
    }

    /** Safe to request on resume/render; admission limits work to one foreground poll per two seconds. */
    fun refreshOAuthConsent(presentation: Presentation) {
        if (Looper.myLooper() != Looper.getMainLooper() || ownership.presentation !== presentation) return
        val lease = oauthLease
        val nativeSession = session
        if (!active || current !== this || !connected || !presentation.foreground || lease == null || lease.closed.get() || nativeSession == null) {
            clearOAuthConsent(presentation)
            return
        }
        val ticket = oauthConsentPoll.begin(presentation, SystemClock.elapsedRealtime())
        main.removeCallbacks(oauthConsentWake)
        if (ticket == null) {
            main.postDelayed(oauthConsentWake, (oauthConsentPoll.nextAt - SystemClock.elapsedRealtime()).coerceAtLeast(250))
            return
        }
        worker.execute {
            val offers = if (active && oauthLease === lease && !lease.closed.get()) {
                runCatching { PhoneBridgeAuthentication.pendingOAuthConsents(lease, nativeSession) }.getOrDefault(emptyList())
                    .filter { it.lease === lease && it.session == nativeSession }.take(8)
            } else emptyList()
            main.post {
                if (!active || current !== this || ownership.presentation !== presentation || !presentation.foreground ||
                    oauthLease !== lease || session != nativeSession || lease.closed.get()) oauthConsentPoll.invalidate()
                val previous = oauthConsentPoll.offer
                if (oauthConsentPoll.complete(ticket, offers, SystemClock.elapsedRealtime()) && previous !== oauthConsentPoll.offer) {
                    presentation.onOAuthConsentChanged(this, oauthConsentPoll.offer)
                }
                if (active) ownership.presentation?.let(::refreshOAuthConsent)
            }
        }
    }

    /** Explicit button response; hiding, pausing or replacing a presentation never approves. */
    fun respondToOAuthConsent(presentation: Presentation, activity: Activity, surface: View,
        consent: PendingOAuthConsent, allow: Boolean): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || ownership.presentation !== presentation || !presentation.foreground ||
            !active || current !== this || !connected || oauthLease !== consent.lease || session != consent.session ||
            !presentation.ownsOAuthConsentSurface(this, surface, consent) ||
            !oauthConsentPoll.canRespond(presentation, consent, SystemClock.elapsedRealtime())) return false
        val accepted = PhoneBridgeAuthentication.decideOAuthConsent(this, activity, surface, consent, allow) { nativeSession ->
            active && current === this && connected && ownership.presentation === presentation && presentation.foreground &&
                oauthLease === consent.lease && session == nativeSession &&
                presentation.ownsOAuthConsentSurface(this, surface, consent) &&
                oauthConsentPoll.canRespond(presentation, consent, SystemClock.elapsedRealtime())
        }
        if (accepted) {
            clearOAuthConsent(presentation)
            refreshOAuthConsent(presentation)
        }
        return accepted
    }

    fun backgroundPromotionFailed() {
        if (initialDormantAppControl && active) stop(app.getString(R.string.rc_diag_app_control_start_failed))
    }

    fun isConnectedForBackground(): Boolean = active && connected && current === this

    /** Observes this Start's acknowledged listener. It cannot create/borrow another owner's lease. */
    fun ownsQuickBackgroundListener(bearer: String? = mcp?.value): Boolean {
        val lease = oauthLease ?: return false
        return bearer != null && quickOAuth && isConnectedForBackground() &&
            LocalPhoneBridge.shared.ownsQuickListener(this, bearer, lease)
    }

    fun canRefreshTargets() = active && connected && mcp != null && backgroundActive() &&
        !targetUpdatePending && !targetUpdatesUnavailable

    fun targetsForRecovery(): Set<String> = if (execution.rootState() == "verified") targets else targets - "root"

    fun addRecoveredTargets(approved: Set<String>, approvedShizukuUid: Int?, verified: Set<String>, shizukuUid: Int?,
        probe: PhoneExecution, admitted: () -> Boolean) {
        if (!canRefreshTargets() || !admitted()) return
        val eligible = (verified intersect approved).filterTo(linkedSetOf()) { target ->
            when (target) {
                "root" -> probe.rootState() == "verified"
                "shizuku" -> shizukuUid != null && shizukuUid == approvedShizukuUid &&
                    execution.reviewShellUid("shizuku", approvedShizukuUid) != null
                else -> true
            }
        }
        if ("root" in eligible && "root" in targets) execution.inheritRootVerification(probe)
        val addition = eligible - targets
        if (addition.isEmpty()) return
        targetUpdatePending = true
        submittedTargets += addition
        val expected = targets + addition
        val submitted = submittedTargets
        requests.submit({
            val id = requireNotNull(session)
            val reply = api.post("targets", id, targets = addition, processModes = if (mcp != null) execution.processModes(addition) else emptySet())
            check(reply.getString("session") == id)
            val acknowledged = reply.getJSONArray("targets")
            check(acknowledged.length() in 1..4)
            val reported = (0 until acknowledged.length()).map(acknowledged::getString).toSet()
            check(reported.size == acknowledged.length() && reported.containsAll(expected) && submitted.containsAll(reported))
        }) { response ->
            targetUpdatePending = false
            if (!admitted()) return@submit
            response.onSuccess {
                if ("shizuku" in addition) shizukuCommandUid = shizukuUid
                if ("root" in addition) execution.inheritRootVerification(probe)
                targets = expected
                handleAuthorizationEvent()
                if ("android" in addition) requestEventPoll(settings = true, catalog = true)
                AgentRequests.sessionChanged()
                ownership.presentation?.onStatus(this, status)
            }.onFailure { failure ->
                if (failure is PhoneHttpFailure && failure.code in setOf(400, 401, 404, 405)) targetUpdatesUnavailable = true
            }
        }
    }

    fun appControlTransport(): SessionCrossAppTransport {
        lateinit var transport: SessionCrossAppTransport
        transport = SessionCrossAppTransport(
        claimRequest = { id, complete ->
            val started = SystemClock.elapsedRealtime()
            request({ api.post("claim", session, id).also { check(it.opt("ok") == true) } }, {
                complete(CrossAppClaim.Withdrawn)
            }, onUncertainTransport = {
                // No claim acknowledgement reached dispatch, so no app action ran.
                result(id, "cancelled")
                complete(CrossAppClaim.Withdrawn)
            }) { claimed ->
                val remaining = claimed.optLong("remaining_ms", 0L).coerceIn(0L, 120_000L)
                complete(CrossAppClaim.Granted(started + remaining - 1000L))
            }
        },
        finishRequest = { id, receipt ->
            val windows = receipt.windows
            result(id, receipt.outcome.wire, content = windows?.toWindowInventoryJson() ?: receipt.snapshot?.toJson(),
                contentKey = if (windows != null) "window_inventory" else "cross_app_snapshot")
        },
        onClaimWithdrawn = ::poll,
        onClosed = { reason, heldPoll ->
            if (active && appControl === transport) {
                appControl = null
                uiTransportReady = false
                if (reason != CrossAppClose.END_SESSION &&
                    (backgroundActive() || keepsAppControlSettingsVisit() || ownership.presentation?.foreground == true)) {
                    if (knownAppControlAdmission() && deviceUnlocked() && app.crossAppPermissionGranted() == false) {
                        revokeAppControlAdmission()
                    }
                    appControlGeneration++
                    setIntegrationOffer(null)
                    uiRecovery.suspend()
                    val heldReview = ownership.presentation?.screenOff(this) == true
                    uiPollHeld = uiPollHeld || heldPoll || heldReview
                    driveAppControlTransition()
                    scheduleAppControlCheck()
                } else stop(app.getString(R.string.rc_cross_app_disconnected))
            }
        },
        onReady = {
            if (active && appControl === transport) {
                uiTransportReady = true
                resetAppControlRetry()
                BridgeAvailabilityService.appControlReadinessChanged()
            }
        },
        )
        return transport
    }

    fun suspendAppControl() {
        if (!active) return
        appControlGeneration++
        setIntegrationOffer(null)
        uiRecovery.suspend()
        if (appControl != null) CrossAppSessionService.suspend()
        driveAppControlTransition()
    }

    fun refreshAppControl(service: BridgeAvailabilityService, grantId: UUID, recoveryAllowed: Boolean,
        permanentlyRevoked: Boolean) {
        if (!active || !backgroundActive()) return
        if (permanentlyRevoked && !uiPermanentRevoke && !uiExplicitAppControl) {
            revokeAppControlAdmission(persist = false)
            suspendAppControl()
        }
        if (!canContinueAppControl() || !connected) return
        val permission = if (deviceUnlocked()) app.crossAppPermissionGranted() else null
        if (permission == false) {
            if (knownAppControlAdmission()) revokeAppControlAdmission()
            if (knownAppControlAdmission() || appControl != null) suspendAppControl()
            return
        }
        val late = canAdmitAppControl()
        val ready = permission == true && app.crossAppScreenOpen() && CrossAppSessionService.setupStatus(app) == null
        if (!ready) {
            if (knownAppControlAdmission() || appControl != null) suspendAppControl()
            val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive == true
            if (uiRecovery.canRetryReadiness(interactive) || late && interactive) scheduleAppControlCheck()
            return
        }
        val canBind = { canAdmitAppControl() || uiRecovery.admitted &&
            (recoveryAllowed || uiExplicitAppControl || uiLateAdmissionAttempted || initialDormantAppControl) }
        if (canBind() && appControl == null) {
            if (CrossAppSessionService.ownsSession) {
                // A cancelled staged start can still hold the service slot until Android delivers it.
                scheduleAppControlCheck()
            } else {
                val transport = appControlTransport()
                appControl = transport
                val accepted = CrossAppSessionService.restoreFromBackground(service, transport, grantId) {
                    active && current === this && appControl === transport && backgroundActive() &&
                        canContinueAppControl() && canBind()
                }
                if (!accepted && appControl === transport) {
                    appControl = null
                    transport.close(CrossAppClose.BINDING_LOST)
                    scheduleAppControlCheck()
                }
            }
        }
        val bound = appControl != null && uiTransportReady
        if (late && bound) {
            requestAppControlAdmission()
            return
        }
        if (uiRecovery.needsPersistence && bound) {
            if (!BridgeAvailabilityService.appControlAdmissionChanged(this, true)) {
                uiRecovery.want(false)
                scheduleAppControlCheck()
                return
            }
            uiRecovery.confirmPersistence()
        }
        uiRecovery.want(bound)
        driveAppControlTransition()
    }

    private fun knownAppControlAdmission() = uiRecovery.epoch > 0L || uiLateAdmissionAttempted

    private fun canContinueAppControl() = !uiPermanentRevoke ||
        uiExplicitAppControl && (uiRevokeAcknowledged || !knownAppControlAdmission())

    private fun canAdmitAppControl() = !uiLateAdmissionUnavailable && canContinueAppControl() &&
        if (uiExplicitAppControl) {
            if (uiPermanentRevoke) uiRevokedEpoch < Long.MAX_VALUE
            else uiRecovery.epoch == 0L
        } else uiRecovery.epoch == 0L && !uiPermanentRevoke && "android" in targets

    private fun requestAppControlAdmission() {
        if (uiTransitionRunning || !canAdmitAppControl() || appControl == null || !uiTransportReady) return
        val explicit = uiExplicitAppControl
        val permissionGeneration = uiPermissionEdge.generation
        val expectedEpoch = if (explicit) uiRevokedEpoch + 1L else 1L
        uiTransitionRunning = true
        uiLateAdmissionAttempted = true
        requests.submit({
            if (!active || !app.phoneActionUnlocked() || app.crossAppPermissionGranted() != true) null
            else api.post("admit_app_control", requireNotNull(session), appControlEpoch = expectedEpoch.takeIf { explicit })
        }) { result ->
            uiTransitionRunning = false
            result.onSuccess { reply ->
                if (reply == null) {
                    if (uiPermanentRevoke) driveAppControlTransition() else scheduleAppControlCheck()
                    return@onSuccess
                }
                val accepted = runCatching {
                    check(reply.opt("app_control") == false && reply.getLong("app_control_epoch") == expectedEpoch)
                    if (explicit) {
                        uiRecovery = AppControlRecovery()
                        uiPermanentRevoke = false
                        uiRevokeAcknowledged = false
                    }
                    uiRecovery.acknowledgeInitial(false, expectedEpoch, authorizedDormant = true,
                        requiresPersistence = !explicit)
                    if (explicit && (!uiExplicitAppControl ||
                            !uiPermissionEdge.acceptsGrant(permissionGeneration, app.crossAppPermissionGranted()))) {
                        revokeAppControlAdmission()
                    }
                }.isSuccess
                if (accepted && !uiPermanentRevoke) {
                    BridgeAvailabilityService.appControlReadinessChanged()
                } else if (!accepted) {
                    uiLateAdmissionUnavailable = true
                    suspendAppControl()
                }
                if (uiPermanentRevoke) driveAppControlTransition()
            }.onFailure { failure ->
                if (failure is PhoneHttpFailure && failure.code == 410 && ownsBridge &&
                    (!quickOAuth && BridgeAvailabilityService.recoverExpiredPairing(this))) return@onFailure
                if (failure is PhoneHttpFailure && failure.code in setOf(400, 401, 403, 404, 405, 409)) {
                    uiLateAdmissionUnavailable = true
                    suspendAppControl()
                } else {
                    scheduleAppControlCheck()
                }
                if (uiPermanentRevoke) driveAppControlTransition()
            }
        }
    }

    private fun revokeAppControlAdmission(persist: Boolean = true) {
        if (uiPermanentRevoke) return
        uiPermanentRevoke = true
        uiRecovery.revoke()
        if (persist) BridgeAvailabilityService.appControlAdmissionChanged(this, false)
    }

    fun appControlWake() {
        val pendingRetry = uiRetryScheduled
        resetAppControlRetry()
        // The wake broadcast can precede the interactive/keyguard state becoming observable.
        if (active && current === this && uiRecovery.shouldRetryAfterWake(pendingRetry, backgroundActive())) {
            scheduleAppControlCheck()
        }
    }

    private fun resetAppControlRetry() {
        main.removeCallbacksAndMessages(uiRetryToken)
        uiRetryScheduled = false
        uiRecovery.resetRetryDelay()
    }

    private fun scheduleAppControlCheck() {
        if (!active || uiRetryScheduled) return
        uiRetryScheduled = true
        val delay = uiRecovery.nextRetryDelay()
        main.postDelayed({
            uiRetryScheduled = false
            if (active && current === this) {
                BridgeAvailabilityService.appControlReadinessChanged()
                driveAppControlTransition()
            }
        }, uiRetryToken, delay)
    }

    private fun driveAppControlTransition() {
        if (!active || !connected || uiTransitionRunning || uiRevokeAcknowledged) return
        val revoke = uiPermanentRevoke && knownAppControlAdmission()
        val transition = if (revoke) null else uiRecovery.next()
        if (!revoke && transition == null) {
            if (uiPollHeld) { uiPollHeld = false; poll() }
            return
        }
        uiTransitionRunning = true
        requests.submit({
            val path = if (revoke) "revoke_app_control" else if (requireNotNull(transition).enabled)
                "resume_app_control" else "suspend_app_control"
            api.post(path, requireNotNull(session), appControlEpoch = transition?.epoch)
        }) { result ->
            uiTransitionRunning = false
            result.onSuccess { reply ->
                val accepted = runCatching {
                    if (revoke) {
                        check(reply.opt("app_control") == false)
                        uiRevokedEpoch = reply.getLong("app_control_epoch").also { check(it >= uiRecovery.epoch) }
                        uiRevokeAcknowledged = true
                    } else uiRecovery.acknowledge(requireNotNull(transition), reply.getBoolean("app_control"),
                        reply.getLong("app_control_epoch"))
                }.isSuccess
                if (!accepted) {
                    if (uiLateAdmissionAttempted) {
                        revokeAppControlAdmission()
                        scheduleAppControlCheck()
                    } else stop(app.getString(R.string.rc_diag_app_control_recovery_failed))
                    return@onSuccess
                }
                // A lock or permission change after dispatch wins over its delayed ACK.
                BridgeAvailabilityService.appControlReadinessChanged()
                if (!app.crossAppScreenOpen()) uiRecovery.suspend()
                if (!uiRevokeAcknowledged) driveAppControlTransition()
                else if (uiPollHeld) { uiPollHeld = false; poll() }
            }.onFailure { failure ->
                if (failure is PhoneHttpFailure && failure.code == 410 && ownsBridge &&
                    (!quickOAuth && BridgeAvailabilityService.recoverExpiredPairing(this))) return@onFailure
                if (failure is PhoneHttpFailure && failure.code in setOf(400, 401, 403, 404, 409)) {
                    if (uiLateAdmissionAttempted) {
                        revokeAppControlAdmission()
                        scheduleAppControlCheck()
                    } else stop(app.getString(R.string.rc_diag_app_control_recovery_failed))
                } else scheduleAppControlCheck()
            }
        }
    }

    fun result(id: String, outcome: String, message: String? = null, content: JSONObject? = null,
        contentKey: String = "snapshot", legacyWorkspaceResult: Boolean = false, onWithdrawn: () -> Unit = {},
        onAccepted: () -> Unit = {}, reportAllowed: (() -> Boolean)? = null, processGeneration: Long? = null,
        retryReportAllowed: (() -> Boolean)? = reportAllowed, unauthorizedReportOutcome: String = "unknown",
        messageResource: Int? = null,
        processStartFailure: ProcessStartFailure? = null, processIoFailure: (Boolean) -> ProcessIoFailure? = { null },
        publishAllowedReport: (JSONObject, () -> Unit) -> Unit = { _, send -> send() }) {
        // Native receipt acknowledgement is idempotent only for the same report and generation.
        val deliveryApi = api
        val deliverySession = session
        val outputEndSupported = processOutputEndSupported
        val delivery = PhoneResultDelivery(content, reportAllowed, retryReportAllowed, publishAllowedReport)
        fun bridgeOutcome(status: String) =
            if (legacyWorkspaceResult && status == "unknown" && !workspaceUnknownSupported) "failed" else status
        request({
            delivery.send { allowed, report ->
                val status = bridgeOutcome(if (allowed) outcome else unauthorizedReportOutcome)
                val wireReport = if (contentKey == "process_result") processResultForBridge(report, outputEndSupported)
                    else report
                deliveryApi.post("result", deliverySession, id, status,
                    wireReport, contentKey, processGeneration = processGeneration,
                    processStartFailure = processStartFailure.takeIf { allowed },
                    processIoFailure = if (status == "unknown") processIoFailure(allowed) else null)
            }
        }, { finishExternalOffer(id); onWithdrawn(); commandTranscript?.withdraw(id); withdrawn() }, retryTransport = true,
            onUncertainTransport = {
                finishExternalOffer(id)
                // A prior send may already have committed. Never replace its receipt or repeat work.
                onWithdrawn()
                commandTranscript?.finish(id, "unknown", null, contentKey)
                updateStatus { app.getString(R.string.rc_diag_request_delivery_unknown) }
                poll()
            }) { stillAllowed ->
            finishExternalOffer(id)
            if (stillAllowed) onAccepted()
            commandTranscript?.finish(id, if (stillAllowed) outcome else unauthorizedReportOutcome,
                delivery.content.takeIf { stillAllowed }, contentKey)
            updateStatus { when {
                !stillAllowed -> requestStatus(unauthorizedReportOutcome)
                messageResource != null -> app.getString(messageResource)
                message != null -> message
                outcome == "completed" -> idleStatus()
                else -> requestStatus(outcome)
            } }
            poll()
        }
    }

    private fun finishExternalOffer(id: String) {
        if (externalOfferId == id) externalOfferId = null
    }

    fun keepReviewAlive(complete: () -> Unit) {
        request(pollRequest(), retryTransport = true) { reply ->
            commandTranscript?.observe(reply.observations)
            reply.factSample?.let { routeFacts.acknowledge(it, reply.factsUnavailable) }
            factNotice.accept(reply.wake)
            if (routeFacts.pending || factNotice.requestId != null) requestEventPoll()
            complete()
        }
    }

    fun refreshBrowserBackend() {
        val revision = phoneBrowserSelection(app).revision
        if (revision != installedCdpRevision) {
            installedCdp.disable()
            installedCdpRevision = revision
        } else installedCdp.refreshBackend()
    }

    fun canUsePresentation(presentation: Presentation, action: PhoneAction, focus: Long): Boolean =
        ownership.presentation === presentation && presentation.focusGeneration == focus && presentation.focused &&
            dispatchRejection(action) == null

    fun stop(message: String, beforeDisconnect: () -> Unit = {}) = closePairing(message, beforeDisconnect)

    fun releaseExpiredPairing(ready: () -> Unit) {
        if (quickOAuth) { stop(app.getString(R.string.rc_diag_bridge_disconnected)); return }
        closePairing("", afterExpiry = {
            schedulePhonePairingRecovery({ delay, task -> main.postDelayed({ task() }, delay) }, ready)
        })
    }

    private fun closePairing(message: String, beforeDisconnect: () -> Unit = {}, afterExpiry: (() -> Unit)? = null, preserveGrant: Boolean = false) {
        val appearanceRecreation = ownership.appearanceRecreation
        if (!ownership.revoke()) return
        if (quickOAuth) {
            oauthLease?.let { runCatching { it.closeGate() } }
            if (quickStarted) PhoneTunnel.stopQuick(this)
        }
        clearOAuthConsent(ownership.presentation)
        appearanceRecreation?.let(main::removeCallbacksAndMessages)
        endAppControlSettingsVisit()
        installedCdp.disable()
        setIntegrationOffer(null)
        integrationConsent = null
        AgentRequests.revoke(stopId.toString())
        cancelPendingBinaryTransfers()
        PhoneBinaryTransfer.retireUnauthorized()
        commandTranscript?.close()
        commandTranscript = null
        if (current === this) current = null
        eventSources?.close()
        eventSources = null
        processes.observeChanges(null)
        processes.close()
        main.removeCallbacks(processObservationWake)
        main.removeCallbacks(catalogRetry)
        main.removeCallbacks(packageFallback)
        main.removeCallbacks(nextPoll)
        leaseHeartbeat?.close()
        leaseHeartbeat = null
        advisoryWake?.close()
        advisoryWake = null
        processWorker.shutdownNow()
        execution.cancel()
        if (closeExecutionOnStop) execution.close()
        TermuxWorkspace.cancel(app)
        if (appControl != null) CrossAppSessionService.stop()
        beforeDisconnect()
        if (afterExpiry == null && !preserveGrant) backgroundProfile?.let { BridgeAvailabilityService.endSession(app, it, this) }
        ownership.presentation?.let {
            ownership.detach(it)
            it.onDetached(this, message)
        }
        main.removeCallbacksAndMessages(null)
        worker.execute {
            // A live/unreaped connector must never see a replacement on these ports.
            // quickOwnerPort.retireLease is the only port-release path after startQuick succeeds.
            if (quickOAuth && quickStarted) return@execute
            val disconnected = afterExpiry != null ||
                runCatching { session?.let { api.post("disconnect", it) } != null }.getOrDefault(false)
            val retired = !ownsBridge || runCatching { LocalPhoneBridge.shared.close(this, disconnected) }.isSuccess
            if (!ownsBridge && quickOAuth) oauthLease?.let { runCatching { LocalPhoneBridge.shared.stopOwnedListener(this, it) } }
            ownsBridge = false
            if (preserveGrant || (afterExpiry != null && !retired)) {
                main.post { BridgeAvailabilityService.openingClosed(this, retired) }
            } else if (afterExpiry != null) main.post { afterExpiry() }
        }
    }

    // A live grant may use this exact Quick pairing. It cannot replace a listener or origin.
    private fun liveBackgroundAdmission(): (() -> Boolean)? {
        if (!connected || !ownsBridge) return null
        if (!quickOAuth) return BridgeAvailabilityService.transportRecoveryAdmission(this)
        val lease = oauthLease ?: return null
        val bearer = mcp?.value ?: return null
        val service = BridgeAvailabilityService.transportRecoveryAdmission(this, bearer) ?: return null
        return LocalPhoneBridge.shared.captureQuickAdmission(this, bearer, lease) {
            service() && isConnectedForBackground() && oauthLease === lease
        }
    }

    private fun transportRecoveryAdmission(): (() -> Boolean)? =
        if (!quickOAuth && connected && ownsBridge) BridgeAvailabilityService.transportRecoveryAdmission(this) else null

    private fun handleLeaseFailure(failure: Throwable) {
        if (failure is PhoneHttpFailure && failure.code == HttpURLConnection.HTTP_GONE && ownsBridge &&
            !quickOAuth && BridgeAvailabilityService.recoverExpiredPairing(this)) return
        if (failure is IOException && ownsBridge && !quickOAuth &&
            runCatching { !PhoneBridgeNative.isRunning() }.getOrDefault(false) &&
            transportRecoveryAdmission()?.invoke() == true && BridgeAvailabilityService.recoverExpiredPairing(this)) return
        stop(if (failure is PhoneHttpFailure)
            app.getString(R.string.rc_diag_http_failure, app.getString(R.string.rc_diag_bridge_disconnected), failure.code)
            else app.getString(R.string.rc_diag_bridge_disconnected))
    }

    private fun <T> request(work: () -> T, onConflict: (() -> Unit)? = null,
        failureMessage: String = app.getString(R.string.rc_diag_bridge_disconnected),
        retryTransport: Boolean = false, openingRecovery: PhoneOpeningAckRecovery? = null,
        openingAdmission: () -> (() -> Boolean)? = { null }, onUncertainTransport: (() -> Unit)? = null, complete: (T) -> Unit) {
        val recovery = PhoneLocalBridgeRecovery({ ownsBridge }, { PhoneBridgeNative.isRunning() }, {
            // An opening session has no acknowledged lease yet; the service still checks its grant.
            (!connected || transportRecoveryAdmission() != null) &&
                (!quickOAuth && BridgeAvailabilityService.recoverExpiredPairing(this))
        })
        val attempt = { recovery.attempt(work) }
        val finished: (Result<T>) -> Unit = { result ->
            result.fold(complete) { failure ->
                if (failure is LocalListenerUnavailable) {
                    stop(app.getString(if (failure is LocalNetworkPermissionRequired)
                        R.string.rc_local_network_permission_required else R.string.rc_local_start_unavailable))
                    return@fold
                }
                if (failure is PhoneOpeningAckLost || failure is PhoneOpeningWithdrawn) {
                    closePairing(failureMessage, preserveGrant = true)
                    return@fold
                }
                if (recovery.recover(failure)) return@fold
                if (failure is PhoneLocalBridgeLost && failure.cause is PhoneOpeningAckLost) {
                    closePairing(failureMessage, preserveGrant = true)
                    return@fold
                }
                if (failure is PhoneHttpFailure && failure.code == HttpURLConnection.HTTP_GONE && ownsBridge &&
                    (!quickOAuth && BridgeAvailabilityService.recoverExpiredPairing(this))) return@fold
                if (failure is PhoneResultAuthorizationLost && onUncertainTransport != null) {
                    onUncertainTransport()
                } else if ((failure is IOException || failure is PhoneTransportRetryWithdrawn) &&
                    onUncertainTransport != null && liveBackgroundAdmission()?.invoke() == true) {
                    onUncertainTransport()
                } else if (failure is PhoneHttpFailure && failure.code == 409 && onConflict != null) onConflict()
                else stop(if (failure is PhoneHttpFailure) app.getString(R.string.rc_diag_http_failure, failureMessage, failure.code) else failureMessage)
            }
        }
        if (openingRecovery != null) {
            openingRecovery.submit(requests, attempt, openingAdmission,
                { delay, task -> main.postDelayed({ task() }, delay) }, finished)
        } else if (retryTransport) {
            // Capture once: a delayed poll or idempotent result must never pick up a successor service grant.
            val quick = quickOAuth
            val quickAdmission = if (quick) liveBackgroundAdmission() else null
            requests.submitWithRetry(attempt, { if (quick) quickAdmission?.takeIf { it() } else transportRecoveryAdmission() },
                { delay, task -> main.postDelayed({ task() }, delay) }, finished)
        } else requests.submit(attempt, finished)
    }

    private data class PollReply(val request: JSONObject?, val observations: PhoneProcesses.Observations?,
        val integrationOffer: JSONObject?, val browserSelection: PhoneBrowserSelection?,
        val wake: PhoneWakeNotice, val factSample: PhoneRouteObservationGate.Sample?, val factsUnavailable: Boolean, val catalogAttempted: Boolean,
        val catalogRetryNeeded: Boolean)

    private fun requestEventPoll(settings: Boolean = false, catalog: Boolean = false) {
        if (!active || current !== this || !connected) return
        if (settings || catalog) {
            catalogRetryGate.actualEvent()
            main.removeCallbacks(catalogRetry)
        }
        settingsDirty = settingsDirty || settings
        catalogDirty = catalogDirty || catalog
        pollAgain = true
        if (!polling) {
            main.removeCallbacks(nextPoll)
            main.post(nextPoll)
        }
    }

    fun systemAuthorizationChanged(unlocked: Boolean = false) {
        if (active && current === this) eventSources?.systemAuthorizationChanged(unlocked)
    }

    private fun handleAuthorizationEvent() {
        if (!active || current !== this) return
        if (!sessionActive()) { stop(app.getString(R.string.rc_session_left_foreground)); return }
        // Native command facts are on-demand. Early local revoke remains
        // necessary only if there is an actual authorization-bearing resource.
        if (routeFacts.actualEvent()) {
            // Actual local availability/authorization event, not a timer.
            requestEventPoll()
        } else if (processes.hasActiveObservations()) requestEventPoll()
        PhoneBinaryTransfer.retireUnauthorized()
    }

    private fun packageEvent(packageName: String) {
        if (!active || current !== this || !connected) return
        if (packageName == "com.termux") handleAuthorizationEvent()
        if (!browserCatalogSupported) return
        if (packageName in acceptedCatalogPackages || packageName == lastBrowserSelection?.packageName) {
            requestEventPoll(settings = true, catalog = true)
            return
        }
        worker.execute {
            val relevant = BrowserBackend.publicBrowserPackage(app, packageName)
            main.post {
                if (active && current === this && connected && relevant != false)
                    requestEventPoll(settings = true, catalog = true)
            }
        }
    }

    private fun pollRequest(readSettings: Boolean = false, refreshCatalog: Boolean = false): () -> PollReply {
        // Main-thread fact sample exists only after initial pairing or exact
        // demand token. A delayed retry cannot acknowledge an expired sample.
        val requestedFacts = factNotice.requestId
        val fullFacts = routeFacts.pending || requestedFacts != null
        val factSample = if (fullFacts) routeFacts.sample() else null
        val admission = if (fullFacts && commandAdmissionSupported) {
            try { commandAdmissionStatus() } catch (failure: RuntimeException) {
                Log.w("PhoneSession", "Command admission observation unavailable: " + failure.javaClass.simpleName)
                null
            }
        } else null
        val readyBrowser = if ((readSettings || refreshCatalog) && browserCatalogSupported && installedCdp.isEnabled)
            phoneBrowserSelection(app).takeIf { it.revision == installedCdpRevision && installedCdp.readyFor(it.packageName) }
        else null
        val sampledAt = SystemClock.elapsedRealtime()
        val freshness = checkNotNull(wakeProtocol).freshnessMs
        return {
            val elapsed = SystemClock.elapsedRealtime() - sampledAt
            val currentAdmission = admission.takeIf { elapsed < freshness }
            pollTransport(currentAdmission, readyBrowser.takeIf { elapsed < freshness }, sampledAt,
                requestedFacts, factSample, readSettings, refreshCatalog)
        }
    }

    private fun commandAdmissionStatus(): String = when {
        !app.phoneUserUnlocked() -> "user_locked"
        liveBackgroundAdmission()?.invoke() == true -> "ready_background"
        ownership.presentation?.focused == true && deviceUnlocked() -> "ready_foreground"
        ownership.service != null -> "background_unavailable"
        !deviceUnlocked() -> "screen_locked"
        else -> "presentation_unavailable"
    }

    private fun fileRoutes(scope: String? = null) = PhoneFileRoutes.observeForScope(
        app, targets, "root" in targets && execution.rootState() == "verified", scope)

    private fun fileDestination(action: PhoneAction, facts: PhoneFileRoutes): PhoneFileDestination? {
        val file = action.file ?: return null
        val path = file.optString("path")
        val route = action.fileRoute
        if (route == null) {
            val cd = file.optString("op") == "cd"
            if (!cd && !path.startsWith('/')) return null
            val cwd = if (cd) file.optString("cwd") else "/"
            return facts.explicitDestination(path, cwd)
        }
        if (!fileRoutesSupported || action.expectedUid == null) return null
        return PhoneFileDestination(path, route)
    }

    private fun observedFileRoutes(scope: String?): PhoneFileRoutes? = try { fileRoutes(scope) } catch (_: RuntimeException) { null }

    private fun scopedFileAllowed(action: PhoneAction, facts: PhoneFileRoutes? = observedFileRoutes(action.fileRoute?.scope),
        destination: PhoneFileDestination? = facts?.let { fileDestination(action, it) }): Boolean {
        val file = action.file ?: return true
        if (facts == null || destination == null || action.target !in targets) return false
        val route = destination.route ?: return true
        val uid = execution.reviewShellUid(action.target, shizukuCommandUid) ?: return false
        if (action.expectedUid != null && action.expectedUid != uid) return false
        val mutation = when (file.optString("op")) {
            "write", "patch", "delete" -> true
            "read", "context", "list", "cd" -> false
            "transfer" -> when (file.optString("kind")) {
                "upload" -> true
                "download", "cat_image" -> false
                else -> return false
            }
            else -> return false
        }
        return facts.permits(route, destination.path, mutation, action.target, uid) &&
            (action.fileRoute == null || file.optString("op") != "cd" ||
                facts.permits(route, file.optString("cwd"), false, action.target, uid))
    }

    @Volatile private var acceptedCatalogPackages: Set<String> = emptySet()
    @Volatile private var lastBrowserSelection: PhoneBrowserSelection? = null
    private var acceptedPollSettings: PhonePollSettings? = null // serial ordinary worker only

    private fun pollTransport(commandAdmission: String?, readyBrowser: PhoneBrowserSelection?, sampledAt: Long,
        requestedFacts: Long?, factSample: PhoneRouteObservationGate.Sample?, readSettings: Boolean, refreshCatalog: Boolean): PollReply {
        val fullFacts = factSample != null
        processes.revokeUnauthorized()
        PhoneBinaryTransfer.retireUnauthorized()
        val observations = if (mcp != null) processes.observations() else null
        val settingsRead = readSettings || acceptedPollSettings == null
        val settings = if (settingsRead) phonePollSettings(app, browser = cdpBackendSupported, history = scriptHistoryLimitSupported)
            else checkNotNull(acceptedPollSettings)
        val sampledReady = readyBrowser != null && readyBrowser == settings.browser
        val catalogRequested = browserCatalogSupported && settings.browser != null &&
            (refreshCatalog || settingsRead && (settings.browser != catalogSelection || sampledReady != catalogReady))
        val browserPackages = if (catalogRequested) {
            if ("android" in targets) runCatching { BrowserBackend.installed(app).map { it.packageName }.take(64) }
                .getOrNull() else emptyList()
        } else null
        val routes = if (fullFacts && fileRoutesSupported && commandAdmission != null) {
            try { fileRoutes() } catch (failure: RuntimeException) {
                Log.w("PhoneSession", "File route observation unavailable: " + failure.javaClass.simpleName)
                null
            }
        } else null
        val freshAdmission = commandAdmission.takeIf {
            SystemClock.elapsedRealtime() - sampledAt < checkNotNull(wakeProtocol).freshnessMs
        }
        val fullSample = routes != null && freshAdmission != null
        val unavailableSample = fullFacts && !fullSample
        val staleReadiness = catalogRequested &&
            SystemClock.elapsedRealtime() - sampledAt >= checkNotNull(wakeProtocol).freshnessMs
        val selectedReady = sampledReady && !staleReadiness
        val catalogRetryNeeded = catalogRequested && (browserPackages == null || staleReadiness)
        val reply = api.post("poll", session, fileRoutes = routes.takeIf { fullSample },
            factsRequestId = requestedFacts.takeIf { fullSample || unavailableSample },
            factsUnavailable = unavailableSample,
            processGeneration = observations?.generation,
            processObservations = observations?.payload(), commandAdmission = freshAdmission.takeIf { fullFacts },
            cdpBackend = settings.browser.takeIf { settingsRead || catalogRequested }, browserPackages = browserPackages,
            selectedBrowserReady = selectedReady, browserReadinessOnly = catalogRequested && browserPackages == null,
            scriptHistoryLimit = settings.historyLimit.takeIf { settingsRead },
            userRequestsSupported = true.takeIf { userRequestsSupported })
        acceptedPollSettings = settings
        lastBrowserSelection = settings.browser
        if (catalogRequested) catalogReady = selectedReady
        if (browserPackages != null) {
            catalogSelection = settings.browser
            acceptedCatalogPackages = browserPackages.toSet()
        }
        if (observations != null) processes.acceptObservations(observations)
        val wake = PhoneWakeNotice.parse(reply, "wake_revision")
        return PollReply(reply.optJSONObject("request"), observations, reply.optJSONObject("provider_consent_offer"), settings.browser,
            wake, factSample, unavailableSample, catalogRequested, catalogRetryNeeded)
    }

    private fun poll() {
        if (!active || !connected) return
        if (polling || mcp == null && externalOfferId != null) { pollAgain = true; return }
        polling = true
        pollAgain = false
        main.removeCallbacks(nextPoll)
        val settings = settingsDirty
        val catalog = catalogDirty
        settingsDirty = false
        catalogDirty = false
        val previousUiGeneration = appControlGeneration
        request(pollRequest(settings, catalog), retryTransport = true) { reply ->
            polling = false
            reply.factSample?.let { routeFacts.acknowledge(it, reply.factsUnavailable) }
            if (reply.catalogRetryNeeded && catalogRetryGate.retryAfterFailure(settingsDirty || catalogDirty)) {
                // One retry for this actual failed/stale event, not a new
                // permanent scan loop. Later real events may request again.
                main.postDelayed(catalogRetry, 1_000L)
            } else if (reply.catalogAttempted && !reply.catalogRetryNeeded) {
                main.removeCallbacks(catalogRetry)
            }
            if (catalog && browserCatalogSupported && eventSources?.packageEventsAvailable == false) {
                main.removeCallbacks(packageFallback)
                main.postDelayed(packageFallback, 60_000L)
            }
            handleIntegrationOffer(reply.integrationOffer, previousUiGeneration)
            integrationNotificationChanged()
            commandTranscript?.observe(reply.observations)
            val raw = reply.request
            if (!active) return@request
            factNotice.accept(reply.wake)
            if (raw == null || mcp != null) {
                if (pollAgain || settingsDirty || catalogDirty || routeFacts.pending || factNotice.requestId != null)
                    main.post(nextPoll)
                if (advisoryWake?.accepted(reply.wake.revision) != true) {
                    stop(app.getString(R.string.rc_diag_bridge_disconnected))
                    return@request
                }
            } else advisoryWake?.pause()
            if (raw == null) return@request
            val offeredId = raw.optString("id")
            if (mcp != null && lastOfferedId == offeredId) return@request
            lastOfferedId = offeredId
            if (mcp == null) externalOfferId = offeredId
            if (!uiRecovery.enabled || uiPermanentRevoke || !uiTransportReady ||
                appControl?.offer(raw, previousUiGeneration, appControlGeneration) != true) {
                val installedCdp = reply.browserSelection?.packageName?.isNotEmpty() == true
                val action = runCatching { PhoneAction.parse(raw, targets, allowInstalledCdp = installedCdp) }.getOrNull()?.bindBrowser(reply.browserSelection)
                if (action == null) {
                    val id = raw.optString("id")
                    if (id.isBlank() || id.length > 128) stop(app.getString(R.string.rc_diag_invalid_request)) else result(id, "denied", processGeneration = PhoneAction.generation(raw))
                } else {
                    commandTranscript?.queue(action)
                    if ((action.browserSelection != null && action.browserSelection != phoneBrowserSelection(app)) ||
                        (requiresVisibleApp(action) && previousUiGeneration != appControlGeneration))
                        result(action.id, "cancelled", processGeneration = action.processGeneration)
                    else dispatch(action)
                }
            }
        }
    }

    fun integrationReviewAvailable(offer: PhoneIntegrationOffer): Boolean =
        integrationOffer === offer && offer.appControlGeneration == appControlGeneration &&
            serviceBackedForIntegrationReview() && providerConsentAllowed()

    fun backgroundIntegrationOffer(): PhoneIntegrationOffer? = integrationOffer?.takeIf {
        backgroundIntegrationAlertAllowed(
            claimReady = integrationReviewAvailable(it),
            hostCanPresent = ownership.presentation?.canPresentIntegrationOffer(this, it) == true,
        )
    }

    fun integrationNotificationChanged() = IntegrationReviewNotifications.refresh(app, this)

    private fun setIntegrationOffer(offer: PhoneIntegrationOffer?) {
        if (integrationOffer === offer) return
        integrationOffer = offer
        integrationNotificationChanged()
        ownership.presentation?.onIntegrationApprovalChanged(this)
    }

    private fun handleIntegrationOffer(raw: JSONObject?, offeredUiGeneration: Long) {
        if (raw == null || offeredUiGeneration != appControlGeneration) {
            setIntegrationOffer(null)
            return
        }
        val request = raw.optJSONObject("request")
        val id = request?.optString("id")
        if (integrationOffer?.action?.id != id) setIntegrationOffer(null)
        if (mcp == null || id == null || !Regex("[0-9a-f]{32}").matches(id)) return
        synchronizeIntegrationOffer(id) {
            val action = runCatching { PhoneAction.parse(requireNotNull(request), targets) }.getOrNull()
            val approval = action?.providerRequest as? PhoneMcpProviderRequest.ConsentChange
            if (action == null || approval == null) {
                result(id, "denied")
                return@synchronizeIntegrationOffer null
            }
            val provider = runCatching {
                val client = AndroidMcpClient.get(app)
                val installed = client.integrationForApproval(approval.provider) ?: return@runCatching null
                if (approval is PhoneMcpProviderRequest.RequestDisable &&
                    client.route(approval.provider, approval.routeRef).identity != installed.identity) null else installed
            }.getOrNull()
            if (provider == null) {
                result(id, "unavailable")
                return@synchronizeIntegrationOffer null
            }
            PhoneIntegrationOffer(action, provider, offeredUiGeneration)
        }
    }

    internal fun synchronizeIntegrationOffer(id: String, resolve: () -> PhoneIntegrationOffer?) {
        if (consumedIntegrationId == id) return
        // A different live ID replaces the previous native consent slot.
        consumedIntegrationId = null
        if (integrationOffer?.action?.id == id) {
            ownership.presentation?.onIntegrationApprovalChanged(this)
            return
        }
        if (!deviceUnlocked()) return
        val offer = resolve()
        if (offer == null) consumedIntegrationId = id else setIntegrationOffer(offer)
    }

    private fun providerConsentAllowed() = uiRecovery.agentApprovalReady && uiTransportReady && !uiPermanentRevoke &&
        deviceUnlocked() && app.crossAppPermissionGranted() == true

    fun beginProviderConsent(offer: PhoneIntegrationOffer,
        prepare: PhoneProviderConsentPreparation) {
        val change = offer.action.providerRequest as? PhoneMcpProviderRequest.ConsentChange ?: return
        val presentation = ownership.presentation ?: return
        if (integrationOffer !== offer || !active || !presentation.foreground || !presentation.focused ||
            !providerConsentAllowed()) return
        // Consume before notifying the presentation: refresh must not claim this offer twice.
        val id = offer.action.id
        consumedIntegrationId = id
        setIntegrationOffer(null)
        if (offer.appControlGeneration != appControlGeneration) {
            result(id, "cancelled")
            return
        }
        request({ api.post("claim", session, id).also { check(it.opt("ok") == true) } }, {
            // A conflict confirms this claim did not run. A live re-offer may be claimed again.
            if (consumedIntegrationId == id) consumedIntegrationId = null
            withdrawn()
        }, onUncertainTransport = {
            result(id, "cancelled")
        }) {
            if (consumedIntegrationId != id || ownership.presentation !== presentation || !presentation.foreground || !providerConsentAllowed() ||
                offer.appControlGeneration != appControlGeneration) {
                result(id, "cancelled")
                return@request
            }
            val accepted = AtomicBoolean(true)
            val consent = IntegrationConsent(presentation, accepted)
            val complete: (String?) -> Unit = { error ->
                if (accepted.getAndSet(false) && active) {
                    // Provider results can arrive before Activity.onResume.
                    if (integrationConsent === consent && consent.host.foreground) integrationConsent = null
                    ownership.presentation?.onIntegrationApprovalChanged(this)
                    val report = JSONObject().put("op", change.op)
                    if (error == null) report.put("status", "ok").put("value",
                        JSONObject().put("provider", offer.provider.id).put("enabled", change is PhoneMcpProviderRequest.RequestEnable))
                    else report.put("status", "error").put("error", error)
                    result(id, "completed", content = report, contentKey = "mcp_result")
                }
            }
            val allowed = { active && accepted.get() && consumedIntegrationId == id && ownership.presentation === presentation &&
                offer.appControlGeneration == appControlGeneration && providerConsentAllowed() }
            prepare(allowed, {
                if (allowed() && ownership.presentation === presentation) integrationConsent = consent
            }, complete)
        }
    }

    private fun sessionActive() = active && (ownership.presentation?.foreground == true || staysConnectedWithoutActivity())

    private fun deviceUnlocked() = app.phoneActionUnlocked()

    private fun captureBackgroundCommandLease(action: PhoneAction): (() -> Boolean)? {
        val live = liveBackgroundAdmission()?.takeIf { it() } ?: return null
        if (quickOAuth && action.name.startsWith("cdp_")) {
            val selected = cdpSelection(action) ?: return null
            return quickInstalledBrowserAdmission(action.name, selected, { cdpSelection(action) }, live)
        }
        return live
    }

    private fun commandAdmission(backgroundLease: (() -> Boolean)?) = PhoneCommandAdmission(
        { active }, app::phoneUserUnlocked, { deviceUnlocked() }, backgroundLease,
    )

    private fun dispatchRejection(action: PhoneAction, backgroundLease: (() -> Boolean)? =
        if (requiresVisibleApp(action)) null else captureBackgroundCommandLease(action)): String? {
        val available = when (action.target) {
            "termux" -> TermuxWorkspace.accessState(app) == "probe_required"
            "shizuku" -> execution.reviewShellUid("shizuku", shizukuCommandUid) != null
            "root" -> execution.rootState() == "verified"
            "android" -> true
            else -> false
        }
        val processAvailable = action.process == null || mcp != null && action.target in execution.processModes(targets) &&
            action.processGeneration?.let(processes::isCurrent) == true
        val providerAvailable = action.providerRequest == null || mcp != null && action.target == "android"
        val independentRequest = userRequestsSupported && action.name == "user_request" && action.target == "android" &&
            action.userRequest != null && action.command == null && action.file == null &&
            action.process == null && action.providerRequest == null
        val visible = requiresVisibleApp(action)
        val background = backgroundLease != null
        val cdp = cdpSelection(action)
        val installedCdp = cdp?.packageName?.isNotEmpty() == true
        val browserAvailable = if (action.name.startsWith("browser_") || action.name.startsWith("cdp_")) {
            val current = phoneBrowserSelection(app)
            action.browserCurrent(current) && if (action.name == "browser_open_external") {
                browserCatalogSupported && action.browserSelection != null && action.browserPackage != current.packageName
            } else current.allowsAction(action.name, installedCdp)
        } else true
        val presentationReady = if (installedCdp) ownership.presentation?.foreground == true
            else ownership.presentation?.focused == true
        return ownership.dispatchRejection(commandAdmission(backgroundLease).isAllowed(),
            (action.target in targets || installedCdp || independentRequest) && available && processAvailable &&
                providerAvailable && browserAvailable && (action.file == null || scopedFileAllowed(action)) && (action.userRequest == null || userRequestsSupported),
            presentationReady, background, visible)
    }

    private fun cdpSelection(action: PhoneAction): PhoneBrowserSelection? =
        if (cdpBackendSupported && action.name.startsWith("cdp_")) phoneBrowserSelection(app) else null

    private fun requiresVisibleApp(action: PhoneAction): Boolean =
        (cdpSelection(action)?.packageName ?: BrowserBackend.BUILT_IN) == BrowserBackend.BUILT_IN &&
        action.command == null && action.file == null && action.process == null && action.providerRequest == null &&
            action.userRequest == null &&
            action.name !in setOf("execution_status", "shell_identity", "workspace_status")

    private fun dispatch(action: PhoneAction) {
        val previousUiGeneration = appControlGeneration
        val browserSelection = cdpSelection(action)
        val installedBrowser = browserSelection?.takeUnless { it.packageName == BrowserBackend.BUILT_IN }
        val requiresPresentation = requiresVisibleApp(action)
        val backgroundLease = if (requiresPresentation) null else captureBackgroundCommandLease(action)
        val admission = commandAdmission(backgroundLease)
        val beforeClaim = dispatchRejection(action, backgroundLease)
        if (beforeClaim != null) {
            result(action.id, beforeClaim,
                messageResource = R.string.rc_selected_target_unavailable.takeIf { beforeClaim == "unavailable" },
                processGeneration = action.processGeneration)
            return
        }
        val presentation = ownership.presentation
        val focus = presentation?.focusGeneration
        val providerRequest = action.providerRequest
        // The route reference came from the provider list and remains bound to its local enablement generation.
        val capturedRoute = (providerRequest as? PhoneMcpProviderRequest.Routed)?.let { route ->
            runCatching { AndroidMcpClient.get(app).route(route.provider, route.routeRef) }
        }
        val claimStart = SystemClock.elapsedRealtime()
        request({
            if (!admission.isAllowed()) null else {
                val claimFacts = action.fileRoute?.let { observedFileRoutes(it.scope) }
                if (!admission.isAllowed() || action.fileRoute != null && claimFacts == null) null else api.post("claim", session, action.id, claimFileRoutes = claimFacts)
            }
        }, {
            commandTranscript?.withdraw(action.id)
            withdrawn()
        }, onUncertainTransport = {
            // The claim may have committed, but dispatch did not run without its acknowledgement.
            result(action.id, "cancelled", processGeneration = action.processGeneration)
        }) { claimed ->
            val visible = presentation != null && focus != null &&
                ownership.presentation === presentation && presentation.focusGeneration == focus && presentation.focused
            val staleVisibleClaim = requiresPresentation && previousUiGeneration != appControlGeneration
            val rejection = dispatchRejection(action, backgroundLease)
            val staleBrowserClaim = browserSelection != cdpSelection(action)
            val browserForeground = installedBrowser != null && presentation?.foreground == true &&
                ownership.presentation === presentation
            if (claimed == null || rejection != null || staleVisibleClaim || staleBrowserClaim ||
                !visible && backgroundLease == null && !browserForeground) {
                result(action.id, rejection ?: "cancelled", processGeneration = action.processGeneration)
                return@request
            }
            val deadline = claimStart + claimed.optLong("remaining_ms", 0L).coerceIn(0L, 120_000L) - 1000L
            if (SystemClock.elapsedRealtime() >= deadline) {
                result(action.id, "cancelled", app.getString(R.string.rc_claim_expired), processGeneration = action.processGeneration)
                return@request
            }
            commandTranscript?.dispatched(action.id)
            val command = action.command
            val file = action.file
            val process = action.process
            when {
                action.userRequest != null -> {
                    val report = AgentRequests.get(app).execute(stopId.toString(), action.id, action.userRequest)
                    result(action.id, "completed", content = report, contentKey = "mcp_result",
                        reportAllowed = admission::isAllowed, unauthorizedReportOutcome = "cancelled")
                }
                providerRequest != null -> executeMcpProvider(action, providerRequest, capturedRoute, deadline, admission)
                process != null -> executeProcess(action, process, deadline, admission)
                file != null -> executeFile(action, file, deadline, admission)
                command != null -> executeShell(action, command, deadline, admission)
                action.name == "execution_status" -> result(action.id, "completed", content = execution.status(),
                    contentKey = "execution", reportAllowed = admission::isAllowed, unauthorizedReportOutcome = "cancelled")
                action.name == "shell_identity" -> identifyShell(action, admission)
                action.name == "workspace_status" -> checkWorkspace(action, deadline, admission)
                installedBrowser != null -> executeInstalledCdp(action, installedBrowser, deadline, admission) {
                    backgroundLease != null || presentation?.foreground == true
                }
                else -> requireNotNull(presentation).dispatch(this, action, requireNotNull(focus), deadline)
            }
        }
    }

    private fun executeInstalledCdp(
        action: PhoneAction, selection: PhoneBrowserSelection, deadline: Long, admission: PhoneCommandAdmission,
        foregroundOrLease: () -> Boolean,
    ) {
        refreshBrowserBackend()
        val routeAllowed = { foregroundOrLease() && admission.isAllowed() && selection == phoneBrowserSelection(app) }
        val operationAllowed = { routeAllowed() && SystemClock.elapsedRealtime() < deadline }
        installedCdp.execute(action.name, action.argument, action.text, admitted = operationAllowed) { outcome, detail ->
            if (!active) return@execute
            val contentKey = when (action.name) {
                "cdp_status" -> "detail"
                "cdp_tabs" -> "cdp_tabs"
                "cdp_snapshot" -> "cdp_controls"
                else -> "cdp_selection"
            }
            val withdrawal = if (action.name in setOf("cdp_status", "cdp_tabs", "cdp_snapshot")) "cancelled" else "unknown"
            result(action.id, outcome, content = detail, contentKey = contentKey, reportAllowed = routeAllowed,
                unauthorizedReportOutcome = withdrawal)
        }
    }

    private fun executeMcpProvider(action: PhoneAction, request: PhoneMcpProviderRequest,
        capturedRoute: Result<AndroidMcpRoute>?, deadline: Long, admission: PhoneCommandAdmission) {
        val client = AndroidMcpClient.get(app)
        val operationAllowed = { admission.isAllowed() && SystemClock.elapsedRealtime() < deadline }
        var running = true
        fun renewLease() {
            main.postDelayed({
                if (running && active) keepReviewAlive(::renewLease)
            }, 20_000L)
        }
        renewLease()
        processWorker.execute {
            var reportRoutes = emptyList<AndroidMcpRoute>()
            var savedFile: AndroidMcpSavedFile? = null
            fun errorResult(code: String) = JSONObject()
                .put("op", request.op).put("status", "error").put("error", code)
            val report = try {
                val value = when (request) {
                    PhoneMcpProviderRequest.Discover -> JSONObject().put("providers", JSONArray().apply {
                        client.providers().take(32).forEach { provider ->
                            put(phoneMcpProviderMetadata(provider.id, provider.label, provider.description)
                                .put("enabled", provider.enabled))
                        }
                    })
                    is PhoneMcpProviderRequest.ConsentChange -> error("Approval requires a visible prompt")
                    PhoneMcpProviderRequest.Providers -> {
                        val providers = client.authorizedProviders(operationAllowed).take(32)
                        reportRoutes = providers.map { it.route }
                        JSONObject().put("providers", JSONArray().apply {
                            providers.forEach { provider ->
                                put(phoneMcpProviderMetadata(provider.id, provider.label, provider.description)
                                    .put("route_ref", provider.routeRef))
                            }
                        })
                    }
                    is PhoneMcpProviderRequest.Plugins -> {
                        val providers = JSONArray()
                        val value = JSONObject().put("mode", request.mode.wireValue).put("providers", providers)
                        when (request.mode) {
                            PhoneMcpProviderRequest.PluginMode.ACTIVE -> {
                                val authorized = client.authorizedProviders(operationAllowed).take(32)
                                // Capture every published route before fetching tools; publication rechecks them all.
                                reportRoutes = authorized.map { it.route }
                                authorized.forEach { provider ->
                                    providers.put(phoneMcpProviderMetadata(provider.id, provider.label, provider.description)
                                        .put("route_ref", provider.routeRef))
                                }
                                if (request.showTools) {
                                    // A later tools call can outlive an earlier provider's installation.
                                    client.withFinalInstallationCheck(reportRoutes, operationAllowed) {
                                        phoneMcpPluginTools(value) { index ->
                                            // client.tools validates the tools/list response on this captured route.
                                            client.tools(authorized[index].route, null, operationAllowed)
                                        }
                                    }
                                }
                            }
                            PhoneMcpProviderRequest.PluginMode.INACTIVE -> {
                                client.inactiveProviders(operationAllowed).take(32).forEach { provider ->
                                    providers.put(phoneMcpProviderMetadata(provider.id, provider.label, provider.description))
                                }
                            }
                        }
                        value
                    }
                    is PhoneMcpProviderRequest.Routed -> {
                        val route = checkNotNull(capturedRoute)
                        reportRoutes = listOfNotNull(route.getOrNull())
                        when (request) {
                            is PhoneMcpProviderRequest.Tools -> client.tools(route.getOrThrow(), request.cursor, operationAllowed)
                            is PhoneMcpProviderRequest.Call -> client.call(route.getOrThrow(), request.tool, request.arguments, operationAllowed)
                            is PhoneMcpProviderRequest.SaveFile -> client.saveFile(route.getOrThrow(), request.uri,
                                request.name, operationAllowed).also { savedFile = it }.value
                            is PhoneMcpProviderRequest.Batch -> executePhoneMcpBatch(request, operationAllowed) { tool, arguments ->
                                client.call(route.getOrThrow(), tool, arguments, operationAllowed)
                            }
                        }
                    }
                }
                phoneMcpProviderReport(request.op, value)
            } catch (failure: AndroidMcpException) {
                if (failure.code == "provider_outcome_unknown") null else errorResult(failure.code)
            } catch (_: Exception) {
                errorResult("provider_unavailable")
            }
            val reportAllowed = { operationAllowed() && reportRoutes.all(client::isCurrent) }
            main.post {
                running = false
                if (!active) return@post
                if (!sessionActive()) {
                    stop(app.getString(R.string.rc_session_left_foreground))
                    return@post
                }
                if (!reportAllowed()) {
                    result(action.id, "unknown")
                    return@post
                }
                // Delivery and transport retries run on the worker. Keep live Binder/URI checks off the UI thread.
                result(action.id, if (report == null) "unknown" else "completed", content = report,
                    contentKey = "mcp_result", reportAllowed = { reportAllowed() && savedFile?.reportAllowed?.invoke() != false })
            }
        }
    }

    private fun executeProcess(action: PhoneAction, process: PhoneProcessRequest, deadline: Long, admission: PhoneCommandAdmission) {
        val uid = execution.reviewShellUid(action.target, shizukuCommandUid)
            ?.takeIf { action.expectedUid == null || action.expectedUid == it }
        if (uid == null) {
            result(action.id, "unavailable", app.getString(R.string.rc_shell_identity_unavailable),
                processGeneration = action.processGeneration, processStartFailure =
                    ProcessStartFailure.EXECUTION_IDENTITY_UNAVAILABLE.takeIf { process is PhoneProcessRequest.Start })
            return
        }
        val authorized: (() -> Boolean)? = if (process is PhoneProcessRequest.Start) {
            execution.processAuthorization(action.target, uid)
        } else ({ true })
        if (authorized == null) {
            result(action.id, "unavailable", processGeneration = action.processGeneration,
                processStartFailure = ProcessStartFailure.EXECUTION_AUTHORIZATION_UNAVAILABLE)
            return
        }
        val admitted = requireNotNull(action.processGeneration)
        val runnerId = if (process is PhoneProcessRequest.Io) process.runnerId else action.id
        val operationAllowed = { admission.isAllowed() && processes.isCurrent(admitted) }
        val observeTermuxIo = action.target == "termux" && process is PhoneProcessRequest.Io
        val began = SystemClock.elapsedRealtime()
        processWorker.execute {
            val report = processes.run(action.id, action.target, uid, process, deadline, admitted, authorized, operationAllowed)
            report.handshakeFailure?.let { failure ->
                Log.i("ControlTermuxHandshake",
                    "phase=${failure.phase.name} cause=${failure.cause.name} elapsed_ms=${failure.elapsedMillis}")
            }
            val publicationFailure = java.util.concurrent.atomic.AtomicReference<ProcessIoFailure?>()
            fun withdrawReport() {
                if (process is PhoneProcessRequest.Start) processes.withdrawStartPublication(runnerId, admitted)
                else processes.discard(runnerId)
            }
            val reportAllowed = {
                val allowed = report.report == null || operationAllowed() && report.reportAuthorized()
                if (!allowed) {
                    if (observeTermuxIo && publicationFailure.get() == null) {
                        publicationFailure.compareAndSet(null, ProcessIoFailure(
                            ProcessIoPhase.PUBLISH_RECEIPT, ProcessIoFailureCause.AUTHORIZATION_WITHDRAWN,
                            processIoElapsedMillis(began, SystemClock.elapsedRealtime()),
                        ))
                    }
                    withdrawReport()
                }
                allowed
            }
            main.post {
                if (!active) return@post
                if (!sessionActive()) {
                    stop(app.getString(R.string.rc_session_left_foreground))
                    return@post
                }
                if (!reportAllowed()) {
                    result(action.id, if (report.outcome == "cancelled") "cancelled" else "unknown",
                        processGeneration = admitted, processIoFailure = { publicationFailure.get() })
                    return@post
                }
                result(action.id, report.outcome, content = report.report, contentKey = "process_result",
                    onWithdrawn = ::withdrawReport,
                    onAccepted = {
                        if (processes.isCurrent(admitted)) {
                            val cursor = (process as? PhoneProcessRequest.Io)?.frame
                                ?.optLong("cursor", -1L)?.takeIf { it >= 0L }
                            processes.acceptTerminal(runnerId, report.report, cursor)
                        }
                    }, reportAllowed = reportAllowed, processGeneration = admitted, processStartFailure = report.startFailure,
                    processIoFailure = { allowed -> if (allowed) report.ioFailure else publicationFailure.get() },
                    publishAllowedReport = { packet, send ->
                        if (process is PhoneProcessRequest.Start) processes.withStartPublication(runnerId, admitted, packet, send)
                        else send()
                    })
            }
        }
    }

    private fun executeFile(action: PhoneAction, file: JSONObject, deadline: Long, admission: PhoneCommandAdmission) {
        val uid = execution.reviewShellUid(action.target, shizukuCommandUid)
            ?.takeIf { action.expectedUid == null || action.expectedUid == it }
        val facts = observedFileRoutes(action.fileRoute?.scope)
        val destination = facts?.let { fileDestination(action, it) }
        if (uid == null || destination == null || !scopedFileAllowed(action, facts, destination)) {
            result(action.id, "unavailable")
            return
        }
        val authorized = execution.processAuthorization(action.target, uid)
        val operationAllowed = { admission.isAllowed() && authorized?.invoke() == true &&
            (destination.route == null || scopedFileAllowed(action, observedFileRoutes(destination.route.scope), destination)) }
        val payload = if (action.fileRoute == null && destination.route != null) JSONObject(file.toString()).apply {
            put("path", destination.path)
            if (optString("op") == "cd") put("cwd", destination.route.root)
        } else file
        fun launch(request: JSONObject, stopAt: Long, transfer: PhoneBinaryTransfer? = null) {
            val route = destination.route
            var scratch: ControlFileScratch? = null
            val command = try {
                if (ControlFileScratch.required(uid, route?.scope, request.optString("op"), request.optString("kind"))) {
                    scratch = ControlFileScratch.create(app.filesDir, requireNotNull(route), destination.path)
                }
                PhoneFiles.command(app, action.target, uid, request, stopAt, binaryTransfer = transfer != null,
                    route = route, scratch = scratch)
            } catch (_: Exception) { null }
            if (command == null) {
                scratch?.release()
                transfer?.cancel()
                result(action.id, "unavailable")
                return
            }
            updateStatus { app.getString(R.string.rc_diag_file_running) }
            fun deliver(parsed: ShellResult) {
                result(action.id, parsed.outcome, content = parsed.report, contentKey = "file_result",
                    reportAllowed = { operationAllowed() || parsed.report == null })
            }
            val finish = requests.finishOnce<ShellResult> { parsed ->
                if (transfer == null) deliver(parsed)
                else transfer.finish(parsed) { verified -> main.post { if (sessionActive()) deliver(verified) } }
            }
            fun onFinished(finished: ShellResult) {
                val parsed = if (scratch?.release() == false) ShellResult("unknown") else PhoneFiles.receipt(finished, uid)
                fun complete(checked: ShellResult) {
                    if (checked.outcome != "completed" || checked.report?.optString("status") != "ok") transfer?.cancel()
                    finish(checked)
                }
                val op = request.optString("op")
                val publishes = op == "write" || op == "patch" ||
                    (op == "transfer" && request.optString("kind") == "upload")
                if (uid == 0 && route?.scope == "control" && publishes &&
                    parsed.outcome == "completed" && parsed.report?.optString("status") == "ok") {
                    val digest = parsed.report.optString("sha256")
                    processWorker.execute {
                        val readable = ControlFileReadback.matches(route.root, destination.path, digest, stopAt)
                        main.post { complete(if (readable) parsed else ShellResult("unknown")) }
                    }
                } else complete(parsed)
            }
            try {
                execution.runShell(action.target, command, uid, stopAt, operationAllowed, ::onFinished)
            } catch (_: RuntimeException) {
                scratch?.release()
                transfer?.cancel()
                finish(ShellResult("unknown"))
            }
        }
        if (file.optString("op") != "transfer") {
            launch(payload, minOf(deadline, SystemClock.elapsedRealtime() + shellObservationMillis))
        } else if (!operationAllowed()) {
            result(action.id, "unavailable")
        } else {
            pendingBinaryTransfers[action.id] = PhoneBinaryTransfer.enqueue(
                app, payload, deadline, action.target, uid, operationAllowed,
            ) { transfer ->
                main.post {
                    val pending = pendingBinaryTransfers.remove(action.id) != null
                    if (transfer != null && pending && operationAllowed()) {
                        launch(transfer.helperRequest, transfer.deadline, transfer)
                    } else {
                        transfer?.cancel()
                        if (sessionActive()) result(action.id, "unavailable")
                    }
                }
            }
        }
    }

    private fun cancelPendingBinaryTransfers() {
        pendingBinaryTransfers.values.forEach { cancel -> cancel() }
        pendingBinaryTransfers.clear()
    }

    private fun executeShell(action: PhoneAction, command: ShellCommand, deadline: Long, admission: PhoneCommandAdmission) {
        val uid = execution.reviewShellUid(action.target, shizukuCommandUid)
            ?.takeIf { action.expectedUid == null || action.expectedUid == it }
        if (uid == null) {
            result(action.id, "unavailable", messageResource = R.string.rc_shell_identity_unavailable)
            return
        }
        val authorized = execution.processAuthorization(action.target, uid)
        val operationAllowed = { admission.isAllowed() && authorized?.invoke() == true }
        updateStatus { app.getString(R.string.rc_shell_running) }
        val finish = requests.finishOnce<ShellResult> { finished ->
            val messageResource = when (finished.outcome) {
                "unknown" -> R.string.rc_shell_unknown
                "needs_user" -> R.string.rc_shell_needs_access
                else -> null
            }
            result(action.id, finished.outcome, content = finished.report, contentKey = "shell_result",
                reportAllowed = { operationAllowed() || finished.report == null }, messageResource = messageResource)
        }
        execution.runShell(action.target, command, uid, deadline, operationAllowed, finish)
    }

    private fun identifyShell(action: PhoneAction, admission: PhoneCommandAdmission) {
        if (execution.reviewShellUid(action.target, shizukuCommandUid) == null) {
            result(action.id, "unavailable", messageResource = R.string.rc_shell_identity_unavailable)
            return
        }
        execution.identify(action.target, shizukuCommandUid) { identity ->
            if (sessionActive()) result(action.id, if (identity != null) "completed" else "unavailable",
                content = identity, contentKey = "identity", reportAllowed = admission::isAllowed, unauthorizedReportOutcome = "cancelled")
        }
    }

    private fun checkWorkspace(action: PhoneAction, deadline: Long, admission: PhoneCommandAdmission) {
        updateStatus { app.getString(R.string.rc_diag_termux_checking) }
        TermuxWorkspace.check(app, deadline) { outcome, message ->
            if (sessionActive()) result(action.id, outcome, message, legacyWorkspaceResult = true,
                reportAllowed = admission::isAllowed)
        }
    }

    private fun updateTunnelStatus(state: PhoneTunnel.State = PhoneTunnel.state) {
        if (!ownsBridge) return
        if (tunnelState == state) return
        tunnelState = state
        updateStatus(::idleStatus)
    }

    private fun idleStatus(): String {
        val label = when (val state = tunnelState) {
            null, PhoneTunnel.State.CONNECTED -> ""
            PhoneTunnel.State.STOPPED -> PhoneTunnel.State.STARTING.label(app)
            else -> state.label(app)
        }
        return if (backgroundNotificationsMissing) app.getString(R.string.rc_background_foreground_only, label).trimStart() else label
    }

    private fun withdrawn() {
        updateStatus { app.getString(R.string.rc_diag_request_withdrawn) }
        poll()
    }

    private fun updateStatus(message: String) = updateStatus { message }

    private fun updateStatus(message: () -> String) {
        statusText = message
        ownership.presentation?.onStatus(this, status)
    }

    private fun requestStatus(outcome: String): String {
        val resource = when (outcome) {
        "cancelled" -> R.string.rc_diag_request_cancelled
        "denied" -> R.string.rc_diag_request_denied
        "unknown" -> R.string.rc_diag_request_unknown
        "unavailable" -> R.string.rc_diag_request_unavailable
        "failed" -> R.string.rc_diag_request_failed
        "expired" -> R.string.rc_diag_request_expired
        "needs_user" -> R.string.rc_diag_request_needs_user
        "completed" -> R.string.rc_diag_request_completed
            else -> null
        }
        return if (resource != null) app.getString(resource) else app.getString(R.string.rc_diag_request_status, outcome)
    }

    private fun checkLocalMcp(mcp: McpBearer) {
        // Only the static tunnel listener owns the build's default loopback MCP port.
        fun usesDefaultListener() = !PhoneBridgeAuthentication.isOAuthRunning &&
            PhoneBridgeAuthentication.activeLocalEndpoint == null
        if (!usesDefaultListener()) return
        connectionChecks.execute {
            if (!active || !usesDefaultListener()) return@execute
            val result = runCatching { PhoneMcpCheck.check(mcp.value) }
            if (!active) return@execute
            result.fold(
                { Log.i("PhoneTunnel", it) },
                { Log.w("PhoneTunnel", "stage=local-mcp-check exception=${it.javaClass.simpleName}") },
            )
        }
    }

    companion object {
        var current: PhoneSession? = null
            private set
        private val worker = newIdleSerialWorker()
        private val connectionChecks = newIdleSerialWorker()
    }
}

/** Only installed-browser inspection and existing navigation may borrow a Quick worker lease. */
internal fun quickInstalledBrowserAdmission(action: String, selected: PhoneBrowserSelection,
    current: () -> PhoneBrowserSelection?, live: () -> Boolean): (() -> Boolean)? {
    if (selected.packageName == BrowserBackend.BUILT_IN ||
        (action != "cdp_status" && action != "cdp_tabs" && action != "cdp_select" &&
            OwnedCdpAction.entries.none { it.wire == action })) return null
    return { live() && current() == selected }
}

/** Check the complete wire envelope, including JSON escaping and UTF-8 expansion. */
internal fun phoneMcpProviderReport(op: String, value: JSONObject): JSONObject {
    val report = JSONObject().put("op", op).put("status", "ok").put("value", value)
    if (report.toString().toByteArray(Charsets.UTF_8).size > PhoneMcpProviderRequest.maxJsonBytes) {
        throw AndroidMcpException("provider_result_too_large")
    }
    return report
}

/** Populate tools only while all metadata and the accumulated tools fit the same receipt budget. */
internal fun phoneMcpPluginTools(value: JSONObject, loadTools: (Int) -> JSONObject) {
    phoneMcpProviderReport("plugins", value)
    val providers = value.getJSONArray("providers")
    for (index in 0 until providers.length()) {
        val tools = loadTools(index)
        providers.getJSONObject(index).put("tools", JSONObject().put("tools", tools.getJSONArray("tools")).apply {
            if (tools.has("nextCursor")) put("nextCursor", tools.getString("nextCursor"))
        })
        phoneMcpProviderReport("plugins", value)
    }
}

/** Provider text is opaque metadata, never a command or a link to follow. */
internal fun phoneMcpProviderMetadata(id: String, label: String, description: String): JSONObject {
    var end = 0
    var bytes = 0
    while (end < label.length) {
        val codePoint = label.codePointAt(end)
        val size = when {
            codePoint <= 0x7f -> 1
            codePoint <= 0x7ff -> 2
            codePoint <= 0xffff -> 3
            else -> 4
        }
        if (bytes + size > 256) break
        bytes += size
        end += Character.charCount(codePoint)
    }
    return JSONObject().put("id", id).put("label", label.substring(0, end))
        .put("description", dev.aicore.app.phone.mcp.normalizeAndroidMcpDescription(description))
}

internal fun Context.phoneUserUnlocked(): Boolean =
    getSystemService(UserManager::class.java)?.isUserUnlocked == true

internal fun Context.phoneActionUnlocked(allowNonsecureKeyguard: Boolean = false): Boolean {
    val keyguard = getSystemService(KeyguardManager::class.java) ?: return false
    return phoneActionUnlocked(
        userUnlocked = phoneUserUnlocked(),
        deviceLocked = keyguard.isDeviceLocked,
        keyguardShowing = keyguard.isKeyguardLocked,
        keyguardSecure = allowNonsecureKeyguard && keyguard.isKeyguardSecure,
        allowNonsecureKeyguard = allowNonsecureKeyguard,
    )
}

internal fun backgroundIntegrationAlertAllowed(claimReady: Boolean, hostCanPresent: Boolean): Boolean =
    claimReady && !hostCanPresent
