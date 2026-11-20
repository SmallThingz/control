package dev.aicore.app.phone.crossapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCrossAppTransportTest {
    @Test fun serviceStopClosesTheOwningPairingExactlyOnce() {
        var closed = 0
        var claims = 0
        var results = 0
        val transport = SessionCrossAppTransport(
            claimRequest = { _, _ -> claims++ },
            finishRequest = { _, _ -> results++ },
            onClaimWithdrawn = { error("Stopped transport must not resume polling.") },
            onClosed = { closed++ },
        )
        val events = mutableListOf<CrossAppTransportEvent>()
        transport.start(events::add)
        assertEquals(listOf(CrossAppTransportEvent.Connected), events)
        transport.close()
        transport.close()
        transport.finish("old", CrossAppReceipt(CrossAppOutcome.COMPLETED))
        var claim: CrossAppClaim? = null
        transport.claim("old") { claim = it }
        assertEquals(CrossAppClaim.Withdrawn, claim)
        assertEquals(1, closed)
        assertEquals(0, claims)
        assertEquals(0, results)
        assertThrows(IllegalStateException::class.java) { transport.start(events::add) }
    }

    @Test fun aNewSessionDoesNotAcceptAnOldClaim() {
        var claims = 0
        val transport = SessionCrossAppTransport({ _, _ -> claims++ }, { _, _ -> }, {}, {})
        transport.start { }
        var claim: CrossAppClaim? = null
        transport.claim("old-session-request") { claim = it }
        assertEquals(CrossAppClaim.Withdrawn, claim)
        assertEquals(0, claims)
    }

    @Test fun lateClaimConflictLeavesPollingToTheResult() {
        lateinit var reply: (CrossAppClaim) -> Unit
        var results = 0
        var resumes = 0
        val transport = SessionCrossAppTransport(
            claimRequest = { _, complete -> reply = complete },
            finishRequest = { _, _ -> results++ },
            onClaimWithdrawn = { resumes++ },
            onClosed = {},
        )
        transport.start { }
        val request = CrossAppRequest("request", CrossAppOperation.SNAPSHOT)
        assertTrue(transport.offer(request))
        transport.claim(request.id) { error("A finished request cannot receive a claim reply.") }
        transport.finish(request.id, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
        reply(CrossAppClaim.Withdrawn)

        assertEquals(1, results)
        assertEquals(0, resumes)
    }

    @Test fun claimConflictWhilePendingResumesPollingOnce() {
        lateinit var reply: (CrossAppClaim) -> Unit
        var resumes = 0
        val transport = SessionCrossAppTransport(
            claimRequest = { _, complete -> reply = complete },
            finishRequest = { _, _ -> error("Withdrawn requests must not report a result.") },
            onClaimWithdrawn = { resumes++ },
            onClosed = {},
        )
        transport.start { }
        val request = CrossAppRequest("request", CrossAppOperation.SNAPSHOT)
        assertTrue(transport.offer(request))
        var claim: CrossAppClaim? = null
        transport.claim(request.id) { claim = it }
        reply(CrossAppClaim.Withdrawn)
        reply(CrossAppClaim.Withdrawn)

        assertEquals(CrossAppClaim.Withdrawn, claim)
        assertEquals(1, resumes)
    }
}
