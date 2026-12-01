package dev.aicore.app.phone

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import dev.aicore.app.R
import java.util.UUID

/** Main-thread presenter for the current session's integration-consent offer. */
internal object IntegrationReviewNotifications {
    const val REVIEW_ACTION = "app.smallthingz.control.action.REVIEW_INTEGRATION"
    const val REVIEW_TICKET = "integration_review_ticket"
    private const val CHANNEL = "rc.integration_requests"
    private const val NOTIFICATION = 7321
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT

    private class Alert(
        val session: PhoneSession,
        val offer: PhoneIntegrationOffer,
        val ticket: String,
        val intent: PendingIntent,
        val notifications: NotificationManager,
    ) {
        var visible = true
            private set

        fun retireNotification() {
            if (!visible) return
            visible = false
            intent.cancel()
            notifications.cancel(NOTIFICATION)
        }
    }

    private var alert: Alert? = null

    private fun reviewIntent(context: Context) = Intent(context, PhoneActivity::class.java)
        .setAction(REVIEW_ACTION)
        .setData(Uri.parse("rc://integration-review"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun initialize(context: Context) {
        val notifications = context.getSystemService(NotificationManager::class.java) ?: return
        // SystemUI can outlive the process, including the activity capability.
        PendingIntent.getActivity(context, NOTIFICATION, reviewIntent(context), FLAGS or PendingIntent.FLAG_NO_CREATE)?.cancel()
        notifications.cancel(NOTIFICATION)
    }

    fun refresh(context: Context, session: PhoneSession) {
        if (PhoneSession.current !== session && alert?.session !== session) return
        val offer = session.integrationOffer?.takeIf(session::integrationReviewAvailable)
        val notifications = context.getSystemService(NotificationManager::class.java)
        if (offer == null || notifications == null || !notifications.areNotificationsEnabled() ||
            (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ||
            notifications.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) {
            clear()
            return
        }
        val same = alert?.takeIf { it.session === session && it.offer === offer }
        if (session.backgroundIntegrationOffer() !== offer) {
            if (same == null) clear()
            // An Activity start can precede onNewIntent. Cancel the SystemUI
            // capability but allow an already delivered ticket for this exact offer.
            else same.retireNotification()
            return
        }
        if (same?.visible == true) return
        clear()
        val remaining = offer.expiresAt - SystemClock.elapsedRealtime()
        if (remaining <= 0) return
        notifications.createNotificationChannel(NotificationChannel(CHANNEL,
            context.getString(R.string.rc_settings_integrations), NotificationManager.IMPORTANCE_HIGH))
        val ticket = UUID.randomUUID().toString()
        val review = PendingIntent.getActivity(context, NOTIFICATION,
            reviewIntent(context).putExtra(REVIEW_TICKET, ticket), FLAGS)
        alert = Alert(session, offer, ticket, review, notifications)
        val content = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.rc_session_controls)
            .setContentTitle(context.getString(R.string.rc_settings_integrations))
            .setContentText(context.getString(R.string.rc_mcp_approval_notification))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setTimeoutAfter(remaining)
            .setContentIntent(review)
            .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.rc_session_controls),
                context.getString(R.string.rc_review_request), review).build())
            .build()
        runCatching { notifications.notify(NOTIFICATION, content) }.onFailure { clear() }
    }

    fun takeReview(ticket: String?): PhoneIntegrationReview? {
        val posted = alert ?: return null
        if (ticket == null || ticket != posted.ticket) return null
        val eligible = posted.session.integrationReviewAvailable(posted.offer)
        clear()
        return if (eligible) PhoneIntegrationReview(posted.session, posted.offer) else null
    }

    private fun clear() {
        val posted = alert ?: return
        alert = null
        posted.retireNotification()
    }
}
