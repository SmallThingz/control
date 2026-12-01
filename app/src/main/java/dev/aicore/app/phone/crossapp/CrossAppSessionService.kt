package dev.aicore.app.phone.crossapp

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.aicore.app.R
import dev.aicore.app.phone.BridgeAvailabilityService
import dev.aicore.app.phone.PhoneActivity
import dev.aicore.app.phone.UiActionObservation
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Owns only a locally started cross-app session. The existing Activity keeps its ordinary mode. */
class CrossAppSessionService : Service() {
    private class Start(val consent: CrossAppConsent, val transport: CrossAppTransport, val nonce: String,
        val recoveryAdmitted: (() -> Boolean)? = null) {
        var cancelled = false
        fun uri(): Uri = Uri.parse("rc://cross-app/$nonce")
    }

    private class Session(val start: Start, val accessibility: CrossAppAccessibilityService) {
        val references = CrossAppReferences()
        val windowReferences = CrossAppWindowReferences()
        var connected = false
        var window: CrossAppWindow? = null
        var generation = 0L
        var windowCheckPending = false
        var windowCheckAgain = false
        var request: Pending? = null
    }

    private enum class Stage { PREPARING, CLAIMING, DISPATCHING }

    private class Pending(
        val request: CrossAppRequest,
        val window: CrossAppWindow?,
        val generation: Long,
        val reference: CrossAppReference?,
        val expiresAt: Long,
    ) {
        val live = AtomicBoolean(true)
        val targeted = window == null || window.target != null
        var inspection: CrossAppInspection? = null
        var observation: UiActionObservation<CrossAppOutcome>? = null
        var stage = Stage.PREPARING
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var listening = false
    private val systemChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when {
                !notificationsAvailable(context) -> endServiceFailure(CrossAppStatus.NOTIFICATIONS_REQUIRED)
                intent.action == Intent.ACTION_SCREEN_OFF -> end(CrossAppStatus.INACTIVE, CrossAppClose.SCREEN_OFF)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val running = session ?: return
        if (owner !== this || !notificationsAvailable(this)) return
        // Refresh text and the channel name without changing session ownership or its Stop capability.
        try {
            getSystemService(NotificationManager::class.java)?.notify(notificationId, makeNotification(running.start))
        } catch (_: SecurityException) {
            // A notification permission revocation is reconciled by the existing system observer.
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nonce = intent?.data?.lastPathSegment
        if (intent?.action == stopAction) {
            if (session?.start?.nonce == nonce && session != null) end(CrossAppStatus.INACTIVE)
            else {
                val expected = nonce?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                if (expected != null) BridgeAvailabilityService.stopMatchingGrant(this, expected)
                if (session == null && staged == null) stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        val start = staged?.takeIf { intent?.action == startAction && it.nonce == nonce }
        if (start == null || session != null) {
            if (session == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        staged = null
        val accessibility = CrossAppAccessibilityService.connected
        val promoted = runCatching {
            val notification = makeNotification(start)
            if (Build.VERSION.SDK_INT >= 34) startForeground(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(notificationId, notification)
        }.isSuccess
        val failure = when {
            start.cancelled -> CrossAppStatus.INACTIVE
            start.recoveryAdmitted?.invoke() == false -> CrossAppStatus.INACTIVE
            !promoted -> CrossAppStatus.START_FAILED
            !notificationsAvailable(this) -> CrossAppStatus.NOTIFICATIONS_REQUIRED
            accessibility == null -> CrossAppStatus.ACCESSIBILITY_REQUIRED
            crossAppPermissionGranted() != true -> CrossAppStatus.ACCESSIBILITY_REQUIRED
            !crossAppScreenOpen() -> CrossAppStatus.INACTIVE
            else -> null
        }
        if (failure != null) {
            if (!start.cancelled) {
                val reason = when (failure) {
                    CrossAppStatus.INACTIVE -> screenCloseReason()
                    CrossAppStatus.ACCESSIBILITY_REQUIRED -> CrossAppClose.BINDING_LOST
                    CrossAppStatus.START_FAILED, CrossAppStatus.NOTIFICATIONS_REQUIRED -> serviceFailureReason(start)
                    else -> CrossAppClose.END_SESSION
                }
                runCatching { start.transport.close(reason) }
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            publish(failure)
            return START_NOT_STICKY
        }
        val running = Session(start, requireNotNull(accessibility))
        session = running
        owner = this
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(this, systemChanges, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            listening = true
            running.accessibility.disconnected = { end(CrossAppStatus.ACCESSIBILITY_REQUIRED, CrossAppClose.BINDING_LOST) }
            running.accessibility.windowChanged = { focusChanged, windowPackage, _ ->
                val foreignWindow = windowPackage != null && windowPackage != running.window?.packageName
                if (foreignWindow || focusChanged != null) invalidateScope(running)
                checkWindow(running)
            }
            running.accessibility.contentChanged = { windowId, eventPackage ->
                if (running.window?.let { it.id == windowId && it.packageName == eventPackage } == true) invalidateScope(running)
            }
            if (!running.accessibility.watchSession(true)) {
                end(CrossAppStatus.ACCESSIBILITY_REQUIRED, CrossAppClose.BINDING_LOST)
                return START_NOT_STICKY
            }
            start.transport.start { event -> if (session === running) onTransportEvent(running, event) }
        } catch (_: RuntimeException) {
            endServiceFailure(CrossAppStatus.START_FAILED)
        }
        return START_NOT_STICKY
    }

    private fun onTransportEvent(running: Session, event: CrossAppTransportEvent) {
        when (event) {
            CrossAppTransportEvent.Connected -> {
                running.connected = true
                publish(CrossAppStatus.WAITING_FOR_APP)
                checkWindow(running)
            }
            is CrossAppTransportEvent.Requested -> receive(running, event.request)
            is CrossAppTransportEvent.Withdrawn -> {
                running.request?.takeIf { it.request.id == event.id }?.let { clearRequest(running, it) }
            }
            CrossAppTransportEvent.Disconnected -> endServiceFailure(CrossAppStatus.DISCONNECTED)
        }
    }

    private fun checkWindow(running: Session) {
        if (session !== running || !running.connected) return
        if (running.windowCheckPending) { running.windowCheckAgain = true; return }
        running.windowCheckPending = true
        running.accessibility.currentWindow(null) { observed ->
            if (session !== running) return@currentWindow
            running.windowCheckPending = false
            if (running.windowCheckAgain) {
                running.windowCheckAgain = false
                checkWindow(running)
                return@currentWindow
            }
            updateWindow(running, observed?.takeIf { it.inputFocused }?.window)
        }
    }

    private fun updateWindow(running: Session, window: CrossAppWindow?) {
        if (running.window != window) {
            running.window = window
            invalidateScope(running)
        }
        if (session === running) publish(if (window == null) CrossAppStatus.WAITING_FOR_APP else CrossAppStatus.ACTIVE)
    }

    private fun invalidateScope(running: Session) {
        running.generation++
        if (!running.references.targeted) clearReferences(running)
        val pending = running.request ?: return
        if (pending.targeted) return
        pending.live.set(false)
        if (pending.stage != Stage.DISPATCHING) complete(running, pending, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
    }

    private fun receive(running: Session, request: CrossAppRequest) {
        if (!running.connected || running.request != null) return
        if (!notificationsAvailable(this)) { endServiceFailure(CrossAppStatus.NOTIFICATIONS_REQUIRED); return }
        if (!crossAppScreenOpen()) { end(CrossAppStatus.INACTIVE, screenCloseReason()); return }
        val now = SystemClock.elapsedRealtime()
        val selected = running.references.find(request, now)
        val selectedWindow = request.windowRef?.let { running.windowReferences.find(it, now) }
        val inventory = request.operation == CrossAppOperation.WINDOWS
        val snapshot = request.operation == CrossAppOperation.SNAPSHOT
        val window = when {
            inventory -> null
            request.windowRef != null -> selectedWindow?.window
            snapshot -> running.window
            selected?.window?.target != null -> selected.window
            selected?.window == running.window -> running.window
            else -> null
        }
        if (!inventory && window == null) {
            sendReceipt(running, request, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
            return
        }
        val pending = Pending(request, window, running.generation, selected,
            minOf(now + requestMillis, selected?.expiresAt ?: Long.MAX_VALUE, selectedWindow?.expiresAt ?: Long.MAX_VALUE))
        running.request = pending
        main.postDelayed({
            if (owns(running, pending)) complete(running, pending, CrossAppReceipt(CrossAppOutcome.CANCELLED))
        }, pending, pending.expiresAt - now)
        if (window == null) {
            claim(running, pending)
            return
        }
        running.accessibility.inspect(window, {
            pending.live.get() && SystemClock.elapsedRealtime() < pending.expiresAt
        }) { inspection ->
            if (!owns(running, pending)) return@inspect
            if (!fresh(running, pending) || inspection == null || !window.matches(inspection.window) ||
                selected != null && !inspection.contains(selected.node)) {
                complete(running, pending, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
                return@inspect
            }
            if (pending.targeted) {
                pending.inspection = inspection
                claim(running, pending)
                return@inspect
            }
            running.accessibility.currentWindow(inspection.window.packageName) { focused ->
                if (!owns(running, pending)) return@currentWindow
                updateWindow(running, focused?.window)
                if (!owns(running, pending)) return@currentWindow
                if (!fresh(running, pending) || focused?.inputFocused != true) {
                    complete(running, pending, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
                } else {
                    pending.inspection = inspection
                    claim(running, pending)
                }
            }
        }
    }

    private fun claim(running: Session, pending: Pending) {
        pending.stage = Stage.CLAIMING
        runCatching {
            running.start.transport.claim(pending.request.id) { claim -> dispatch(running, pending, claim) }
        }.onFailure { if (session === running) endServiceFailure(CrossAppStatus.DISCONNECTED) }
    }

    private fun dispatch(running: Session, pending: Pending, claim: CrossAppClaim) {
        if (!owns(running, pending) || pending.stage != Stage.CLAIMING) return
        if (claim !is CrossAppClaim.Granted) { clearRequest(running, pending); return }
        val deadline = minOf(claim.deadlineElapsedRealtime, pending.expiresAt)
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0 || !crossAppScreenOpen() || !fresh(running, pending)) {
            complete(running, pending, CrossAppReceipt(CrossAppOutcome.CANCELLED))
            return
        }
        if (!notificationsAvailable(this)) { endServiceFailure(CrossAppStatus.NOTIFICATIONS_REQUIRED); return }
        val target = pending.reference?.node
        clearReferences(running)
        pending.stage = Stage.DISPATCHING
        val observation = UiActionObservation(deadline, SystemClock::elapsedRealtime,
            cancelled = CrossAppOutcome.CANCELLED, unknown = CrossAppOutcome.UNKNOWN)
        pending.observation = observation
        fun finish(
            outcome: CrossAppOutcome?, fresh: CrossAppInspection? = null,
            windows: List<CrossAppWindowObservation>? = null, timedOut: Boolean = false,
        ) {
            if (!owns(running, pending)) return
            val receipt = observation.finishCrossApp(outcome, timedOut) ?: return
            val snapshot = fresh?.takeIf { receipt.outcome == CrossAppOutcome.COMPLETED }?.let { share(running, it) }
            val inventory = windows?.takeIf { receipt.outcome == CrossAppOutcome.COMPLETED }?.let {
                val refs = running.windowReferences
                val items = refs.share(it, SystemClock.elapsedRealtime())
                main.postDelayed({ refs.expire(SystemClock.elapsedRealtime()) }, refs, CrossAppReferences.lifetimeMillis)
                items
            }
            complete(running, pending, CrossAppReceipt(receipt.outcome, snapshot, inventory))
        }
        main.removeCallbacksAndMessages(pending)
        main.postDelayed({ finish(CrossAppOutcome.CANCELLED, timedOut = true) }, pending, remaining)
        val active = { pending.live.get() && SystemClock.elapsedRealtime() < deadline }
        val window = pending.window
        if (window == null) {
            clearWindowReferences(running)
            running.accessibility.windowInventory(active) { windows ->
                if (active() && windows != null) finish(CrossAppOutcome.COMPLETED, windows = windows)
                else finish(CrossAppOutcome.UNAVAILABLE)
            }
            return
        }
        val inspection = checkNotNull(pending.inspection)
        if (target == null) {
            running.accessibility.inspect(inspection.window, active) { current ->
                if (!owns(running, pending)) return@inspect
                val matches = current != null && if (pending.targeted) window.matches(current.window)
                    else current == inspection && running.window == inspection.window
                if (active() && matches) {
                    finish(CrossAppOutcome.COMPLETED, current)
                } else finish(CrossAppOutcome.UNAVAILABLE)
            }
        } else {
            val tryDispatchInput = { pending.live.get() && observation.tryDispatch() }
            running.accessibility.act(inspection.window, target, pending.request.operation, pending.request.text, active, tryDispatchInput) { outcome ->
                finish(outcome)
            }
        }
    }

    private fun owns(running: Session, pending: Pending) = session === running && running.request === pending

    private fun fresh(running: Session, pending: Pending): Boolean {
        val now = SystemClock.elapsedRealtime()
        return owns(running, pending) && pending.live.get() && now < pending.expiresAt &&
            (pending.targeted || running.generation == pending.generation && running.window == pending.window) &&
            (pending.request.windowRef == null || running.windowReferences.find(pending.request.windowRef, now)?.window == pending.window) &&
            (pending.reference == null || running.references.retains(pending.reference, now))
    }

    private fun share(running: Session, inspection: CrossAppInspection): CrossAppSnapshot {
        val refs = running.references
        val snapshot = refs.share(inspection, SystemClock.elapsedRealtime())
        main.postDelayed({ refs.expire(SystemClock.elapsedRealtime()) }, refs, CrossAppReferences.lifetimeMillis)
        return snapshot
    }

    private fun clearReferences(running: Session) {
        main.removeCallbacksAndMessages(running.references)
        running.references.clear()
    }

    private fun clearWindowReferences(running: Session) {
        main.removeCallbacksAndMessages(running.windowReferences)
        running.windowReferences.clear()
    }

    private fun complete(running: Session, pending: Pending, receipt: CrossAppReceipt) {
        if (!owns(running, pending)) return
        clearRequest(running, pending)
        sendReceipt(running, pending.request, receipt)
    }

    private fun sendReceipt(running: Session, request: CrossAppRequest, receipt: CrossAppReceipt) {
        runCatching { running.start.transport.finish(request.id, receipt) }
            .onFailure { if (session === running) endServiceFailure(CrossAppStatus.DISCONNECTED) }
    }

    private fun clearRequest(running: Session, pending: Pending) {
        pending.live.set(false)
        pending.observation?.close()
        running.request = null
        main.removeCallbacksAndMessages(pending)
    }

    private fun screenCloseReason() = if (!crossAppScreenOpen())
        CrossAppClose.SCREEN_OFF else CrossAppClose.END_SESSION

    private fun serviceFailureReason(start: Start): CrossAppClose {
        // An App Control failure can retire its own scope while leaving the
        // exact independently authorized Bridge pairing available.
        val bridge = BridgeAvailabilityService.currentSession()
        return if (start.recoveryAdmitted != null ||
            (bridge != null && bridge.appControl === start.transport && bridge.backgroundActive())) {
            CrossAppClose.SERVICE_LOST
        } else CrossAppClose.END_SESSION
    }

    private fun endServiceFailure(status: CrossAppStatus) {
        val running = session ?: return
        end(status, serviceFailureReason(running.start))
    }

    private fun end(status: CrossAppStatus, reason: CrossAppClose = CrossAppClose.END_SESSION) {
        val running = session ?: return
        session = null
        running.request?.let { clearRequest(running, it) }
        clearReferences(running)
        clearWindowReferences(running)
        running.accessibility.windowChanged = null
        running.accessibility.contentChanged = null
        running.accessibility.disconnected = null
        running.accessibility.watchSession(false)
        if (listening) { listening = false; runCatching { unregisterReceiver(systemChanges) } }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (owner === this) { owner = null; publish(status) }
        runCatching { running.start.transport.close(reason) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (BridgeAvailabilityService.currentSession()?.backgroundActive() != true) end(CrossAppStatus.INACTIVE)
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() { end(CrossAppStatus.INACTIVE, CrossAppClose.SERVICE_LOST); super.onDestroy() }

    private fun makeNotification(start: Start): Notification {
        val manager = getSystemService(NotificationManager::class.java)!!
        manager.createNotificationChannel(NotificationChannel(channelId, getString(R.string.rc_cross_app_channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, Intent(this, CrossAppSessionService::class.java).apply {
            action = stopAction
            data = start.uri()
        }, PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, PhoneActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }, PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, channelId)
            .setSmallIcon(R.drawable.rc_session_controls)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.rc_cross_app_notification_active))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.rc_session_controls), getString(R.string.rc_home_stop), stop).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    internal companion object {
        private const val channelId = "rc_cross_app_control"
        private const val notificationId = 23813
        private const val requestMillis = 120_000L
        private const val startAction = "app.smallthingz.control.crossapp.START"
        private const val stopAction = "app.smallthingz.control.crossapp.STOP"
        private var staged: Start? = null
        private var owner: CrossAppSessionService? = null
        private val observers = mutableSetOf<(CrossAppStatus) -> Unit>()
        var status = CrossAppStatus.INACTIVE
            private set
        val ownsSession: Boolean get() = staged != null || owner != null

        internal fun ownsConnectedTransport(transport: CrossAppTransport): Boolean =
            owner?.session?.let { it.connected && it.start.transport === transport } == true

        fun setupStatus(context: Context): CrossAppStatus? = when {
            CrossAppAccessibilityService.connected == null -> CrossAppStatus.ACCESSIBILITY_REQUIRED
            !notificationsAvailable(context) -> CrossAppStatus.NOTIFICATIONS_REQUIRED
            else -> null
        }

        fun permittedBindingPending(context: Context): Boolean =
            CrossAppAccessibilityService.connected == null && context.crossAppPermissionGranted() == true &&
                notificationsAvailable(context)

        fun startFromVisibleRc(
            activity: Activity, consent: CrossAppConsent, transport: CrossAppTransport, stopId: UUID,
        ): Boolean {
            val failure = when {
                ownsSession -> status
                activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus() || !activity.crossAppScreenOpen() ->
                    CrossAppStatus.START_FAILED
                else -> setupStatus(activity)
            }
            if (failure != null) {
                runCatching { transport.close() }
                if (!ownsSession) publish(failure)
                return false
            }
            return stage(activity, consent, transport, stopId)
        }

        /** Only an existing promoted owner may restore its previously admitted UI scope. */
        fun restoreFromBackground(
            service: BridgeAvailabilityService, transport: CrossAppTransport, stopId: UUID,
            admitted: () -> Boolean,
        ): Boolean {
            if (!admitted() || ownsSession || !service.crossAppScreenOpen() ||
                service.crossAppPermissionGranted() != true || setupStatus(service) != null) return false
            return stage(service, CrossAppConsent.SESSION, transport, stopId, admitted)
        }

        private fun stage(context: Context, consent: CrossAppConsent, transport: CrossAppTransport, stopId: UUID,
            recoveryAdmitted: (() -> Boolean)? = null): Boolean {
            val start = Start(consent, transport, stopId.toString(), recoveryAdmitted)
            staged = start
            publish(CrossAppStatus.STARTING)
            if (start.cancelled) {
                staged = null
                publish(CrossAppStatus.INACTIVE)
                return false
            }
            return runCatching {
                checkNotNull(context.startForegroundService(Intent(context, CrossAppSessionService::class.java).apply {
                    action = startAction
                    data = start.uri()
                }))
            }.isSuccess.also { accepted ->
                if (!accepted && staged === start) {
                    staged = null
                    if (!start.cancelled) runCatching {
                        transport.close(if (recoveryAdmitted != null) CrossAppClose.SERVICE_LOST else CrossAppClose.END_SESSION)
                    }
                    publish(if (start.cancelled) CrossAppStatus.INACTIVE else CrossAppStatus.START_FAILED)
                }
            }
        }

        fun stop() {
            val start = staged
            if (start != null && !start.cancelled) {
                start.cancelled = true
                runCatching { start.transport.close() }
                publish(CrossAppStatus.STOPPING)
            }
            owner?.end(CrossAppStatus.INACTIVE)
        }

        fun suspend() {
            val start = staged
            if (start != null && !start.cancelled) {
                start.cancelled = true
                runCatching { start.transport.close(CrossAppClose.SCREEN_OFF) }
                publish(CrossAppStatus.STOPPING)
            }
            owner?.end(CrossAppStatus.INACTIVE, CrossAppClose.SCREEN_OFF)
        }

        fun observe(change: (CrossAppStatus) -> Unit): AutoCloseable {
            observers.add(change)
            change(status)
            return AutoCloseable { observers.remove(change) }
        }

        private fun publish(next: CrossAppStatus) {
            if (status == next) return
            status = next
            observers.toList().forEach { it(next) }
        }

        private fun notificationsAvailable(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)?.let {
            it.areNotificationsEnabled() && it.getNotificationChannel(channelId)?.importance != NotificationManager.IMPORTANCE_NONE
        } == true

    }
}
