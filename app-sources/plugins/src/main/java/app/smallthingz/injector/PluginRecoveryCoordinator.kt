package app.smallthingz.injector

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/** Authority exists only while an OS-admitted service is visibly recovering persisted owners. */
internal class RecoveryForeground private constructor() {
    private val open = AtomicBoolean(true)
    val active: Boolean get() = open.get()
    // Publication and revocation share the durable-intent monitor, never Runtime.lock.
    fun close() = synchronized(PluginRecovery) { open.set(false); successors.clear() }
    private data class Successor(val generation: String, val owner: String, val request: String, val stop: () -> Unit)
    private val successors = mutableMapOf<String, Successor>()

    internal fun published(previous: DesiredSession, owner: String, request: String, stop: () -> Unit) {
        check(Thread.holdsLock(PluginRecovery) && active)
        successors[previous.owner] = Successor(previous.generation, owner, request, stop)
    }

    internal fun revoke(context: Context, owners: List<String>) {
        synchronized(PluginRecovery) {
            open.set(false)
            val cancel = owners.mapNotNull { owner ->
                PluginRecovery.forgetOwner(context, owner)
                successors[owner]?.takeIf {
                    val saved = PluginRecovery.get(context, it.generation)
                    saved != null && saved.owner == it.owner && saved.request == it.request
                }?.also { PluginRecovery.forgetOwner(context, it.owner) }?.stop
            }.also { successors.clear() }
            // Fence reuse before releasing ownership. These exact-owner callbacks must only
            // set stop flags or post to main: never wait for restoration or acquire Runtime.lock.
            cancel.forEach { it() }
        }
    }

    companion object {
        // Only the coordinator calls this, after startForeground succeeds.
        internal fun admitted() = RecoveryForeground()
    }
}

/** No alarms, repeating work, or arbitrary request payloads. The OS supplies each entry point. */
object PluginRecoveryCoordinator {
    private const val CHANNEL = "plugin-recovery"
    private const val STOP = "app.smallthingz.injector.recovery.STOP"
    private val main = Handler(Looper.getMainLooper())
    private val hosts = mutableMapOf<Service, RecoveryForeground>()
    private val stops = mutableMapOf<Service, Pair<String, Runnable>>()
    private val notifications = mutableMapOf<Service, Pair<Int, Notification>>()

    private fun show(service: Service, id: Int, notification: Notification) {
        val manager = service.getSystemService(NotificationManager::class.java)
        check(Build.VERSION.SDK_INT < 33 || service.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        check(manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.let { it.importance != NotificationManager.IMPORTANCE_NONE } == true)
        if (Build.VERSION.SDK_INT >= 34)
            service.startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else service.startForeground(id, notification)
    }

    /** A session ticket may temporarily replace this service's foreground notification. */
    @JvmStatic fun restoreForeground(service: Service): Boolean {
        if (!recovering(service)) return false
        return try {
            val (id, notification) = checkNotNull(notifications[service])
            show(service, id, notification)
            true
        } catch (failure: Exception) {
            Log.w("InjectorRecovery", "Recovery notification unavailable", failure)
            stops[service]?.second?.run()
            false
        }
    }

    internal fun exits(context: Context): List<RecoveryExit> = if (Build.VERSION.SDK_INT >= 30) {
        context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 32)
            .filter { it.processName == context.packageName }
            .map { RecoveryExit(it.reason, it.timestamp) }
    } else emptyList()

    /** A desired owner is persisted Enable intent even when its live enabled projection was lost. */
    private fun eligibleSessions(context: Context): List<DesiredSession> {
        val history = exits(context)
        val boot = PluginJobService.bootCount(context)
        val now = android.os.SystemClock.elapsedRealtime()
        return PluginStore(context).list().filter { it.manifest.runtime == "native" || it.manifest.session != null }
            .mapNotNull { PluginRecovery.get(context, it.installationId) }
            .filter { recoveryHostNeeded(listOf(it), PluginRecovery.processId, boot, now, Build.VERSION.SDK_INT, history) }
    }

    internal fun hasDesiredSessions(context: Context): Boolean = eligibleSessions(context).isNotEmpty()

    @JvmStatic fun begin(service: Service, finished: Runnable) {
        if (hosts.containsKey(service)) return
        try {
            val desired = eligibleSessions(service)
            if (desired.isEmpty()) { finished.run(); return }
            val owners = desired.map { it.owner }
            val token = java.util.UUID.randomUUID().toString()
            val stop = Intent(service, service.javaClass).setAction(STOP)
                .setData(Uri.parse("injector-recovery:stop/$token")).putExtra("token", token)
                .putStringArrayListExtra("owners", ArrayList(owners))
            val stopPending = PendingIntent.getService(service, 0, stop,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notificationId = 0x524543 xor service.javaClass.name.hashCode()
            val manager = service.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Plugin recovery", NotificationManager.IMPORTANCE_LOW))
            check(Build.VERSION.SDK_INT < 33 || service.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
            check(manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.let { it.importance != NotificationManager.IMPORTANCE_NONE } == true)
            // Opening the app is informational. Recovery never manufactures a user Stop or Enable.
            val open = PendingIntent.getActivity(service, 0, Intent(service, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(service, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("Recovering plugin sessions")
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "Stop", stopPending).build()).build()
            show(service, notificationId, notification)
            notifications[service] = notificationId to notification
            val host = RecoveryForeground.admitted()
            hosts[service] = host
            val finish = Runnable {
                if (hosts[service] === host) {
                    hosts.remove(service)
                    stops.remove(service)
                    notifications.remove(service)
                    host.close()
                    // A recovered owner has already installed its own notification by this point.
                    manager.cancel(notificationId)
                    finished.run()
                }
            }
            // Bound the bootstrap even if root or a receipt callback never settles. Closing the
            // authority fences later dispatch; uncertain operations keep their original receipts.
            stops[service] = token to finish
            main.postDelayed(finish, 60_000)
            DeviceTweaks.worker.execute {
                try {
                    PluginRuntime(service).recoverDesired(host, exits(service)).whenComplete { _, failure ->
                        if (failure != null) Log.w("InjectorRecovery", "Recovery incomplete", failure)
                        main.post { main.removeCallbacks(finish); finish.run() }
                    }
                } catch (failure: Exception) {
                    Log.w("InjectorRecovery", "Recovery unavailable", failure)
                    main.post { main.removeCallbacks(finish); finish.run() }
                }
            }
        } catch (failure: Exception) {
            Log.w("InjectorRecovery", "Foreground recovery unavailable", failure)
            detached(service)
            finished.run()
        }
    }

    /** Stop payloads can only revoke captured owners; they never carry start authority. */
    @JvmStatic fun stop(service: Service, intent: Intent?): Boolean {
        if (intent?.action != STOP) return false
        val owners = intent.getStringArrayListExtra("owners").orEmpty()
        val current = stops[service]?.takeIf { it.first == intent.getStringExtra("token") }
        if (current != null) hosts[service]?.revoke(service, owners)
        else owners.forEach { PluginRecovery.forgetOwner(service, it) }
        current?.second?.let {
            main.removeCallbacks(it)
            it.run()
        }
        return true
    }

    @JvmStatic fun recovering(service: Service): Boolean = hosts[service]?.active == true

    @JvmStatic fun detached(service: Service) {
        hosts.remove(service)?.close()
        notifications.remove(service)?.first?.let { service.getSystemService(NotificationManager::class.java).cancel(it) }
        stops.remove(service)?.second?.let(main::removeCallbacks)
    }
}
