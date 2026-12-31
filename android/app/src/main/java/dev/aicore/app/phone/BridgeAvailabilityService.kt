package dev.aicore.app.phone

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import dev.aicore.app.R
import dev.aicore.app.phone.browser.LocalAppBootBackends
import dev.aicore.app.phone.browser.LocalAppBootStore
import dev.aicore.app.phone.crossapp.crossAppPermissionGranted
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor

/** Fixed logcat vocabulary. Intent actions, credentials, profiles and grant identifiers never enter the event. */
internal enum class BridgeLifecycleReason {
    FIRST_CREATE, RECREATE_IN_PROCESS, SERVICE_DESTROY,
    EXPLICIT_START, FOREGROUND_RESUME, BOOT, PACKAGE_UPDATE, VERIFIED_UPDATE, STICKY_RESTART,
    EXPLICIT_STOP, SESSION_END, NOTIFICATION_UNAVAILABLE, CONTROLLER_CHANGE, SETTINGS_IMPORT, LOCAL_CONFIG_REFRESH;

    fun record(context: Context) {
        TunnelIncidentLog.service(context, this)
    }
}

private fun BackgroundRecoveryOrigin.lifecycleReason(): BridgeLifecycleReason = when (this) {
    BackgroundRecoveryOrigin.STICKY -> BridgeLifecycleReason.STICKY_RESTART
    BackgroundRecoveryOrigin.BOOT -> BridgeLifecycleReason.BOOT
    BackgroundRecoveryOrigin.PACKAGE_REPLACED -> BridgeLifecycleReason.PACKAGE_UPDATE
    BackgroundRecoveryOrigin.FOREGROUND_VERIFIED_UPDATE -> BridgeLifecycleReason.VERIFIED_UPDATE
}

