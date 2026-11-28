package dev.aicore.app.phone

import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentCallbacks
import android.content.res.Configuration
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.aicore.app.R
import org.json.JSONObject
import java.security.SecureRandom

/** User-facing requests are independent of command approval and never grant an Android permission. */
internal class AgentRequests private constructor(context: Context) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val notifications = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private val store = AgentRequestStore(SystemClock::elapsedRealtime, ::newId, ::finished)
    private val deadlines = mutableMapOf<String, Runnable>()
    private val notified = mutableSetOf<String>()
    private val observers = mutableMapOf<String, MutableSet<() -> Unit>>()
    private var overlay: AgentRequestOverlay? = null
    private val visibleDialogs = mutableMapOf<String, Int>()
    private val uiResources = AgentRequestUiResources.get(app as Application)
    private var monitorScheduled = false
    private val monitor = object : Runnable {
        override fun run() {
            monitorScheduled = false
            sweep()
            reconcileSettings()
            scheduleMonitor()
        }
    }

    private fun scheduleMonitor() {
        if (!monitorScheduled && store.pendingIds().isNotEmpty()) {
            monitorScheduled = true
            main.postDelayed(monitor, 1000L)
        }
    }

    private val configurationChanges = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            // This also reconciles the retained overlay against current configuration and mode.
            main.post { refreshLocalizedNotifications() }
        }
        override fun onLowMemory() = Unit
    }

    init {
        app.registerComponentCallbacks(configurationChanges)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL,
            app.getString(R.string.agent_requests_channel), NotificationManager.IMPORTANCE_DEFAULT))
        // Process death loses pending response capabilities; old notifications must not imply otherwise.
        notifications.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true }
            .forEach { notifications.cancel(it.tag, it.id) }
    }

    private val creationReceipts = AgentRequestCreationReceipts()

    fun execute(owner: String, sourceId: String, command: AgentRequestCommand): JSONObject {
        assertMain()
        sweep()
        reconcileSettings()
        fun error(code: String) = JSONObject().put("op", command.op).put("status", "error").put("error", code)
        if (!ownerActive(owner)) return error("disabled")
        return try {
            if (command is AgentRequestCommand.Show) {
                (store.creationReceipt(owner, sourceId, command.spec) ?:
                    creationReceipts.find(owner, sourceId, command.spec))?.let { return JSONObject(it) }
            }
            executeFresh(owner, sourceId, command).also {
                if (command is AgentRequestCommand.Show) {
                    if (!store.rememberCreationReceipt(owner, sourceId, it.toString())) {
                        creationReceipts.remember(owner, sourceId, command.spec, it.toString())
                    }
                }
            }
        } catch (_: IllegalArgumentException) {
            error("invalid_request")
        }
    }

    private fun executeFresh(owner: String, sourceId: String, command: AgentRequestCommand): JSONObject {
        fun error(code: String) = JSONObject().put("op", command.op).put("status", "error").put("error", code)
        return try {
            val item = when (command) {
                is AgentRequestCommand.Show -> {
                    val settings = AgentRequestSettings(app).snapshot()
                    if (!settings.enabled) return error("disabled")
                    val canOverlay = settings.overlayEnabled && AgentRequestSettings.overlayAvailable(app) &&
                        unlocked() && overlay == null
                    val canNotify = AgentRequestSettings.notificationsAvailable(app)
                    val delivery = if (command.spec.delivery == "overlay" && canOverlay) "overlay" else "notification"
                    if (delivery == "notification" && !canNotify) return error(
                        if (command.spec.delivery == "overlay") "overlay_denied" else "notification_denied")
                    var created = store.show(owner, sourceId, command.spec, delivery)
                    if (!deadlines.containsKey(created.id) && created.state == "pending") {
                        val expiry = Runnable { sweep() }
                        deadlines[created.id] = expiry
                        main.postDelayed(expiry, (created.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        val token = checkNotNull(store.responseToken(created.id))
                        if (delivery == "overlay") {
                            val shown = runCatching {
                                AgentRequestOverlay(app, created, token, ::respondFromOverlay,
                                    { draft(created.id, token) }, { saveDraft(created.id, token, it) }).also {
                                    // Own even a partially added window until removal is confirmed.
                                    overlay = it
                                    it.show()
                                }
                            }.getOrElse {
                                overlay?.let(::closeOverlay)
                                null
                            }
                            if (shown == null) {
                                if (!canNotify) {
                                    store.cancel(owner, created.id)
                                    finished(created.id)
                                    return error("overlay_denied")
                                }
                                created = store.delivery(owner, created.id, "notification")
                            }
                        }
                        // A notification keeps an overlay request recoverable after the overlay is hidden.
                        if (canNotify) {
                            try { notify(created, token) }
                            catch (_: SecurityException) {
                                if (created.delivery == "notification") {
                                    store.cancel(owner, created.id)
                                    finished(created.id)
                                    return error("notification_denied")
                                }
                            }
                        }
                    }
                    scheduleMonitor()
                    created
                }
                is AgentRequestCommand.Status -> store.get(owner, command.id)
                is AgentRequestCommand.Cancel -> store.cancel(owner, command.id).also { finished(it.id) }
            }
            item.result(command.op)
        } catch (failure: AgentRequestFailure) {
            error(failure.code)
        } catch (_: IllegalArgumentException) {
            error("invalid_request")
        }
    }

    fun forUi(id: String, token: String): AgentRequestSnapshot? {
        assertMain()
        sweep()
        val item = store.pending(id) ?: return null
        if (!ownerActive(item.owner) || !AgentRequestSettings(app).snapshot().enabled ||
            !unlocked() || store.responseToken(id) != token) return null
        return item
    }

    fun draft(id: String, token: String): AgentRequestAnswer = forUi(id, token)?.let {
        store.draft(it.owner, id, token)
    } ?: AgentRequestAnswer()

    fun saveDraft(id: String, token: String, answer: AgentRequestAnswer) {
        forUi(id, token)?.let { store.saveDraft(it.owner, id, token, answer) }
    }

    fun respondFromDialog(id: String, token: String, response: String, answer: AgentRequestAnswer? = null): AgentRequestCommit =
        resolve(id, token, response, AgentRequestResponseSurface.DIALOG, answer)

    private fun respondFromOverlay(id: String, token: String, response: String, answer: AgentRequestAnswer?): AgentRequestCommit =
        resolve(id, token, response, AgentRequestResponseSurface.OVERLAY, answer)

    fun dismissFromNotification(id: String, token: String) =
        resolve(id, token, "dismissed", AgentRequestResponseSurface.NOTIFICATION_DISMISS)

    private fun resolve(id: String, token: String, response: String, surface: AgentRequestResponseSurface,
        answer: AgentRequestAnswer? = null): AgentRequestCommit {
        assertMain()
        sweep()
        val item = store.pending(id) ?: return AgentRequestCommit.UNAVAILABLE
        val settings = AgentRequestSettings(app).snapshot()
        val allowed = agentRequestResponseAllowed(surface, settings.enabled, settings.overlayEnabled,
            AgentRequestSettings.overlayAvailable(app), overlay?.let { it.id == id && it.canRespond } == true,
            (visibleDialogs[id] ?: 0) > 0, unlocked())
        if (!ownerActive(item.owner) || store.responseToken(id) != token || !settings.enabled) {
            reconcileSettings()
            return AgentRequestCommit.UNAVAILABLE
        }
        // A hidden dialog can become visible again without changing the pending request.
        // Overlay permission/ownership rejection is terminal for that presentation, never a retry.
        if (!allowed) {
            if (surface == AgentRequestResponseSurface.DIALOG && unlocked()) return AgentRequestCommit.RETRYABLE
            reconcileSettings()
            return AgentRequestCommit.UNAVAILABLE
        }
        val committed = store.respond(item.owner, id, token, response, answer)
        if (committed) finished(id)
        return if (committed) AgentRequestCommit.COMMITTED
            else if (forUi(id, token) != null) AgentRequestCommit.RETRYABLE else AgentRequestCommit.UNAVAILABLE
    }

    fun visibleDialog(id: String, token: String): AutoCloseable? {
        assertMain()
        if (forUi(id, token) == null) return null
        visibleDialogs[id] = (visibleDialogs[id] ?: 0) + 1
        var closed = false
        return AutoCloseable {
            assertMain()
            if (!closed) {
                closed = true
                val remaining = (visibleDialogs[id] ?: 1) - 1
                if (remaining <= 0) visibleDialogs.remove(id) else visibleDialogs[id] = remaining
                reconcileSettings()
                uiResources.onWindowsChanged()
            }
        }
    }

    fun observe(id: String, changed: () -> Unit): AutoCloseable {
        assertMain()
        observers.getOrPut(id) { linkedSetOf() }.add(changed)
        return AutoCloseable {
            assertMain()
            observers[id]?.let { it.remove(changed); if (it.isEmpty()) observers.remove(id) }
        }
    }

    fun cancelOwner(owner: String) {
        assertMain()
        store.cancelOwner(owner).forEach(::finished)
    }

    private fun reconcileSettings() {
        assertMain()
        sweep()
        val settings = AgentRequestSettings(app).snapshot()
        if (!settings.enabled) {
            store.cancelAll().forEach(::finished)
            overlay?.let(::closeOverlay)
            return
        }
        val canNotify = AgentRequestSettings.notificationsAvailable(app)
        overlay?.let { current ->
            val item = store.pending(current.id)
            // pending() can expire the request and retire this owner synchronously.
            if (overlay === current) {
                val retain = item != null && ownerActive(item.owner) && current.isActive &&
                    current.matches(item, store.responseToken(item.id)) &&
                    agentRequestResponseAllowed(AgentRequestResponseSurface.OVERLAY, settings.enabled,
                        settings.overlayEnabled, AgentRequestSettings.overlayAvailable(app),
                        true, false, unlocked())
                if (retain) current.reconcileAppearance()
                if (!retain || !current.isActive) hideOverlay(current, canNotify)
            }
        }
        // Permission/channel revocation invalidates a notification route even if it was posted earlier.
        if (!canNotify) {
            store.pendingIds().forEach { id ->
                if (overlay?.let { it.id == id && it.isActive } != true && (visibleDialogs[id] ?: 0) == 0) {
                    store.pending(id)?.let { store.cancel(it.owner, id); finished(id) }
                }
            }
        }
    }

    private fun closeOverlay(current: AgentRequestOverlay) {
        current.close()
        // A failed removal is not absence. Keep a closed owner to prevent stacking new windows.
        if (current.windowReleased && overlay === current) {
            overlay = null
            uiResources.onWindowsChanged()
        }
    }

    private fun hideOverlay(current: AgentRequestOverlay, canNotify: Boolean) {
        closeOverlay(current)
        // Keep a real notification route, not merely permission to create one.
        store.pending(current.id)?.let { item ->
            val token = store.responseToken(item.id)
            val delivered = canNotify && (item.id in notified || token != null &&
                runCatching { notify(item, token) }.isSuccess)
            if (delivered || (visibleDialogs[item.id] ?: 0) > 0) {
                store.delivery(item.owner, item.id, "notification")
            } else {
                store.cancel(item.owner, item.id); finished(item.id)
            }
        }
    }

    private fun sweep() {
        store.expire()
        store.pendingIds().forEach { id ->
            val item = store.pending(id)
            if (item != null && !ownerActive(item.owner)) {
                store.cancel(item.owner, id)
                finished(id)
            }
        }
    }

    private fun finished(id: String) {
        deadlines.remove(id)?.let(main::removeCallbacks)
        notifications.cancel(TAG_PREFIX + id, 0)
        notified.remove(id)
        overlay?.takeIf { it.id == id }?.let(::closeOverlay)
        observers[id]?.toList()?.forEach { it() }
        if (store.pendingIds().isEmpty()) {
            main.removeCallbacks(monitor)
            monitorScheduled = false
        }
    }

    private fun refreshLocalizedNotifications() {
        assertMain()
        notifications.createNotificationChannel(NotificationChannel(CHANNEL,
            app.getString(R.string.agent_requests_channel), NotificationManager.IMPORTANCE_DEFAULT))
        sweep()
        reconcileSettings()
        if (!AgentRequestSettings.notificationsAvailable(app)) return
        // Reissue only existing live notifications. Keep agent-authored content and response tokens unchanged.
        notified.toList().forEach { id ->
            val item = store.pending(id) ?: return@forEach
            val token = store.responseToken(id) ?: return@forEach
            runCatching { notify(item, token) }
        }
    }

    private fun notify(item: AgentRequestSnapshot, token: String) {
        val open = Intent(app, AgentRequestActivity::class.java)
            .setData(Uri.parse("control-request:${item.id}"))
            .putExtra(EXTRA_ID, item.id).putExtra(EXTRA_TOKEN, token)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val dismiss = Intent(app, AgentRequestDismissReceiver::class.java)
            .setData(Uri.parse("control-request-dismiss:${item.id}"))
            .putExtra(EXTRA_ID, item.id).putExtra(EXTRA_TOKEN, token)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val notice = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.rc_notifications)
            .setContentTitle(app.getString(R.string.agent_requests_title))
            .setContentText(item.spec.title)
            .setStyle(Notification.BigTextStyle().bigText(item.spec.message))
            .setContentIntent(PendingIntent.getActivity(app, 0, open, flags))
            .setDeleteIntent(PendingIntent.getBroadcast(app, 0, dismiss, flags))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter((item.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(1))
            .setCategory(if (item.spec.kind == "approval") Notification.CATEGORY_REMINDER else Notification.CATEGORY_MESSAGE)
            .build()
        notifications.notify(TAG_PREFIX + item.id, 0, notice)
        notified.add(item.id)
    }

    private fun unlocked() = app.phoneUserUnlocked() &&
        app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun ownerActive(owner: String) = PhoneSession.current?.let {
        it.active && it.stopId.toString() == owner
    } == true

    companion object {
        const val CHANNEL = "control.agent-requests"
        const val EXTRA_ID = "request_id"
        const val EXTRA_TOKEN = "response_token"
        private const val TAG_PREFIX = "control.agent-request:"
        private var shared: AgentRequests? = null
        private val random = SecureRandom()
        private fun newId() = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        private fun assertMain() = check(Looper.myLooper() == Looper.getMainLooper())
        /** A service overlay can remain visible after the last Activity stops. Never create it here. */
        fun retainsUiWindow(): Boolean {
            assertMain()
            return shared?.let { requests ->
                requests.overlay?.windowReleased == false || requests.visibleDialogs.values.any { it > 0 }
            } == true
        }
        fun get(context: Context): AgentRequests {
            assertMain()
            return shared ?: AgentRequests(context).also { shared = it }
        }
        fun reconcile(context: Context) {
            Handler(Looper.getMainLooper()).post { shared?.reconcileSettings() }
        }
        fun revoke(owner: String) { shared?.cancelOwner(owner) }
        fun sessionChanged() { shared?.sweep() }
    }
}

class AgentRequestDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(AgentRequests.EXTRA_ID) ?: return
        val token = intent.getStringExtra(AgentRequests.EXTRA_TOKEN) ?: return
        AgentRequests.get(context).dismissFromNotification(id, token)
    }
}
