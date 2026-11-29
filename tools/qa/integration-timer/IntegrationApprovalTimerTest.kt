package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

/** Same test source for original/candidate method slices; no GC, sleeps or Android runtime. */
class IntegrationApprovalTimerTest {
    private class Host(override var foreground: Boolean = true) : PhoneSession.Presentation {
        override fun onIntegrationApprovalChanged(session: PhoneSession) {}
    }
    private class Fixture {
        val queue = TimerQueue()
        val session = PhoneSession(queue)
        val host = Host()
        init {
            SystemClock.now = 0
            check(session.ownership.attach(host))
        }
        fun start(id: String = "approval"): Pending {
            val offer = PhoneIntegrationOffer(PhoneAction(id), Provider("synthetic"), 120_000)
            session.offerForTest(offer)
            lateinit var pending: Pending
            session.respondToIntegration(offer, true) { allowed, hold, complete ->
                pending = Pending(allowed, hold, complete)
            }
            return pending
        }
    }
    private class Pending(val allowed: () -> Boolean, val hold: () -> Unit, val complete: (String?) -> Unit)

    @Test fun completedSuccessFailureAndCancellationReleaseDeadlineCapture() {
        for (error in listOf(null, "provider_denied", "provider_forbidden")) {
            val f = Fixture()
            val pending = f.start()
            assertEquals(1, f.queue.captureCount)
            pending.complete(error)
            assertEquals("completed approval must release its deadline capture", 0, f.queue.captureCount)
            assertEquals(1, f.session.reports.size)
            assertFalse(pending.allowed())
            // Session survives Activity detachment, as for an active background owner.
            f.session.ownership.transferTo(Any())
            f.session.ownership.detach(f.host)
            assertNull(f.session.ownership.presentation)
            assertTrue(f.session.active)
            f.queue.advanceTo(120_000)
            assertEquals(1, f.session.reports.size)
        }
    }

    @Test fun completedOffscreenConsentRetainsDeadlineUntilMatchingResume() {
        val f = Fixture()
        val pending = f.start()
        pending.hold()
        f.host.foreground = false
        pending.complete(null)
        assertTrue(f.session.hasConsent())
        assertEquals(1, f.queue.captureCount)
        f.session.integrationHostResumed(Host())
        assertTrue(f.session.hasConsent())
        assertEquals(1, f.queue.captureCount)
        f.host.foreground = true
        f.session.integrationHostResumed(f.host)
        assertFalse(f.session.hasConsent())
        assertEquals(0, f.queue.captureCount)
        f.session.integrationHostResumed(f.host)
        pending.complete("provider_unavailable")
        assertEquals(1, f.session.reports.size)
    }

    @Test fun unfinishedConsentSurvivesResumeThenCompletesOnce() {
        val f = Fixture()
        val pending = f.start()
        pending.hold()
        f.host.foreground = false
        f.host.foreground = true
        f.session.integrationHostResumed(f.host)
        assertTrue(pending.allowed())
        assertTrue(f.session.hasConsent())
        assertEquals(1, f.queue.captureCount)
        pending.complete(null)
        assertFalse(f.session.hasConsent())
        assertEquals(0, f.queue.captureCount)
        pending.complete("provider_denied")
        f.queue.advanceTo(120_000)
        assertEquals(1, f.session.reports.size)
    }

    @Test fun unfinishedApprovalDeadlineStillReportsOnceAndReleasesHold() {
        val f = Fixture()
        val pending = f.start()
        pending.hold()
        f.host.foreground = false
        f.queue.advanceTo(119_000)
        assertEquals(1, f.session.reports.size)
        assertEquals("provider_unavailable", f.session.reports.single().content?.values?.get("error"))
        assertFalse(f.session.hasConsent())
        assertEquals(0, f.queue.captureCount)
        pending.complete(null)
        assertEquals(1, f.session.reports.size)
    }

    @Test fun expiredSuccessDeliveredBeforeTimerReportsUnavailableOnce() {
        val f = Fixture()
        val pending = f.start()
        // The clock has reached the deadline, but the timeout callback is still queued.
        SystemClock.now = 119_000
        assertFalse(pending.allowed())
        pending.complete(null)
        assertEquals("provider_unavailable", f.session.reports.single().content?.values?.get("error"))
        assertEquals("error", f.session.reports.single().content?.values?.get("status"))
        assertEquals(0, f.queue.captureCount)
        f.queue.advanceTo(119_000)
        pending.complete(null)
        assertEquals(1, f.session.reports.size)
    }

    @Test fun cancellationRemovesOnlyItsOwnTimerToken() {
        val f = Fixture()
        val first = f.start("first")
        val second = f.start("second")
        assertEquals(2, f.queue.captureCount)
        first.complete("provider_forbidden")
        assertEquals(1, f.queue.captureCount)
        assertTrue(second.allowed())
        f.queue.advanceTo(119_000)
        assertEquals(listOf("first", "second"), f.session.reports.map { it.id })
        assertEquals(0, f.queue.captureCount)
    }

    @Test fun completedOffscreenConsentStillExpiresWithoutResume() {
        val f = Fixture()
        val pending = f.start()
        pending.hold()
        f.host.foreground = false
        pending.complete(null)
        assertTrue(f.session.hasConsent())
        f.queue.advanceTo(119_000)
        assertFalse(f.session.hasConsent())
        assertEquals(0, f.queue.captureCount)
        assertEquals(1, f.session.reports.size)
    }

    @Test fun completionBeforeTimerRegistrationReturnsCannotResurrectCapture() {
        val f = Fixture()
        // Deliberately stronger than main-thread Handler ordering: expire during postDelayed.
        // Production owns a token, not a Future field assigned after scheduling returns.
        f.queue.fireBeforeRegistrationReturns = true
        val pending = f.start()
        assertFalse(pending.allowed())
        assertEquals(1, f.session.reports.size)
        assertEquals(0, f.queue.captureCount)
        pending.complete(null)
        pending.hold()
        assertFalse(f.session.hasConsent())
        assertEquals(0, f.queue.captureCount)
        assertEquals(1, f.session.reports.size)
    }
}
