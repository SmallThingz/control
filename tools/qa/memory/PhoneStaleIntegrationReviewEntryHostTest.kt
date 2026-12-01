package dev.aicore.app.phone

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import dev.aicore.app.phone.mcp.AndroidMcpIntegration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

/** Runs real Activity callbacks; Robolectric intercepts service starts at the Android boundary. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [
    ActualPhoneActivityIsolation.NoPrivateBootstrap::class,
    ActualPhoneActivityIsolation.NoHostRootDiscovery::class,
    ActualPhoneActivityIsolation.NativeBridgeFence::class,
    PhoneIntegrationNotificationHostTest.OfferSource::class,
])
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneStaleIntegrationReviewEntryHostTest {
    @Test fun visibleReplacementRequiresItsOwnNotificationTapBeforeClaim() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        val manager = app.getSystemService(NotificationManager::class.java)
        PhoneExecution(app) {}.use { execution ->
            val session = PhoneSession(app, PhoneTransport("https://example.invalid", "a".repeat(64)),
                emptySet(), null, execution, null, backgroundNotificationsMissing = false)
            ReflectionHelpers.setStaticField(PhoneSession::class.java, "current", session)
            val source = Shadow.extract<PhoneIntegrationNotificationHostTest.OfferSource>(session)
            source.useRealPresentation = true
            val provider = AndroidMcpIntegration("provider", "Test provider", "identity")
            val first = PhoneIntegrationOffer(PhoneAction("first", "app", "mcp_provider"),
                provider, SystemClock.elapsedRealtime() + 15_000L)
            source.offer = first
            IntegrationReviewNotifications.refresh(app, session)
            manager.activeNotifications.single().notification.contentIntent.send()
            val review = shadowOf(app).nextStartedActivity
            val controller = Robolectric.buildActivity(PhoneActivity::class.java, review)
            var resumed = false
            try {
                controller.create().start().resume()
                resumed = true
                controller.visible().windowFocusChanged(false)
                val activity = controller.get()
                assertTrue(activity.window.decorView.isShown)
                assertTrue(!activity.hasWindowFocus())
                assertTrue(source.claimed.isEmpty())
                assertNull(IntegrationReviewNotifications.takeReview(
                    review.getStringExtra(IntegrationReviewNotifications.REVIEW_TICKET)))

                val replacement = PhoneIntegrationOffer(PhoneAction("second", "app", "mcp_provider"),
                    provider, SystemClock.elapsedRealtime() + 15_000L)
                source.offer = replacement
                IntegrationReviewNotifications.refresh(app, session)
                val next = manager.activeNotifications.single().notification.contentIntent
                IntegrationReviewNotifications.refresh(app, session)
                assertEquals(next, manager.activeNotifications.single().notification.contentIntent)
                val nextTicket = shadowOf(next).savedIntent
                    .getStringExtra(IntegrationReviewNotifications.REVIEW_TICKET)
                assertTrue(nextTicket != review.getStringExtra(IntegrationReviewNotifications.REVIEW_TICKET))

                controller.windowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(source.claimed.isEmpty())
                assertEquals(next, manager.activeNotifications.single().notification.contentIntent)

                controller.newIntent(review)
                assertTrue(source.claimed.isEmpty())
                assertEquals(next, manager.activeNotifications.single().notification.contentIntent)

                next.send()
                val replacementReview = shadowOf(app).nextStartedActivity
                assertEquals(nextTicket, replacementReview.getStringExtra(IntegrationReviewNotifications.REVIEW_TICKET))
                controller.pause().newIntent(replacementReview).resume().windowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf(replacement), source.claimed)
                assertTrue(manager.activeNotifications.isEmpty())

                controller.pause().newIntent(replacementReview).resume().windowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf(replacement), source.claimed)
            } finally {
                if (resumed) controller.pause().stop().destroy()
                source.offer = null
                IntegrationReviewNotifications.refresh(app, session)
                ReflectionHelpers.setStaticField(PhoneSession::class.java, "current", null)
            }
        }
    }

    @Test fun staleColdEntryDoesNotResumeSavedServiceButIndependentEntryDoes() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        assertTrue(BridgeAvailabilityService.preferences(app).edit()
            .putString(BridgeAvailabilityService.PROFILE, "00000000-0000-4000-8000-000000000001").commit())
        IntegrationReviewNotifications.initialize(app)
        val stale = Intent(app, PhoneActivity::class.java)
            .setAction(IntegrationReviewNotifications.REVIEW_ACTION)
            .putExtra(IntegrationReviewNotifications.REVIEW_TICKET, "stale-ticket")
        val controller = Robolectric.buildActivity(PhoneActivity::class.java, stale)
        var resumed = false
        try {
            controller.create().start().resume()
            resumed = true
            controller.visible().windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(app).nextStartedService)

            val normal = Intent(Intent.ACTION_MAIN).setClass(app, PhoneActivity::class.java)
            controller.pause().newIntent(normal).resume().windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(BridgeAvailabilityService::class.java.name,
                shadowOf(app).nextStartedService?.component?.className)
        } finally {
            if (resumed) controller.pause().stop().destroy()
        }
    }
}
