package app.smallthingz.injector

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.*
import java.util.concurrent.CompletableFuture

/** A visible owner for one hook session. OS sticky restart reviews durable intent before recovery. */
class PluginSessionService : Service() {
    private var ownedNonce: String? = null
    private var wake: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val checkVisibility = object : Runnable {
        override fun run() {
            val current = ticket?.takeIf { it.id == ownedNonce } ?: return
            if (!notificationsVisible(this@PluginSessionService) || wake?.isHeld != true) current.stop(false)
            else handler.postDelayed(this, 1000)
        }
    }
    override fun onCreate() { super.onCreate(); attached = this }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (PluginRecoveryCoordinator.stop(this, intent)) {
            if (ticket == null && !PluginRecoveryCoordinator.recovering(this)) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return if (ticket != null || PluginRecoveryCoordinator.recovering(this)) START_STICKY else START_NOT_STICKY
        }
        if (intent == null) {
            if (ticket == null) PluginRecoveryCoordinator.begin(this) {
                if (ticket == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            }
            return if (ticket != null || PluginRecoveryCoordinator.recovering(this)) START_STICKY else START_NOT_STICKY
        }
        if (intent.action == STOP) PluginRecovery.forgetOwner(this, intent.getStringExtra("session"))
        val current = ticket
        if (current == null) {
            if (PluginRecoveryCoordinator.recovering(this)) return START_STICKY
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent.getStringExtra("session") != current.id) return if (ownedNonce == current.id || PluginRecoveryCoordinator.recovering(this)) START_STICKY else START_NOT_STICKY
        if (intent.action == STOP) {
            current.stop(false)
            return if (PluginRecoveryCoordinator.recovering(this)) START_STICKY else START_NOT_STICKY
        }
        if (intent.action != START) return if (ownedNonce == current.id || PluginRecoveryCoordinator.recovering(this)) START_STICKY else START_NOT_STICKY
        try {
            checkReady(this)
            ownedNonce = current.id
            val stop = Intent(this, PluginSessionService::class.java).setAction(STOP)
                .setData(Uri.parse("injector-session:stop/" + current.id)).putExtra("session", current.id)
            val pending = PendingIntent.getService(this, 0, stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle(current.label)
                .setContentText("Foreground session").setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .addAction(Notification.Action.Builder(null, "Stop", pending).build()).build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION, notification)
            if (wake == null) wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Injector:plugin-session").apply {
                    setReferenceCounted(false); acquire()
                }
            current.started.complete(Unit)
            handler.removeCallbacks(checkVisibility)
            handler.post(checkVisibility)
        } catch (error: Exception) {
            current.started.completeExceptionally(error)
            current.stop(false)
            release(this, current.id)
        }
        return if (PluginRecoveryCoordinator.recovering(this) ||
            ticket === current && ownedNonce == current.id && !current.started.isCompletedExceptionally)
            START_STICKY else START_NOT_STICKY
    }
    // Closing the UI task is not the notification's explicit Stop action. Keep the visible
    // foreground owner alive; actual service destruction still reports loss below.
    override fun onTaskRemoved(rootIntent: Intent?) = Unit
    override fun onDestroy() {
        PluginRecoveryCoordinator.detached(this)
        handler.removeCallbacksAndMessages(null)
        if (attached === this) {
            attached = null
            ticket?.takeIf { it.id == ownedNonce }?.stop?.invoke(true)
        }
        if (wake?.isHeld == true) wake?.release()
        wake = null
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null

    companion object {
        private const val START = "app.smallthingz.injector.session.START"
        private const val STOP = "app.smallthingz.injector.session.STOP"
        private const val CHANNEL = "plugin-session"
        private const val NOTIFICATION = 0x535345
        private val main = Handler(Looper.getMainLooper())
        private class Ticket(val id: String, val label: String, val stop: (Boolean) -> Unit,
                             val started: CompletableFuture<Unit> = CompletableFuture())
        private var ticket: Ticket? = null
        private var attached: PluginSessionService? = null

        internal fun acquire(context: Context, id: String, label: String, stop: (Boolean) -> Unit): CompletableFuture<Unit> {
            val result = CompletableFuture<Unit>()
            main.post {
                try {
                    check(ticket == null) { "Another foreground hook session is active." }
                    checkReady(context)
                    val next = Ticket(id, label, stop, result)
                    ticket = next
                    try {
                        context.startForegroundService(Intent(context, PluginSessionService::class.java)
                            .setAction(START).putExtra("session", id))
                    } catch (error: Exception) { ticket = null; throw error }
                    main.postDelayed({
                        if (ticket === next && !result.isDone) {
                            result.completeExceptionally(IllegalStateException("Foreground session service did not start."))
                            next.stop(false)
                            release(context, id)
                        }
                    }, 15_000)
                } catch (error: Exception) { result.completeExceptionally(error) }
            }
            return result
        }
        internal fun release(context: Context, id: String) {
            main.post {
                val current = ticket
                if (current?.id != id) return@post
                ticket = null
                if (!current.started.isDone) current.started.completeExceptionally(IllegalStateException("Session start cancelled."))
                attached?.apply {
                    handler.removeCallbacks(checkVisibility)
                    if (wake?.isHeld == true) wake?.release()
                    wake = null
                    ownedNonce = null
                    if (PluginRecoveryCoordinator.restoreForeground(this)) {
                        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
                    } else {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        private fun checkReady(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Plugin sessions", NotificationManager.IMPORTANCE_LOW))
            check(notificationsVisible(context)) { "Allow Plugin sessions notifications first." }
        }
        private fun notificationsVisible(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }
}
