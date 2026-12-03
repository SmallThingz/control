package dev.aicore.app.phone

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.os.UserManager
import dev.aicore.app.phone.mcp.AndroidMcpIntegration
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [PhoneIntegrationNotificationHostTest.OfferSource::class])
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneIntegrationNotificationHostTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var execution: PhoneExecution
    private lateinit var session: PhoneSession
    private lateinit var source: OfferSource
    private lateinit var manager: NotificationManager

    @Before fun installOfferSourceWithoutStartingAListener() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        execution = PhoneExecution(app) {}
        session = PhoneSession(app, PhoneTransport("https://example.invalid", "a".repeat(64)),
            emptySet(), null, execution, null, backgroundNotificationsMissing = false)
        source = Shadow.extract(session)
        ReflectionHelpers.setStaticField(PhoneSession::class.java, "current", session)
        IntegrationReviewNotifications.initialize(app)
        manager = app.getSystemService(NotificationManager::class.java)
    }

    @After fun withdrawOffer() {
        if (::source.isInitialized) refresh(null)
        ReflectionHelpers.setStaticField(PhoneSession::class.java, "current", null)
        if (::execution.isInitialized) execution.close()
    }

    @Test fun unclaimedOfferIsPresentedAgainAfterAppControlSuspension() {
        shadowOf(requireNotNull(app.getSystemService(KeyguardManager::class.java))).setIsDeviceLocked(false)
        shadowOf(requireNotNull(app.getSystemService(UserManager::class.java))).setUserUnlocked(true)
        val id = "0123456789abcdef0123456789abcdef"
        val provider = AndroidMcpIntegration("example.provider/.Service", "Provider", "installation")
        val action = PhoneAction(id, "android", "mcp_provider",
            providerRequest = PhoneMcpProviderRequest.RequestEnable(provider.id))
        val first = PhoneIntegrationOffer(action, provider, 0L)
        session.synchronizeIntegrationOffer(id) { first }
        assertSame(first, session.integrationOffer)
        val ticket = sendReview()
        session.synchronizeIntegrationOffer(id) { error("Repeated poll resolved a displayed offer") }
        assertSame(first, session.integrationOffer)

        session.suspendAppControl()
        assertNull(session.integrationOffer)
        assertNull(IntegrationReviewNotifications.takeReview(ticket))
        val resumed = PhoneIntegrationOffer(action, provider, 1L)
        session.synchronizeIntegrationOffer(id) { resumed }
        assertSame(resumed, session.integrationOffer)
        assertSame(resumed, requireNotNull(IntegrationReviewNotifications.takeReview(sendReview())).offer)
    }

    @Test fun postsHighPriorityReviewWithoutExpiryWithOneShotExplicitActivityIntent() {
        val offer = offer()
        refresh(offer)
        val alert = manager.activeNotifications.single().notification
        assertEquals(NotificationManager.IMPORTANCE_HIGH,
            manager.getNotificationChannel(alert.channelId).importance)
        assertTrue(alert.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertEquals(0L, alert.timeoutAfter)

        val review = alert.contentIntent
        assertEquals(review, alert.actions.single().actionIntent)
        assertTrue(review.isImmutable)
        val pending = shadowOf(review)
        assertTrue(review.isActivity)
        assertTrue(pending.flags and PendingIntent.FLAG_ONE_SHOT != 0)
        review.send(app, 0, Intent("test.fill_in").putExtra("decision", "approve"))
        val launched = shadowOf(app).nextStartedActivity
        assertEquals(ComponentName(app, PhoneActivity::class.java), launched.component)
        assertEquals(IntegrationReviewNotifications.REVIEW_ACTION, launched.action)
        assertEquals(setOf(IntegrationReviewNotifications.REVIEW_TICKET), launched.extras?.keySet())
        assertEquals("integration-review", launched.data?.host)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
            Intent.FLAG_ACTIVITY_SINGLE_TOP, launched.flags)
        assertThrows(PendingIntent.CanceledException::class.java) { review.send() }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun unansweredOfferRemainsReviewableUntilWithdrawal() {
        val offer = offer()
        val setter = PhoneSession::class.java.getDeclaredMethod("setIntegrationOffer", PhoneIntegrationOffer::class.java)
            .apply { isAccessible = true }
        setter.invoke(session, offer)
        val review = manager.activeNotifications.single().notification.contentIntent
        shadowOf(Looper.getMainLooper()).idleFor(24, TimeUnit.HOURS)
        assertSame(offer, source.offer)
        assertEquals(review, manager.activeNotifications.single().notification.contentIntent)
        assertTrue(source.claimed.isEmpty())

        setter.invoke(session, null as PhoneIntegrationOffer?)
        assertTrue(manager.activeNotifications.isEmpty())
        assertNull(IntegrationReviewNotifications.takeReview(ticket(review)))
    }

    @Test fun dismissedOfferStaysHiddenAndWithdrawalRevokesReplacement() {
        val original = offer()
        refresh(original)
        val posted = manager.activeNotifications.single()
        // The host models removal through NotificationManager, not a System UI swipe.
        manager.cancel(posted.id)
        refresh(original)
        assertTrue(manager.activeNotifications.isEmpty())

        refresh(offer())
        val replacement = manager.activeNotifications.single().notification.contentIntent
        val stale = posted.notification.contentIntent
        assertNotEquals(ticket(stale), ticket(replacement))
        assertThrows(PendingIntent.CanceledException::class.java) { stale.send() }
        refresh(null)
        assertTrue(manager.activeNotifications.isEmpty())
        assertThrows(PendingIntent.CanceledException::class.java) { replacement.send() }
    }

    @Test fun deniedNotificationPermissionPreventsPostingAndWithdrawsAnExistingAlert() {
        val offer = offer()
        val application = shadowOf(app)
        application.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        refresh(offer)
        assertTrue(manager.activeNotifications.isEmpty())

        application.grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        refresh(offer)
        val review = manager.activeNotifications.single().notification.contentIntent
        application.denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        refresh(offer)
        assertTrue(manager.activeNotifications.isEmpty())
        assertThrows(PendingIntent.CanceledException::class.java) { review.send() }
    }

    @Test fun blockedRequestChannelPreventsPosting() {
        val offer = offer()
        refresh(offer)
        val channelId = manager.activeNotifications.single().notification.channelId
        refresh(null)

        // Model an existing user-blocked channel, which the producer must respect.
        manager.deleteNotificationChannel(channelId)
        manager.createNotificationChannel(NotificationChannel(channelId, "Blocked", NotificationManager.IMPORTANCE_NONE))
        assertEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel(channelId).importance)
        refresh(offer)
        assertTrue(manager.activeNotifications.isEmpty())
        assertEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel(channelId).importance)
    }

    @Test fun startupRevokesOrphanedNotificationAndCapability() {
        refresh(offer())
        val orphan = manager.activeNotifications.single().notification.contentIntent
        val staleTicket = ticket(orphan)
        // A new app process has no in-memory alert while Android still holds the posted capability.
        ReflectionHelpers.setStaticField(IntegrationReviewNotifications::class.java, "alert", null)
        IntegrationReviewNotifications.initialize(app)
        assertTrue(manager.activeNotifications.isEmpty())
        assertThrows(PendingIntent.CanceledException::class.java) { orphan.send() }
        assertNull(IntegrationReviewNotifications.takeReview(staleTicket))
    }

    @Test fun inFlightTicketForAIsRejectedAfterBReplacesItBeforeFocus() {
        val first = offer()
        refresh(first)
        val firstTicket = sendReview()
        source.background = false
        refresh(first)
        assertTrue(manager.activeNotifications.isEmpty())
        refresh(offer())
        assertNull(IntegrationReviewNotifications.takeReview(firstTicket))

        source.background = true
        val replacement = requireNotNull(source.offer)
        refresh(replacement)
        val secondTicket = sendReview()
        source.background = false
        refresh(replacement)
        assertNull(IntegrationReviewNotifications.takeReview(firstTicket))
        val accepted = requireNotNull(IntegrationReviewNotifications.takeReview(secondTicket))
        assertSame(session, accepted.session)
        assertSame(replacement, accepted.offer)
        assertNull(IntegrationReviewNotifications.takeReview(secondTicket))
    }

    private fun refresh(offer: PhoneIntegrationOffer?) {
        source.offer = offer
        IntegrationReviewNotifications.refresh(app, session)
    }

    private fun ticket(review: PendingIntent): String =
        requireNotNull(shadowOf(review).savedIntent.getStringExtra(IntegrationReviewNotifications.REVIEW_TICKET))

    private fun sendReview(): String {
        manager.activeNotifications.single().notification.contentIntent.send()
        return requireNotNull(shadowOf(app).nextStartedActivity
            .getStringExtra(IntegrationReviewNotifications.REVIEW_TICKET))
    }

    /** Substitute only session admission at the notification presenter's boundary. */
    @Implements(PhoneSession::class, isInAndroidSdk = false)
    internal class OfferSource {
        @RealObject private lateinit var session: PhoneSession
        internal var offer: PhoneIntegrationOffer?
            get() = ReflectionHelpers.getField(session, "integrationOffer")
            set(value) = ReflectionHelpers.setField(session, "integrationOffer", value)
        internal var background = true
        internal var useRealPresentation = false
        internal val claimed = mutableListOf<PhoneIntegrationOffer>()

        @Implementation protected fun integrationReviewAvailable(candidate: PhoneIntegrationOffer) =
            offer === candidate

        @Implementation protected fun backgroundIntegrationOffer(): PhoneIntegrationOffer? =
            if (useRealPresentation) Shadow.directlyOn(session, PhoneSession::class.java, "backgroundIntegrationOffer")
            else offer.takeIf { background }

        @Implementation protected fun serviceBackedForIntegrationReview() = true
        @Implementation protected fun staysConnectedWithoutActivity() = true

        @Implementation protected fun beginProviderConsent(
            candidate: PhoneIntegrationOffer,
            @Suppress("UNUSED_PARAMETER") prepare: PhoneProviderConsentPreparation,
        ) {
            check(offer === candidate)
            claimed += candidate
            // Model a successful admission at the session boundary without reaching the provider.
            offer = null
            session.integrationNotificationChanged()
        }
    }

    private fun offer() = PhoneIntegrationOffer(
        PhoneAction("request", "app", "mcp_provider"),
        AndroidMcpIntegration("provider", "Test provider", "identity"),
    )
}
