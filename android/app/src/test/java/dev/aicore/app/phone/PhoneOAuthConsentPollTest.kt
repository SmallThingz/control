package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class PhoneOAuthConsentPollTest {
    private val lease = PendingOAuthLease("a".repeat(64), 1, 18766, 18765)
    private fun consent(id: String, expires: Long = 100_000, session: String = "session", capability: String = "private") =
        PendingOAuthConsent(lease, id, capability, session, "remote-control", "https://phone.example.com",
            "https://phone.example.com/mcp", "https://chatgpt.com/connector_platform_oauth_redirect", "remote-control", expires)

    @Test fun onePollInFlightThrottlesRenderAndKeepsDisplayedObjectForSameTransaction() {
        val host = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val first = requireNotNull(poll.begin(host, 0))
        assertNull(poll.begin(host, 3_000)) // Even after throttle, an actual job is still running.
        val shown = consent("request")
        assertTrue(poll.complete(first, listOf(shown), 500))
        assertSame(shown, poll.offer)
        assertNull(poll.begin(host, 1_999))
        val next = requireNotNull(poll.begin(host, 2_000))
        assertTrue(poll.complete(next, listOf(consent("request")), 2_100))
        assertSame(shown, poll.offer)
        assertTrue(poll.canRespond(host, shown, 2_100))
        assertFalse(poll.canRespond(Any(), shown, 2_100))
        assertFalse(poll.canRespond(host, consent("request"), 2_100))
    }

    @Test fun pauseOrDecisionInvalidatesQueuedResultsWithoutAllowOrDuplicatePoll() {
        val host = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val first = requireNotNull(poll.begin(host, 0))
        poll.invalidate()
        assertNull(poll.begin(host, 3_000))
        assertFalse(poll.complete(first, listOf(consent("stale")), 3_000))
        assertNull(poll.offer)
        val fresh = requireNotNull(poll.begin(host, 3_000))
        val shown = consent("fresh")
        assertTrue(poll.complete(fresh, listOf(shown), 3_100))
        assertTrue(poll.canRespond(host, shown, 3_100))
        poll.invalidate()
        assertFalse(poll.canRespond(host, shown, 3_100))
        assertNull(poll.offer)
    }

    @Test fun rotationAndChangedNativeBindingCannotReuseOldUiCapability() {
        val oldHost = Any()
        val newHost = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val first = requireNotNull(poll.begin(oldHost, 0))
        val old = consent("request")
        assertTrue(poll.complete(first, listOf(old), 1))
        val rotated = requireNotNull(poll.begin(newHost, 2_000))
        assertFalse(poll.canRespond(oldHost, old, 2_000))
        val fresh = consent("request", session = "new-session", capability = "new-private")
        assertTrue(poll.complete(rotated, listOf(fresh), 2_100))
        assertSame(fresh, poll.offer)
        assertFalse(poll.canRespond(newHost, old, 2_100))
        assertTrue(poll.canRespond(newHost, fresh, 2_100))
    }

    @Test fun samePendingTransactionIsEmittedAsFreshOfferAfterPauseAndResume() {
        val host = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val beforePause = consent("same-transaction")
        assertTrue(poll.complete(requireNotNull(poll.begin(host, 0)), listOf(beforePause), 10))
        poll.invalidate()
        assertNull(poll.offer)
        val afterResume = consent("same-transaction")
        assertTrue(poll.complete(requireNotNull(poll.begin(host, 2_000)), listOf(afterResume), 2_010))
        assertSame(afterResume, poll.offer)
        assertNotSame(beforePause, poll.offer)
        assertFalse(poll.canRespond(host, beforePause, 2_010))
        assertTrue(poll.canRespond(host, afterResume, 2_010))
    }

    @Test fun expiryAndGateClosureRejectDecisionAndRemoveOffers() {
        val host = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val shown = consent("request", expires = 2_000)
        assertTrue(poll.complete(requireNotNull(poll.begin(host, 0)), listOf(shown), 100))
        assertFalse(poll.canRespond(host, shown, 2_000))
        val next = requireNotNull(poll.begin(host, 2_000))
        lease.closed.set(true)
        assertTrue(poll.complete(next, listOf(shown, consent("other")), 2_001))
        assertNull(poll.offer)
        assertFalse(poll.canRespond(host, shown, 2_001))
    }
}
