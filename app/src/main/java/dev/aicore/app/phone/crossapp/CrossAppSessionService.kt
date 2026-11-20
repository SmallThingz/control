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
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneActivity
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Owns only a locally started cross-app session. The existing Activity keeps its ordinary mode. */
class CrossAppSessionService : Service() {
    private class Start(val selection: CrossAppSelection, val consent: CrossAppConsent, val transport: CrossAppTransport) {
        val nonce = UUID.randomUUID().toString()
        var cancelled = false
        fun uri(): Uri = Uri.parse("rc://cross-app/$nonce")
    }

    private class Session(val start: Start, val accessibility: CrossAppAccessibilityService) {
        val panel = CrossAppReviewPanel(accessibility)
        val references = CrossAppReferences()
        var connected = false
        var window: CrossAppWindow? = null
        var generation = 0L
        var windowCheckPending = false
        var windowCheckAgain = false
        var request: Pending? = null
    }

    private enum class Stage { PREPARING, REVIEW, RETURNING_FOCUS, CLAIMING, DISPATCHING }

    private class Pending(
        val request: CrossAppRequest,
        val window: CrossAppWindow,
        val generation: Long,
        val reference: CrossAppReference?,
        val expiresAt: Long,
    ) {
        val live = AtomicBoolean(true)
        var inspection: CrossAppInspection? = null
        var allowReceived = false
        var reviewWindowId: Int? = null
        var reviewFocusAtUptime = Long.MIN_VALUE
        var returnFocusBy = 0L
        var focusRestoredAtUptime = Long.MIN_VALUE
        var stage = Stage.PREPARING
        val ownsReviewFocus: Boolean get() = stage == Stage.REVIEW || stage == Stage.RETURNING_FOCUS
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var listening = false
    private val systemChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when {
                intent.action == Intent.ACTION_SCREEN_OFF -> end(CrossAppStatus.INACTIVE)
                !notificationsAvailable(context) -> end(CrossAppStatus.NOTIFICATIONS_REQUIRED)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nonce = intent?.data?.lastPathSegment
        if (intent?.action == stopAction) {
            if (session?.start?.nonce == nonce && session != null) end(CrossAppStatus.INACTIVE)
            else if (session == null && staged == null) stopSelf(startId)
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
            start.cancelled || !crossAppScreenOpen() -> CrossAppStatus.INACTIVE
            !promoted -> CrossAppStatus.START_FAILED
            !notificationsAvailable(this) -> CrossAppStatus.NOTIFICATIONS_REQUIRED
            accessibility == null -> CrossAppStatus.ACCESSIBILITY_REQUIRED
            else -> null
        }
        if (failure != null) {
            if (!start.cancelled) runCatching { start.transport.close() }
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
            running.accessibility.disconnected = { end(CrossAppStatus.ACCESSIBILITY_REQUIRED) }
            running.accessibility.windowChanged = { focusChanged, windowPackage, eventUptime ->
                val foreignWindow = windowPackage != null && windowPackage != packageName && windowPackage != running.start.selection.packageName
                val pending = running.request
                val foreignFocus = pending != null && pending.stage == Stage.RETURNING_FOCUS && focusChanged != null &&
                    eventUptime > pending.reviewFocusAtUptime && focusChanged != pending.window.id && focusChanged != pending.reviewWindowId
                val focusChangedSinceReview = focusChanged != null && focusChanged == running.window?.id &&
                    pending?.ownsReviewFocus != true && eventUptime > (pending?.focusRestoredAtUptime ?: Long.MIN_VALUE)
                if (foreignWindow || foreignFocus || focusChangedSinceReview) invalidateScope(running)
                checkWindow(running)
            }
            running.accessibility.contentChanged = { windowId, eventPackage ->
                if (running.window?.let { it.id == windowId && it.packageName == eventPackage } == true) invalidateScope(running)
            }
            if (!running.accessibility.watchSession(true)) {
                end(CrossAppStatus.ACCESSIBILITY_REQUIRED)
                return START_NOT_STICKY
            }
            start.transport.start { event -> if (session === running) onTransportEvent(running, event) }
        } catch (_: RuntimeException) {
            end(CrossAppStatus.START_FAILED)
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
            CrossAppTransportEvent.Disconnected -> end(CrossAppStatus.DISCONNECTED)
        }
    }

    private fun checkWindow(running: Session) {
        if (session !== running || !running.connected) return
        if (running.windowCheckPending) { running.windowCheckAgain = true; return }
        running.windowCheckPending = true
        val review = running.request?.takeIf { it.ownsReviewFocus }
        val reviewStage = review?.stage
        running.accessibility.currentWindow(running.start.selection.packageName, review?.window) { observed ->
            if (session !== running) return@currentWindow
            running.windowCheckPending = false
            if (running.windowCheckAgain || running.request?.takeIf { it.ownsReviewFocus } !== review || review?.stage != reviewStage) {
                running.windowCheckAgain = false
                checkWindow(running)
                return@currentWindow
            }
            val returning = running.request?.takeIf { it.stage == Stage.RETURNING_FOCUS }
            if (returning != null && observed != null && observed.window == returning.window && observed.focusedWindowId == returning.reviewWindowId &&
                SystemClock.elapsedRealtime() < returning.returnFocusBy) {
                main.postDelayed({ if (owns(running, returning)) checkWindow(running) }, returning, focusRetryMillis)
            } else {
                updateWindow(running, observed?.window)
                if (returning != null && owns(running, returning)) {
                    if (observed?.inputFocused == true && SystemClock.elapsedRealtime() < returning.returnFocusBy && fresh(running, returning)) {
                        returning.focusRestoredAtUptime = observed.observedAtUptime
                        claim(running, returning)
                    } else complete(running, returning, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
                } else if (review != null && review.stage == Stage.REVIEW && review.allowReceived && owns(running, review)) {
                    if (observed?.inputFocused == false && fresh(running, review)) returnFocus(running, review, observed)
                    else complete(running, review, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
                }
            }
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
        clearReferences(running)
        val pending = running.request ?: return
        pending.live.set(false)
        if (pending.stage != Stage.DISPATCHING) complete(running, pending, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
    }

    private fun receive(running: Session, request: CrossAppRequest) {
        if (!running.connected || running.request != null) return
        if (!crossAppScreenOpen()) { end(CrossAppStatus.INACTIVE); return }
        if (!notificationsAvailable(this)) { end(CrossAppStatus.NOTIFICATIONS_REQUIRED); return }
        val now = SystemClock.elapsedRealtime()
        val window = running.window
        val selected = running.references.find(request, now)
        if (window == null || request.operation != CrossAppOperation.SNAPSHOT && selected?.window != window) {
            sendReceipt(running, request, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
            return
        }
        val pending = Pending(request, window, running.generation, selected, minOf(now + reviewMillis, selected?.expiresAt ?: Long.MAX_VALUE))
        running.request = pending
        main.postDelayed({
            if (owns(running, pending)) complete(running, pending, CrossAppReceipt(CrossAppOutcome.CANCELLED))
        }, pending, pending.expiresAt - now)
        running.accessibility.inspect(running.start.selection.packageName, {
            pending.live.get() && SystemClock.elapsedRealtime() < pending.expiresAt
        }) { inspection ->
            if (!owns(running, pending)) return@inspect
            if (!fresh(running, pending) || inspection == null || inspection.window != pending.window ||
                selected != null && selected.node !in inspection.nodes) {
                complete(running, pending, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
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
                    presentReview(running, pending, inspection)
                }
            }
        }
    }

    private fun presentReview(running: Session, pending: Pending, inspection: CrossAppInspection) {
        val target = pending.reference?.node
        val disclosure = if (target == null) snapshotDisclosure(inspection) else "${pending.request.operation.label}\n\n${target.label}"
        when (running.start.consent) {
            CrossAppConsent.ATTENDED -> {
                pending.stage = Stage.REVIEW
                val shown = running.panel.show(running.start.selection, disclosure,
                    allow = { approve(running, pending) },
                    deny = { if (owns(running, pending)) complete(running, pending, CrossAppReceipt(CrossAppOutcome.DENIED)) },
                    stop = { if (session === running) end(CrossAppStatus.INACTIVE) })
                if (!shown) complete(running, pending, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
            }
        }
    }

    private fun approve(running: Session, pending: Pending) {
        if (!owns(running, pending) || pending.stage != Stage.REVIEW || pending.allowReceived) return
        if (!fresh(running, pending)) {
            complete(running, pending, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
            return
        }
        pending.allowReceived = true
        checkWindow(running)
    }

    private fun returnFocus(running: Session, pending: Pending, reviewWindow: CrossAppWindowObservation) {
        pending.stage = Stage.RETURNING_FOCUS
        pending.reviewWindowId = reviewWindow.focusedWindowId
        pending.reviewFocusAtUptime = reviewWindow.observedAtUptime
        pending.returnFocusBy = minOf(pending.expiresAt, SystemClock.elapsedRealtime() + focusReturnMillis)
        running.panel.close()
        checkWindow(running)
    }

    private fun claim(running: Session, pending: Pending) {
        pending.stage = Stage.CLAIMING
        runCatching {
            running.start.transport.claim(pending.request.id) { claim -> dispatch(running, pending, claim) }
        }.onFailure { if (session === running) end(CrossAppStatus.DISCONNECTED) }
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
        if (!notificationsAvailable(this)) { end(CrossAppStatus.NOTIFICATIONS_REQUIRED); return }
        val inspection = checkNotNull(pending.inspection)
        val target = pending.reference?.node
        clearReferences(running)
        pending.stage = Stage.DISPATCHING
        main.removeCallbacksAndMessages(pending)
        main.postDelayed({
            if (owns(running, pending)) complete(running, pending,
                CrossAppReceipt(if (target == null) CrossAppOutcome.CANCELLED else CrossAppOutcome.UNKNOWN))
        }, pending, remaining)
        val active = { pending.live.get() && SystemClock.elapsedRealtime() < deadline }
        if (target == null) {
            running.accessibility.inspect(inspection.window.packageName, active) { fresh ->
                if (!owns(running, pending)) return@inspect
                val receipt = if (active() && fresh == inspection && running.window == inspection.window) {
                    CrossAppReceipt(CrossAppOutcome.COMPLETED, share(running, inspection))
                } else CrossAppReceipt(CrossAppOutcome.UNAVAILABLE)
                complete(running, pending, receipt)
            }
        } else {
            running.accessibility.act(inspection.window, target, pending.request.operation, active) { outcome ->
                if (owns(running, pending)) complete(running, pending, CrossAppReceipt(outcome ?: CrossAppOutcome.UNAVAILABLE))
            }
        }
    }

    private fun owns(running: Session, pending: Pending) = session === running && running.request === pending

    private fun fresh(running: Session, pending: Pending): Boolean {
        val now = SystemClock.elapsedRealtime()
        return owns(running, pending) && pending.live.get() && running.generation == pending.generation &&
            running.window == pending.window && now < pending.expiresAt &&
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

    private fun complete(running: Session, pending: Pending, receipt: CrossAppReceipt) {
        if (!owns(running, pending)) return
        clearRequest(running, pending)
        sendReceipt(running, pending.request, receipt)
    }

    private fun sendReceipt(running: Session, request: CrossAppRequest, receipt: CrossAppReceipt) {
        runCatching { running.start.transport.finish(request.id, receipt) }
            .onFailure { if (session === running) end(CrossAppStatus.DISCONNECTED) }
    }

    private fun clearRequest(running: Session, pending: Pending) {
        pending.live.set(false)
        running.request = null
        main.removeCallbacksAndMessages(pending)
        running.panel.close()
    }

    private fun end(status: CrossAppStatus) {
        val running = session ?: return
        session = null
        running.request?.let { clearRequest(running, it) }
        clearReferences(running)
        running.accessibility.windowChanged = null
        running.accessibility.contentChanged = null
        running.accessibility.disconnected = null
        running.accessibility.watchSession(false)
        if (listening) { listening = false; runCatching { unregisterReceiver(systemChanges) } }
        runCatching { running.start.transport.close() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (owner === this) { owner = null; publish(status) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) { end(CrossAppStatus.INACTIVE); super.onTaskRemoved(rootIntent) }
    override fun onDestroy() { end(CrossAppStatus.INACTIVE); super.onDestroy() }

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
            .setContentText("Review requests for ${start.selection.label}")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setContentIntent(open)
            .setDeleteIntent(stop)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.rc_session_controls), "Stop", stop).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    internal companion object {
        private const val channelId = "rc_cross_app_control"
        private const val notificationId = 23813
        private const val reviewMillis = 120_000L
        private const val focusReturnMillis = 1_500L
        private const val focusRetryMillis = 40L
        private const val startAction = "app.smallthingz.control.crossapp.START"
        private const val stopAction = "app.smallthingz.control.crossapp.STOP"
        private var staged: Start? = null
        private var owner: CrossAppSessionService? = null
        private val observers = mutableSetOf<(CrossAppStatus) -> Unit>()
        var status = CrossAppStatus.INACTIVE
            private set
        val ownsSession: Boolean get() = staged != null || owner != null
        val currentSelection: CrossAppSelection?
            get() = owner?.session?.start?.selection ?: staged?.takeUnless { it.cancelled }?.selection

        fun setupStatus(context: Context): CrossAppStatus? = when {
            CrossAppAccessibilityService.connected == null -> CrossAppStatus.ACCESSIBILITY_REQUIRED
            !notificationsAvailable(context) -> CrossAppStatus.NOTIFICATIONS_REQUIRED
            else -> null
        }

        fun startFromVisibleRc(
            activity: Activity, selection: CrossAppSelection, consent: CrossAppConsent, transport: CrossAppTransport,
        ): Boolean {
            val failure = when {
                ownsSession -> status
                activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus() || !activity.crossAppScreenOpen() ->
                    CrossAppStatus.START_FAILED
                selection.packageName.isBlank() || selection.packageName == activity.packageName -> CrossAppStatus.START_FAILED
                else -> setupStatus(activity)
            }
            if (failure != null) {
                runCatching { transport.close() }
                if (!ownsSession) publish(failure)
                return false
            }
            val start = Start(selection, consent, transport)
            staged = start
            publish(CrossAppStatus.STARTING)
            if (start.cancelled) {
                staged = null
                publish(CrossAppStatus.INACTIVE)
                return false
            }
            return runCatching {
                activity.startForegroundService(Intent(activity, CrossAppSessionService::class.java).apply {
                    action = startAction
                    data = start.uri()
                })
            }.isSuccess.also { accepted ->
                if (!accepted && staged === start) {
                    staged = null
                    if (!start.cancelled) runCatching { transport.close() }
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

        private fun snapshotDisclosure(inspection: CrossAppInspection): String = if (inspection.nodes.isEmpty()) {
            "Share that this window exposes no supported controls?"
        } else inspection.nodes.joinToString(prefix = "Share these controls with the paired controller?\n\n", separator = "\n") { node ->
            "• ${node.label} · ${node.actions.joinToString { it.label }}"
        }
    }
}
