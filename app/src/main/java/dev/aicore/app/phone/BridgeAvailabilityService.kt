package dev.aicore.app.phone

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.aicore.app.R
import java.util.concurrent.Executors

/** Keeps the authenticated listener available under an opt-in foreground service. */
class BridgeAvailabilityService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var admission: BackgroundControllerAdmission? = null
    private var promotedProfile: String? = null
    private var ownedSession: PhoneSession? = null
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            disable(this)
            return START_NOT_STICKY
        }
        val id = profileId(this)
        val allowed = keepSessionsInBackground(this) && canNotify(this)
        if (allowed && id == promotedProfile && id != null && runningService === this && admission != null) {
            adoptSession(id)
            return START_STICKY
        }
        detachSession()
        admission = null
        main.removeCallbacksAndMessages(null)
        if (id == null || !allowed) {
            abandonStagedSession(id)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.rc_background_title),
            NotificationManager.IMPORTANCE_LOW))
        val opening = notification(R.string.rc_background_starting)
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, opening, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION, opening)
        } catch (_: IllegalStateException) {
            abandonStagedSession(id)
            stopSelf(startId)
            return START_NOT_STICKY
        } catch (_: SecurityException) {
            abandonStagedSession(id)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        promotedProfile = id
        runningService = this
        adoptSession(id)
        PhoneTunnel.initialize(this)
        val request = BackgroundControllerAdmission(id)
        admission = request
        fun current() = request.current(admission, profileId(this))
        worker.execute {
            val store = RememberedControllerStore(applicationContext)
            val credential = (store.loadForBackground(request, ::current) as? RememberedControllerRead.Ready)?.value
            main.post {
                if (!current()) return@post
                if (credential == null) {
                    worker.execute { if (current()) runCatching { LocalPhoneBridge.shared.suspendAvailability(this) } }
                    updateNotification(R.string.rc_background_failed)
                } else checkListener(credential.bearer, ::current)
            }
        }
        return START_STICKY
    }

    private fun checkListener(bearer: String, current: () -> Boolean, lastReady: Boolean? = null,
        retryDelay: Long = 1_000L) {
        if (!current()) return
        worker.execute {
            val ready = try {
                checkBackgroundListener(
                    attempt = { LocalPhoneBridge.shared.keepAvailable(this, bearer, current) },
                    release = { if (current()) LocalPhoneBridge.shared.suspendAvailability(this) },
                )
            } catch (_: LinkageError) {
                main.post { if (current()) updateNotification(R.string.rc_background_failed) }
                return@execute
            }
            main.post {
                if (!current()) return@post
                if (ready != lastReady) updateNotification(if (ready) R.string.rc_background_ready else R.string.rc_background_retrying)
                val nextCheck = if (ready) 60_000L else retryDelay
                val nextRetry = if (ready) 1_000L else (retryDelay * 2).coerceAtMost(30_000L)
                main.postDelayed({ checkListener(bearer, current, ready, nextRetry) }, nextCheck)
            }
        }
    }

    private fun updateNotification(message: Int) {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            notifications.notify(NOTIFICATION, notification(message))
        }
    }

    private fun notification(message: Int): Notification {
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = Intent(this, PhoneActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val stop = Intent(this, BridgeAvailabilityService::class.java).setAction(STOP)
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.rc_background_title)).setContentText(getString(message))
            .setSmallIcon(R.drawable.rc_session_controls).setOnlyAlertOnce(true).setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, immutable))
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.rc_close), getString(R.string.rc_background_disable),
                PendingIntent.getService(this, 1, stop, immutable)).build())
            .build()
    }

    private fun detachSession() {
        promotedProfile = null
        if (runningService === this) runningService = null
        val session = ownedSession ?: return
        ownedSession = null
        if (stagedSession == null && sessionProfileId == session.backgroundProfile) sessionProfileId = null
        session.serviceEnded(this)
    }

    private fun adoptSession(profile: String) {
        val session = stagedSession?.takeIf { it.backgroundProfile == profile } ?: return
        if (ownedSession?.active == true || !session.transferTo(this)) return
        stagedSession = null
        ownedSession = session
    }

    private fun abandonStagedSession(profile: String?) {
        val session = stagedSession?.takeIf { it.backgroundProfile == profile } ?: return
        stagedSession = null
        if (sessionProfileId == profile) sessionProfileId = null
        session.backgroundProfile = null
    }

    override fun onDestroy() {
        detachSession()
        admission = null
        main.removeCallbacksAndMessages(null)
        worker.execute { runCatching { LocalPhoneBridge.shared.suspendAvailability(this) } }
        worker.shutdown()
        super.onDestroy()
    }

    internal companion object {
        private const val CHANNEL = "rc.background"
        private const val NOTIFICATION = 7320
        private const val STOP = "app.smallthingz.control.action.DISABLE_BACKGROUND"
        internal const val PROFILE = "profile"
        private const val KEEP_SESSIONS = "keepSessions"
        private const val NOTIFICATION_PERMISSION_ASKED = "notificationPermissionAsked"
        private var runningService: BridgeAvailabilityService? = null
        @Volatile private var sessionProfileId: String? = null
        private var stagedSession: PhoneSession? = null

        fun currentSession(): PhoneSession? = runningService?.ownedSession?.takeIf { it.active }

        /** Used on the main thread, after Android has accepted the foreground promotion. */
        fun isRunning(context: Context, profile: String): Boolean =
            runningService?.promotedProfile == profile && profileId(context) == profile && canNotify(context)

        fun canNotify(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)?.let {
            it.areNotificationsEnabled() && it.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        } == true
        fun preferences(context: Context) = deviceStorage(context).getSharedPreferences("control.background", Context.MODE_PRIVATE)
        fun profileId(context: Context): String? = sessionProfileId ?: preferences(context).getString(PROFILE, null)
        fun keepSessionsInBackground(context: Context) = preferences(context).getBoolean(KEEP_SESSIONS, true)
        fun setKeepSessionsInBackground(context: Context, enabled: Boolean) {
            preferences(context).edit().putBoolean(KEEP_SESSIONS, enabled).apply()
        }

        fun takeNotificationPermissionRequest(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ||
                !keepSessionsInBackground(context)) return false
            val prefs = preferences(context)
            if (prefs.getBoolean(NOTIFICATION_PERMISSION_ASKED, false)) return false
            prefs.edit().putBoolean(NOTIFICATION_PERMISSION_ASKED, true).apply()
            return true
        }

        fun beginSession(context: Context, profile: RememberedControllerProfile, session: PhoneSession): Boolean {
            require(profile.kind == RememberedControllerKind.ON_DEVICE_MCP)
            if (!keepSessionsInBackground(context) || !canNotify(context)) return false
            check(stagedSession == null && currentSession() == null)
            session.backgroundProfile = profile.id
            sessionProfileId = profile.id
            stagedSession = session
            if (resume(context)) return true
            stagedSession = null
            sessionProfileId = null
            session.backgroundProfile = null
            return false
        }

        fun endSession(context: Context, profile: String, session: PhoneSession) {
            if (profileId(context) == profile && (stagedSession === session || runningService?.ownedSession === session)) {
                disable(context)
            }
        }

        fun resume(context: Context): Boolean {
            if (profileId(context) == null || !keepSessionsInBackground(context) || !canNotify(context)) return false
            return runCatching { context.startForegroundService(Intent(context, BridgeAvailabilityService::class.java)) }.isSuccess
        }

        fun disable(context: Context) {
            val pending = stagedSession
            val service = runningService
            val owned = service?.ownedSession
            stagedSession = null
            sessionProfileId = null
            service?.admission = null
            service?.ownedSession = null
            preferences(context).edit().remove(PROFILE).apply()
            pending?.stop("")
            owned?.stop("")
            context.stopService(Intent(context, BridgeAvailabilityService::class.java))
        }
    }
}

class BridgeRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            BridgeAvailabilityService.resume(context)
        }
    }
}