/** Keeps the authenticated listener available under an opt-in foreground service. */
class BridgeAvailabilityService : Service() {
    private val worker = newIdleSerialWorker()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var admission: BackgroundControllerAdmission? = null
    @Volatile private var credentialRevision = 0L
    private var credentialRecovery: BackgroundControllerCredentialRecovery<RememberedControllerCredentials>? = null
    private var promotedProfile: String? = null
    @Volatile private var ownedSession: PhoneSession? = null
    private val runStore by lazy { BackgroundRunStore(this) }
    private var pendingQuickRecovery: UUID? = null
    private val localAppBootBackends = LocalAppBootBackends(this, worker)
    private var localAppBootGrant: UUID? = null
    @Volatile private var activeGrant: BackgroundRunGrant? = null
    private val protection = BackgroundSessionProtection<PhoneSession>(::acquireSessionWakeLock)
    private var shizukuProtection: BackgroundShizukuProtection? = null
    private var rootProtection: BackgroundDirectRootProtection? = null
    private var appControlAdmitted = false
    private var appControlRevoked = false
    private var observingAccessibility = false
    private val accessibilityChanges = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) { refreshAppControl() }
    }
    @Volatile private var readyCredential: RememberedControllerCredentials? = null
    private var restoringExecution: PhoneExecution? = null
    private val backgroundRootProbe = BackgroundRootProbeAdmission()
    private var observingSystem = false
    private var notificationMessage = R.string.rc_background_starting
    private val notificationDelivery = BackgroundNotificationDelivery()
    private val systemChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                LocalAppBootStore.ACTION_REVOKED -> {
                    intent.getStringExtra(LocalAppBootStore.EXTRA_ORIGIN)?.let(localAppBootBackends::revoke)
                }
                LocalApps.ACTION_CHANGED -> {
                    if (!intent.getBooleanExtra(LocalApps.EXTRA_ENABLED, false)) localAppBootBackends.stop()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    val canRestore = restoreUnlocked()
                    if (!canRestore) cancelRestore()
                    ownedSession?.suspendAppControl()
                    ownedSession?.systemAuthorizationChanged()
                    if (readyCredential != null && !canRestore) updateNotification(availabilityMessage(canRestore))
                }
                // A device without a keyguard can wake without USER_PRESENT; recovery still rechecks admission and lock state.
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_UNLOCKED, Intent.ACTION_USER_PRESENT -> {
                    if (intent.action == Intent.ACTION_USER_UNLOCKED) {
                        worker.execute { runCatching { PhoneBridgeNative.prepareAppStorage() } }
                        credentialRecovery?.resume()
                    }
                    ownedSession?.appControlWake()
                    ownedSession?.systemAuthorizationChanged(unlocked = intent.action == Intent.ACTION_USER_UNLOCKED)
                    ownedSession?.integrationNotificationChanged()
                    if (readyCredential != null) {
                        updateNotification(availabilityMessage(), force = intent.action == Intent.ACTION_SCREEN_ON)
                        restoreWhenUnlocked()
                    }
                    startLocalAppsAfterBoot()
                }
                else -> if (!canNotify(this@BridgeAvailabilityService)) disable(this@BridgeAvailabilityService, BridgeLifecycleReason.NOTIFICATION_UNAVAILABLE)
                else ownedSession?.integrationNotificationChanged()
            }
        }
    }
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onCreate() {
        super.onCreate()
        (if (previouslyCreated) BridgeLifecycleReason.RECREATE_IN_PROCESS else BridgeLifecycleReason.FIRST_CREATE).record(this)
        previouslyCreated = true
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rebuild presentation only. Locale changes must not restart the active listener or tunnel.
        if (admission != null && runningService === this) {
            notifications.createNotificationChannel(NotificationChannel(CHANNEL,
                getString(R.string.rc_background_title), NotificationManager.IMPORTANCE_LOW))
            updateNotification(notificationMessage, force = true)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Also covers the listener surviving after the last Activity has been destroyed.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && !AgentRequests.retainsUiWindow()) {
            smallthingz.ui.graphics.NoiseTexture.releaseUiResources()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            val expected = intent.data?.lastPathSegment?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            if (expected != null && stopMatchingGrant(this, expected)) return START_NOT_STICKY
            if (intent.data == null && activeGrant == null && stagedSession == null && promotedProfile != null) {
                disable(this, BridgeLifecycleReason.EXPLICIT_STOP)
                return START_NOT_STICKY
            }
            if (promotedProfile != null) return START_STICKY
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (admission == null && settingsRouteRecoveryRequired(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val origin = if (intent == null) BackgroundRecoveryOrigin.STICKY else recoveryOrigin(intent.action)
        if (origin == BackgroundRecoveryOrigin.STICKY) BridgeLifecycleReason.STICKY_RESTART.record(this)
        val restored = origin?.takeIf { activeGrant == null && stagedSession == null }?.let(runStore::recover)
        if (origin == BackgroundRecoveryOrigin.FOREGROUND_VERIFIED_UPDATE &&
            (restored == null || restored.id.toString() != intent?.getStringExtra(RESTORE_RUN))) {
            if (admission != null || stagedSession != null) return START_STICKY
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // Committed mode is authoritative even before PhoneSession.open reaches its worker.
        if (!BackgroundBridgePolicy.allowsServiceStart(quickModeSelected(this),
                stagedSession?.active == true || ownedSession?.active == true || restored?.quick == true || pendingQuickRecovery != null)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val id = restored?.controller?.toString() ?: profileId(this)
        val allowed = canNotify(this)
        if (restored == null && allowed && id == promotedProfile && id != null && runningService === this && admission != null) {
            val stagedGrant = newStagedGrant(id)
            if (stagedSession != null) {
                if (stagedGrant != null && activateGrant(stagedGrant)) {
                    adoptSession(id)
                    refreshProtection()
                    updateNotification(notificationMessage)
                } else abandonStagedSession(id)
            }
            credentialRecovery?.resume()
            restoreWhenUnlocked()
            return START_STICKY
        }
        admission = null
        detachSession()
        main.removeCallbacksAndMessages(null)
        if (id == null || !allowed) {
            abandonStagedSession(id)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val grant = restored ?: newStagedGrant(id)
        if (stagedSession != null && grant == null) {
            abandonStagedSession(id)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.rc_background_title),
            NotificationManager.IMPORTANCE_LOW))
        notificationMessage = R.string.rc_background_starting
        val opening = notification(notificationMessage, grant)
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, opening, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION, opening)
            notificationDelivery.delivered(notificationMessage, grant?.id)
        } catch (_: IllegalStateException) {
            abandonStagedSession(id)
            stopSelf(startId)
            return START_NOT_STICKY
        } catch (_: SecurityException) {
            abandonStagedSession(id)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (grant != null && !activateGrant(grant, restoring = restored != null)) {
            abandonStagedSession(id)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (restored != null && origin != null) {
            TunnelIncidentLog.service(this, origin.lifecycleReason(), restored = true)
        }
        pendingQuickRecovery = restored?.takeIf { it.quick }?.id
        localAppBootGrant = restored?.takeIf { origin == BackgroundRecoveryOrigin.BOOT }?.id
        promotedProfile = id
        runningService = this
        adoptSession(id)
        observeSystem()
        notifyObservers()
        PhoneTunnel.initialize(this)
        val request = BackgroundControllerAdmission(id)
        credentialRevision = PhoneActivity.controllerStoreRevision
        admission = request
        refreshProtection()
        fun current() = request.current(admission, profileId(this)) && canNotify(this)
        credentialRecovery = BackgroundControllerCredentialRecovery(
            current = { current() && !settingsRouteRecoveryRequired(this) },
            execute = { work -> worker.execute { work() } },
            schedule = { delay, work -> main.postDelayed({ work() }, delay) },
            load = {
                val store = RememberedControllerStore(applicationContext)
                val result = store.loadForBackground(request, ::current)
                if (result !is RememberedControllerRead.Ready && result != RememberedControllerRead.Cancelled && current()) {
                    runCatching { LocalPhoneBridge.shared.suspendAvailability(this) }
                }
                result
            },
            ready = { checkListener(it, ::current) },
            retrying = {
                if (notificationMessage != R.string.rc_background_retrying) updateNotification(R.string.rc_background_retrying)
            },
            failed = { updateNotification(R.string.rc_background_failed) },
        )
        credentialRecovery?.resume()
        return START_STICKY
    }

    private fun checkListener(credential: RememberedControllerCredentials, current: () -> Boolean, lastReady: Boolean? = null,
        retryDelay: Long = 1_000L) {
        if (!current()) return
        val credentialBoundToQuick = activeGrant?.quick == true
        val observedSession = ownedSession
        worker.execute {
            var localUnavailable = false
            var localPermissionMissing = false
            val (quick, ready) = try {
                // Release the settings lock before entering LocalPhoneBridge: native startup
                // already reads settings while holding the listener ownership monitor.
                val quick = credentialBoundToQuick || quickModeSelected(this)
                quick to BackgroundBridgePolicy.checkListener(quick, observeQuick = {
                        current() && observedSession != null && ownedSession === observedSession && observedSession.ownsQuickBackgroundListener(credential.bearer)
                    }, maintainNamed = {
                        if (PhoneLocalNetworkAccess.missingForSelectedLocal(this)) {
                            localPermissionMissing = true
                            if (current()) runCatching { LocalPhoneBridge.shared.suspendAvailability(this) }
                            false
                        } else checkBackgroundListener(
                            attempt = { LocalPhoneBridge.shared.keepAvailable(this, credential.bearer, onLocalUnavailable = {
                                if (it is LocalNetworkPermissionRequired) localPermissionMissing = true
                                else localUnavailable = true
                            }) {
                                current() && !credentialBoundToQuick && !quickModeSelected(this)
                            } },
                            release = { if (current()) LocalPhoneBridge.shared.suspendAvailability(this) },
                        )
                    })
            } catch (_: LinkageError) {
                main.post { if (current()) updateNotification(R.string.rc_background_failed) }
                return@execute
            }
            main.post {
                if (!current()) return@post
                if (quick && observedSession !== ownedSession) {
                    checkListener(credential, current)
                    return@post
                }
                val openingQuick = quick && pendingQuickRecovery != null && observedSession == null
                readyCredential = credential.takeIf { ready || openingQuick }
                refreshProtection()
                if (ready != lastReady || localUnavailable != (notificationMessage == R.string.rc_local_listener_retrying) ||
                    localPermissionMissing != (notificationMessage == R.string.rc_local_network_permission_required)) {
                    updateNotification(when {
                        ready -> availabilityMessage()
                        localPermissionMissing -> R.string.rc_local_network_permission_required
                        localUnavailable -> R.string.rc_local_listener_retrying
                        quick -> R.string.rc_background_starting
                        else -> R.string.rc_background_retrying
                    })
                }
                if (ready || openingQuick) restoreWhenUnlocked()
                val nextCheck = if (ready) 60_000L else retryDelay
                val nextRetry = if (ready) 1_000L else (retryDelay * 2).coerceAtMost(30_000L)
                main.postDelayed({ checkListener(credential, current, ready, nextRetry) }, nextCheck)
            }
        }
    }

    private fun updateNotification(message: Int, force: Boolean = false) {
        notificationMessage = message
        val grant = activeGrant
        val permitted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!permitted) notificationDelivery.clear()
        else if (notificationDelivery.needsDelivery(message, grant?.id, force)) {
            // Rebuild SystemUI only on an actual presentation change. A screen
            // wake or configuration change still refreshes an externally removed
            // or newly localized notification. Forced refresh invalidates the
            // previous projection before notify; commit only after it returns.
            notifications.notify(NOTIFICATION, notification(message, grant))
            notificationDelivery.delivered(message, grant?.id)
        }
        if (ownedSession == null && activeGrant != null) notifyObservers()
    }

    private fun notification(message: Int, grant: BackgroundRunGrant? = activeGrant): Notification {
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = Intent(this, PhoneActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val stop = Intent(this, BridgeAvailabilityService::class.java).setAction(STOP).apply {
            grant?.let { data = Uri.parse("rc://background/${it.id}") }
        }
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.rc_background_title)).setContentText(getString(message))
            .setSmallIcon(R.drawable.rc_session_controls).setOnlyAlertOnce(true).setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, immutable))
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.rc_close), getString(R.string.rc_background_disable),
                PendingIntent.getService(this, 1, stop, immutable)).build())
            .build()
    }

    private fun newStagedGrant(profile: String): BackgroundRunGrant? = stagedSession
        ?.takeIf { it.active && it.backgroundProfile == profile }
        ?.let { runStore.newGrant(it.stopId, profile, it.targets, it.admittedShizukuUid, it.appControlAdmitted, it.appControlRevoked) }

    private fun activateGrant(grant: BackgroundRunGrant, restoring: Boolean = false): Boolean {
        val stagedQuickRun = stagedSession?.quickBackgroundRun?.takeIf { it.id == grant.id }
        if (!runStore.save(grant, stagedQuickRun, restoring)) return false
        activeGrant = grant
        appControlAdmitted = grant.appControlAdmitted
        appControlRevoked = grant.appControlRevoked
        sessionProfileId = grant.controller.toString()
        preferences(this).edit().remove(PROFILE).apply()
        return true
    }

    private fun observeSystem() {
        if (observingSystem) return
        val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED).apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(LocalApps.ACTION_CHANGED)
            addAction(LocalAppBootStore.ACTION_REVOKED)
            addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
        }
        observingSystem = runCatching {
            ContextCompat.registerReceiver(this, systemChanges, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        observingAccessibility = runCatching {
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, accessibilityChanges)
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, accessibilityChanges)
        }.isSuccess
    }

    // The listener uses the CPU for the lifetime of the acknowledged, user-stoppable session.
    @SuppressLint("WakelockTimeout")
    private fun acquireSessionWakeLock(): AutoCloseable? = runCatching {
        val power = getSystemService(PowerManager::class.java) ?: return@runCatching null
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:ControlSession")
        val release = AutoCloseable { runCatching { if (lock.isHeld) lock.release() } }
        var handedOff = false
        try {
            lock.acquire()
            handedOff = true
            release
        } finally {
            if (!handedOff && lock.isHeld) runCatching { lock.release() }
        }
    }.getOrNull()

    private fun refreshProtection() {
        val grant = activeGrant
        val admitted = grant != null && admission != null && runningService === this &&
            PhoneTunnel.provider(this) == grant.provider && isRunning(this, grant.controller.toString())
        val session = ownedSession?.takeIf { admitted && it.active }
        val lease = protection.update(session, session?.isConnectedForBackground() == true)
        val root = rootProtection
        if (root != null) {
            if (root.session !== session || !root.isOpen()) {
                root.close()
                rootProtection = null
            } else if (lease != null) {
                root.attach(lease)
            }
        }
        val uid = lease?.session?.admittedShizukuUid?.takeIf { it == grant?.shizukuUid }
        if (shizukuProtection?.matches(lease, uid) == true) return
        shizukuProtection?.close()
        shizukuProtection = if (lease != null && uid != null && rootProtection == null) {
            BackgroundShizukuProtection(applicationContext, lease, uid).also { it.start() }
        } else null
    }

    private fun clearProtection() {
        protection.clear()
        shizukuProtection?.close()
        shizukuProtection = null
        rootProtection?.close()
        rootProtection = null
    }

    private fun availabilityMessage(canRestore: Boolean = restoreUnlocked()): Int {
        val liveLease = ownedSession?.let(::transportRecoveryAdmission)
        return backgroundAvailabilityMessage(phoneUserUnlocked(), liveLease?.invoke() == true, canRestore)
    }

    private fun restoreUnlocked(): Boolean {
        val promoted = activeGrant?.let {
            admission != null && runningService === this && PhoneTunnel.provider(this) == it.provider &&
                isRunning(this, it.controller.toString())
        } == true
        return phoneActionUnlocked(allowNonsecureKeyguard = promoted)
    }

    private fun startLocalAppsAfterBoot() {
        val grant = activeGrant?.takeIf { it.id == localAppBootGrant && "termux" in it.targets } ?: return
        val session = ownedSession ?: return
        localAppBootBackends.start(grant.boot) {
            activeGrant?.let { it.id == grant.id && it.boot == grant.boot && "termux" in it.targets } == true &&
                localAppBootGrant == grant.id && ownedSession === session &&
                runningService === this && admission != null && session.isConnectedForBackground() &&
                "termux" in session.targets && phoneActionUnlocked() && restoreUnlocked() &&
                canNotify(this)
        }
    }

    private fun restoreWhenUnlocked() {
        refreshAppControl()
        val grant = activeGrant ?: return
        val credential = readyCredential?.takeIf { it.profile.id == grant.controller.toString() } ?: return
        val live = ownedSession
        if (live == null && !grant.quick && (credentialRevision != PhoneActivity.controllerStoreRevision ||
                settingsRouteRecoveryRequired(this))) return
        val quickRecovery = grant.quick && pendingQuickRecovery == grant.id && live == null
        if (live == null && !BackgroundBridgePolicy.allowsNewSession(grant.quick || quickModeSelected(this), quickRecovery)) return
        if (restoringExecution != null || PhoneSession.current !== live || !restoreUnlocked() || !canNotify(this)) return
        val liveTargets = live?.targetsForRecovery()
        if (live != null && (!live.canRefreshTargets() || liveTargets?.containsAll(grant.targets) == true)) return
        lateinit var execution: PhoneExecution
        execution = PhoneExecution(applicationContext) {
            main.post { if (ownedSession?.usesExecution(execution) == true) restoreWhenUnlocked() }
        }
        restoringExecution = execution
        fun runAdmitted() = activeGrant === grant && ownedSession === live && PhoneSession.current === live &&
            admission != null && restoreUnlocked() && canNotify(this) && readyCredential === credential
        fun current(): Boolean {
            if (restoringExecution !== execution) return false
            if (runAdmitted()) return true
            cancelRestore()
            return false
        }
        if (live == null) updateNotification(R.string.rc_background_restoring)
        refreshBackgroundTargets(grant.targets, liveTargets, ::current, expectedShizukuUid = grant.shizukuUid,
            termux = { complete ->
                if (TermuxWorkspace.accessState(this) != "probe_required") complete(false)
                else TermuxWorkspace.probe(this, SystemClock.elapsedRealtime() + 8000L) { outcome, _ ->
                    complete(outcome == "completed")
                }
            },
            root = { complete ->
                val executable = RootShell.executable()?.let { it to File(it).lastModified() }
                if (!backgroundRootProbe.shouldCheck(executable) || executable == null) complete(false)
                else execution.verifyRoot { verification ->
                    if (current()) {
                        backgroundRootProbe.observed(executable, verification)
                        complete(verification.identity == RootShell.Identity.VERIFIED)
                    }
                }
            },
            shizukuUid = { execution.shizukuAccess().commandUid },
        ) { targets, shizukuUid, existing ->
            restoringExecution = null
            if (existing) {
                requireNotNull(live).addRecoveredTargets(grant.targets, grant.shizukuUid, targets,
                    shizukuUid, execution, ::runAdmitted)
                execution.close()
                return@refreshBackgroundTargets
            }
            if (targets.isEmpty()) {
                execution.close()
                updateNotification(R.string.rc_background_targets_unavailable)
                return@refreshBackgroundTargets
            }
            val routeAdmitted = if (quickRecovery) runStore.quickRunCurrent(grant.id) else !quickModeSelected(this)
            if (!routeAdmitted || !runAdmitted()) {
                execution.close()
                return@refreshBackgroundTargets
            }
            val endpoint = PhoneRuntimeEndpoints.current.pairOrigin
            val pairing = PhoneActivity.randomToken()
            val session = PhoneSession(applicationContext, PhoneTransport(endpoint, pairing), targets, shizukuUid,
                execution, requireNotNull(McpBearer.supplied(credential.bearer)), backgroundNotificationsMissing = false,
                closeExecutionOnStop = true)
            session.backgroundProfile = credential.profile.id
            if (quickRecovery) session.bindRecoveredQuickGrant(grant.id)
            check(session.transferTo(this))
            ownedSession = session
            pendingQuickRecovery = null
            val quickAdmission: (() -> Boolean)? = if (quickRecovery) {
                { ownedSession === session && admission != null && restoreUnlocked() && canNotify(this) &&
                    !settingsRouteRecoveryRequired(this) && runStore.quickRunCurrent(grant.id) }
            } else null
            session.open(endpoint, pairing, restoreAppControl = appControlAdmitted && "android" in targets,
                quickRecoveryCurrent = quickAdmission)
            notifyObservers()
        }
    }

    private fun refreshAppControl() {
        val grant = activeGrant ?: return
        if (admission == null || runningService !== this || promotedProfile != grant.controller.toString() ||
            PhoneTunnel.provider(this) != grant.provider || !canNotify(this)) return
        if (phoneActionUnlocked() && crossAppPermissionGranted() == false && appControlAdmitted) {
            if (!persistAppControlAdmission(grant, false)) return
        }
        val session = ownedSession?.takeIf { it.active && PhoneSession.current === it } ?: return
        session.refreshAppControl(this, grant.id, appControlAdmitted, appControlRevoked)
    }

    private fun saveAppControlAdmission(session: PhoneSession, admitted: Boolean): Boolean {
        val grant = activeGrant ?: return false
        if (ownedSession !== session || !session.active || PhoneSession.current !== session ||
            session.backgroundProfile != grant.controller.toString() || PhoneTunnel.provider(this) != grant.provider) return false
        return persistAppControlAdmission(grant, admitted)
    }

    private fun persistAppControlAdmission(grant: BackgroundRunGrant, admitted: Boolean): Boolean {
        if (activeGrant !== grant || (admitted && appControlRevoked)) return false
        if (appControlAdmitted == admitted && appControlRevoked == !admitted) return true
        if (!runStore.updateAppControl(grant, admitted)) {
            if (!admitted) disable(this)
            return false
        }
        // Keep the identity captured by shell recovery callbacks stable.
        appControlAdmitted = admitted
        appControlRevoked = !admitted
        return true
    }

    private fun transportRecoveryAdmission(session: PhoneSession, quickBearer: String? = null): (() -> Boolean)? {
        val grant = activeGrant ?: return null
        val lease = protection.leaseFor(session) ?: return null
        if (ownedSession !== session || admission == null || runningService !== this ||
            !isRunning(this, grant.controller.toString()) || PhoneTunnel.provider(this) != grant.provider) return null
        val app = applicationContext
        val profile = grant.controller.toString()
        fun matchesQuickCredential() = quickBearer == null || readyCredential?.let {
            it.profile.id == profile && it.bearer == quickBearer
        } == true
        if (!matchesQuickCredential()) return null
        return {
            session.active && lease.isActive() && ownedSession === session && matchesQuickCredential() && canNotify(app) &&
                PhoneTunnel.provider(app) == grant.provider
        }
    }

    private fun recoverExpiredPairing(session: PhoneSession): Boolean {
        if (quickModeSelected(this) || PhoneSession.current !== session) return false
        return recoverExpiredBackgroundPairing(session, { ownedSession }, {
            activeGrant?.takeIf { admission != null && runningService === this &&
                isRunning(this, it.controller.toString()) }
        }, release = { ready ->
            localAppBootBackends.stop()
            cancelRestore()
            clearProtection()
            session.releaseExpiredPairing(ready)
            notifyObservers()
        }, restore = {
            ownedSession = null
            updateNotification(if (restoreUnlocked()) R.string.rc_background_restoring else R.string.rc_background_locked)
            restoreWhenUnlocked()
        })
    }

    private fun cancelRestore() {
        val execution = restoringExecution ?: return
        restoringExecution = null
        execution.close()
        TermuxWorkspace.cancel(this)
    }

    private fun detachSession() {
        notificationDelivery.clear()
        localAppBootGrant = null
        localAppBootBackends.stop()
        clearProtection()
        cancelRestore()
        backgroundRootProbe.reset()
        readyCredential = null
        pendingQuickRecovery = null
        credentialRecovery = null
        val grant = activeGrant
        activeGrant = null
        appControlAdmitted = false
        appControlRevoked = false
        promotedProfile = null
        if (runningService === this) runningService = null
        val session = ownedSession
        ownedSession = null
        if (stagedSession == null && sessionProfileId == (grant?.controller?.toString() ?: session?.backgroundProfile)) {
            sessionProfileId = null
        }
        session?.serviceEnded(this)
        if (grant != null || session != null) notifyObservers()
    }

    private fun adoptSession(profile: String) {
        val session = stagedSession?.takeIf { it.backgroundProfile == profile } ?: return
        if (ownedSession?.active == true || !session.transferTo(this)) return
        stagedSession = null
        ownedSession = session
        session.integrationNotificationChanged()
        rootProtection = stagedRootProtection?.takeIf { it.session === session }
        if (rootProtection == null) stagedRootProtection?.close()
        stagedRootProtection = null
    }

    private fun abandonStagedSession(profile: String?) {
        val session = stagedSession?.takeIf { it.backgroundProfile == profile } ?: return
        stagedSession = null
        stagedRootProtection?.close()
        stagedRootProtection = null
        if (sessionProfileId == profile) sessionProfileId = null
        session.backgroundProfile = null
        session.backgroundPromotionFailed()
    }

    override fun onDestroy() {
        BridgeLifecycleReason.SERVICE_DESTROY.record(this)
        admission = null
        detachSession()
        if (observingSystem) unregisterReceiver(systemChanges)
        if (observingAccessibility) contentResolver.unregisterContentObserver(accessibilityChanges)
        main.removeCallbacksAndMessages(null)
        worker.execute { runCatching { LocalPhoneBridge.shared.suspendAvailability(this) } }
        worker.shutdown()
        super.onDestroy()
    }

    internal companion object {
        private var previouslyCreated = false // Service lifecycle callbacks run on main.
        private const val CHANNEL = "rc.background"
        private const val NOTIFICATION = 7320
        internal const val INTEGRATION_REVIEW_ACTION = IntegrationReviewNotifications.REVIEW_ACTION
        internal const val INTEGRATION_REVIEW_TICKET = IntegrationReviewNotifications.REVIEW_TICKET

        internal fun takeIntegrationReview(ticket: String?): PhoneIntegrationReview? =
            IntegrationReviewNotifications.takeReview(ticket)

        private const val STOP = "app.smallthingz.control.action.DISABLE_BACKGROUND"
        private const val RECOVER_UPDATED_RUN = "app.smallthingz.control.action.RECOVER_UPDATED_RUN"
        private const val RESTORE_RUN = "restore_run"
        internal const val PROFILE = "profile"
        private const val NOTIFICATION_PERMISSION_ASKED = "notificationPermissionAsked"
        @Volatile private var runningService: BridgeAvailabilityService? = null
        @Volatile private var sessionProfileId: String? = null
        private var stagedSession: PhoneSession? = null
        private var stagedRootProtection: BackgroundDirectRootProtection? = null
        private val observers = mutableSetOf<() -> Unit>()
        private var stopPersistenceFailed = false
        // Main-thread Start and Stop invalidate any update probe still returning from its worker.
        private var runGeneration = 0L

        fun currentSession(): PhoneSession? = runningService?.ownedSession?.takeIf { it.active }

        fun sessionConnected(session: PhoneSession) {
            val service = runningService ?: return
            if (service.ownedSession === session) {
                service.refreshProtection()
                if (service.readyCredential != null) service.updateNotification(service.availabilityMessage())
                service.startLocalAppsAfterBoot()
            }
        }

        fun appControlAdmissionChanged(session: PhoneSession, admitted: Boolean): Boolean =
            runningService?.saveAppControlAdmission(session, admitted) == true

        fun appControlReadinessChanged() {
            Handler(Looper.getMainLooper()).post {
                PhoneSession.current?.appControlReadinessChanged()
                runningService?.refreshAppControl()
            }
        }
        fun restoringSession(): Boolean = runningService?.activeGrant != null && currentSession() == null
        fun approvedTargetSelection(): PhoneTargetSelection? = runningService?.activeGrant?.let {
            PhoneTargetSelection(it.targets, it.shizukuUid)
        }
        fun recoveryMessage(): Int? = if (stopPersistenceFailed) R.string.rc_background_stop_not_saved
            else runningService?.notificationMessage?.takeIf { restoringSession() }?.let {
                if (it == R.string.rc_background_ready) R.string.rc_background_restoring else it
            }

        fun observe(change: () -> Unit): AutoCloseable {
            observers.add(change)
            return AutoCloseable { observers.remove(change) }
        }

        private fun notifyObservers() { observers.toList().forEach { it() } }

        // Resolve observers on main so each render reads the current endpoint, even after detach.
        internal fun quickPresentationChanged() {
            Handler(Looper.getMainLooper()).post { notifyObservers() }
        }

        /** Used on the main thread, after Android has accepted the foreground promotion. */
        fun isRunning(context: Context, profile: String): Boolean =
            runningService?.promotedProfile == profile && profileId(context) == profile && canNotify(context)

        fun canNotify(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)?.let {
            it.areNotificationsEnabled() && it.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        } == true
        fun preferences(context: Context) = deviceStorage(context).getSharedPreferences("control.background", Context.MODE_PRIVATE)
        fun profileId(context: Context): String? = sessionProfileId ?: preferences(context).getString(PROFILE, null)

        fun takeNotificationPermissionRequest(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
            val prefs = preferences(context)
            if (prefs.getBoolean(NOTIFICATION_PERMISSION_ASKED, false)) return false
            prefs.edit().putBoolean(NOTIFICATION_PERMISSION_ASKED, true).apply()
            return true
        }

        fun beginSession(context: Context, profile: RememberedControllerProfile, session: PhoneSession): Boolean {
            require(profile.kind == RememberedControllerKind.ON_DEVICE_MCP)
            if (!canNotify(context)) return false
            check(stagedSession == null && currentSession() == null)
            runGeneration++
            stopPersistenceFailed = false
            session.backgroundProfile = profile.id
            sessionProfileId = profile.id
            stagedSession = session
            if (resumeKnownProfile(context, BridgeLifecycleReason.EXPLICIT_START)) return true
            stagedSession = null
            sessionProfileId = null
            session.backgroundProfile = null
            return false
        }

        /** The only caller is the explicit, focused Start path. Recovery never obtains a new su child. */
        fun prepareDirectRootForStart(context: Context, session: PhoneSession, execution: PhoneExecution) {
            if (stagedSession !== session || !session.active || "root" !in session.targets || !canNotify(context) ||
                !session.usesExecution(execution) || execution.rootState() != "verified" || stagedRootProtection != null) return
            if (session.admittedShizukuUid?.let { execution.reviewShellUid("shizuku", it) } != null) return
            val su = RootShell.executable() ?: return
            stagedRootProtection = BackgroundDirectRootProtection(context, session).also { it.prepare(su) }
        }

        fun stagedOpeningCurrent(session: PhoneSession, revision: Long): Boolean =
            revision == PhoneActivity.controllerStoreRevision &&
                (stagedSession === session || openingOwner(session, revision, stagedOnly = true)?.invoke() == true)

        fun openingClosed(session: PhoneSession, retired: Boolean) {
            if (stagedSession === session) {
                stagedSession = null
                stagedRootProtection?.close()
                stagedRootProtection = null
            }
            val service = runningService ?: return
            releaseWithdrawnOpening(session, retired, { runningService?.ownedSession?.takeIf { runningService === service } },
                { delay, task -> service.main.postDelayed({ task() }, delay) }) {
                service.ownedSession = null
                service.clearProtection()
                notifyObservers()
            }
        }

        fun openingOwner(session: PhoneSession, revision: Long, stagedOnly: Boolean = false,
            requireReady: Boolean = false): (() -> Boolean)? {
            val service = runningService ?: return null
            val grant = service.activeGrant ?: return null
            val admitted = service.admission ?: return null
            if (grant.quick || service.ownedSession !== session || (stagedOnly && grant.id != session.stopId)) return null
            val credential = service.readyCredential
            return {
                val ready = service.readyCredential
                val credentialCurrent = if (ready == null) !requireReady && credential == null && grant.id == session.stopId
                    else (credential == null || ready === credential) && ready.profile.id == grant.controller.toString() &&
                        ready.bearer == session.mcp?.value
                credentialCurrent && session.active && service.ownedSession === session && runningService === service &&
                    service.activeGrant === grant && service.admission === admitted &&
                    service.credentialRevision == revision && PhoneActivity.controllerStoreRevision == revision &&
                    admitted.current(service.admission, profileId(service)) &&
                    canNotify(service) && !settingsRouteRecoveryRequired(service) && !quickModeSelected(service) &&
                    PhoneTunnel.provider(service) == grant.provider && service.runStore.contains(grant.id)
            }
        }

        fun transportRecoveryAdmission(session: PhoneSession, quickBearer: String? = null): (() -> Boolean)? =
            runningService?.transportRecoveryAdmission(session, quickBearer)

        fun recoverExpiredPairing(session: PhoneSession): Boolean = runningService?.recoverExpiredPairing(session) == true

        fun endSession(context: Context, profile: String, session: PhoneSession) {
            if (profileId(context) == profile && (stagedSession === session || runningService?.ownedSession === session)) {
                disable(context)
            }
        }

        /** Both notifications belong to the same Start, including a Stop delivered after screen-off. */
        fun stopMatchingGrant(context: Context, expected: UUID): Boolean {
            val matches = matchesBackgroundStop(expected, stagedSession?.stopId, runningService?.activeGrant) {
                BackgroundRunStore(context).contains(it)
            }
            if (matches) disable(context, BridgeLifecycleReason.EXPLICIT_STOP)
            return matches
        }

        private fun quickModeSelected(context: Context): Boolean = CommittedPhoneSettings.access {
            PhoneTunnel.provider(context) == TunnelProvider.CLOUDFLARE &&
                TunnelConfigStore(context).cloudflareMode() == CloudflareConnectionMode.QUICK
        }

        private fun resumeKnownProfile(context: Context, reason: BridgeLifecycleReason): Boolean =
            profileId(context) != null && canNotify(context) && !settingsRouteRecoveryRequired(context) &&
                BackgroundBridgePolicy.allowsServiceStart(quickModeSelected(context),
                    stagedSession?.active == true || runningService?.ownedSession?.active == true) &&
                startService(context, null, reason)

        fun resume(context: Context, worker: Executor, stillForeground: () -> Boolean) {
            val app = context.applicationContext
            resumeKnownProfile(app, BridgeLifecycleReason.FOREGROUND_RESUME)
            if (stagedSession != null || runningService?.activeGrant != null || PhoneSession.current?.active == true) return
            val generation = runGeneration
            // If Android interrupted package-replaced delivery, opening the app can finish
            // that same recovery only when Android records the update as the process exit.
            worker.execute {
                val grant = BackgroundRunStore(app).recover(BackgroundRecoveryOrigin.FOREGROUND_VERIFIED_UPDATE) ?: return@execute
                ContextCompat.getMainExecutor(app).execute {
                    if (generation == runGeneration && stillForeground() && stagedSession == null && runningService?.activeGrant == null &&
                        PhoneSession.current?.active != true && canNotify(app) && !settingsRouteRecoveryRequired(app)) {
                        startService(app, RECOVER_UPDATED_RUN, BridgeLifecycleReason.VERIFIED_UPDATE, grant.id)
                    }
                }
            }
        }

        fun systemResume(context: Context, action: String) {
            if (!canNotify(context) || settingsRouteRecoveryRequired(context)) return
            val origin = recoveryOrigin(action) ?: return
            if (runningService?.activeGrant == null && BackgroundRunStore(context).recover(origin) == null) return
            startService(context, action, origin.lifecycleReason())
        }

        private fun recoveryOrigin(action: String?): BackgroundRecoveryOrigin? = when (action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED -> BackgroundRecoveryOrigin.BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> BackgroundRecoveryOrigin.PACKAGE_REPLACED
            RECOVER_UPDATED_RUN -> BackgroundRecoveryOrigin.FOREGROUND_VERIFIED_UPDATE
            else -> null
        }

        private fun startService(context: Context, action: String?, reason: BridgeLifecycleReason, expectedRun: UUID? = null): Boolean = runCatching {
            val start = Intent(context, BridgeAvailabilityService::class.java).setAction(action)
            if (expectedRun != null) start.putExtra(RESTORE_RUN, expectedRun.toString())
            reason.record(context)
            context.startForegroundService(start)
        }.isSuccess

        fun disable(context: Context) = disable(context, BridgeLifecycleReason.SESSION_END)

        internal fun disable(context: Context, reason: BridgeLifecycleReason) {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                val app = context.applicationContext
                Handler(Looper.getMainLooper()).post { disable(app, reason) }
                return
            }
            reason.record(context)
            runGeneration++
            val pending = stagedSession
            val service = runningService
            val owned = service?.ownedSession
            stagedSession = null
            stagedRootProtection?.close()
            stagedRootProtection = null
            sessionProfileId = null
            service?.admission = null
            service?.clearProtection()
            service?.ownedSession = null
            service?.activeGrant = null
            service?.localAppBootGrant = null
            service?.localAppBootBackends?.stop()
            service?.cancelRestore()
            fun persistStop() {
                stopPersistenceFailed = !runCatching {
                    val saved = BackgroundRunStore(context).stop()
                    preferences(context).edit().remove(PROFILE).apply()
                    saved
                }.getOrDefault(false)
            }
            val session = owned?.takeIf { it.active } ?: pending?.takeIf { it.active }
            if (session == null) persistStop() else session.stop("", ::persistStop)
            context.stopService(Intent(context, BridgeAvailabilityService::class.java))
            if (stopPersistenceFailed) {
                Toast.makeText(context, R.string.rc_background_stop_not_saved, Toast.LENGTH_LONG).show()
            }
            notifyObservers()
        }
    }
}

class BridgeRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action in setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            BridgeAvailabilityService.systemResume(context, action)
        }
    }
}

internal fun backgroundAvailabilityMessage(userUnlocked: Boolean, liveLease: Boolean, canRestore: Boolean): Int =
    if (canRestore || userUnlocked && liveLease) R.string.rc_background_ready else R.string.rc_background_locked
