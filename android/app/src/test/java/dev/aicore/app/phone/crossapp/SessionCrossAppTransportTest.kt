package dev.aicore.app.phone.crossapp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCrossAppTransportTest {
    @Test fun appWindowReferenceIsAcceptedOnlyForTargetedSnapshots() {
        val reference = "11111111-2222-3333-4444-555555555555"
        fun request(action: String) = JSONObject()
            .put("id", "a".repeat(32)).put("target", "android").put("action", action)

        assertEquals(CrossAppOperation.WINDOWS, parseCrossAppRequest(request("windows")).operation)
        assertEquals(reference, parseCrossAppRequest(request("snapshot").put("window_ref", reference)).windowRef)
        assertEquals(null, parseCrossAppRequest(request("snapshot")).windowRef)
        assertThrows(IllegalArgumentException::class.java) {
            parseCrossAppRequest(request("windows").put("window_ref", reference))
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseCrossAppRequest(request("click").put("ref", reference).put("window_ref", reference))
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseCrossAppRequest(request("snapshot").put("window_ref", "1"))
        }
    }

    @Test fun replacementTransportRejectsAnOldPollBeforeSharingControls() {
        val events = mutableListOf<CrossAppTransportEvent>()
        val claims = mutableListOf<String>()
        val transport = SessionCrossAppTransport({ id, _ -> claims += id }, { _, _ -> }, {}, { _, _ -> })
        val oldId = "a".repeat(32)
        val freshId = "b".repeat(32)
        fun snapshot(id: String) = JSONObject().put("id", id).put("target", "android").put("action", "snapshot")

        // Both a late response queued before binding and one delivered after binding are stale.
        assertFalse(transport.offer(snapshot(oldId), pollGeneration = 1, currentGeneration = 2))
        transport.start(events::add)
        assertFalse(transport.offer(snapshot(oldId), pollGeneration = 1, currentGeneration = 2))
        assertEquals(listOf(CrossAppTransportEvent.Connected), events)
        var oldClaim: CrossAppClaim? = null
        transport.claim(oldId) { oldClaim = it }
        assertEquals(CrossAppClaim.Withdrawn, oldClaim)
        assertTrue(claims.isEmpty())

        assertTrue(transport.offer(snapshot(freshId), pollGeneration = 2, currentGeneration = 2))
        assertEquals(listOf(CrossAppTransportEvent.Connected,
            CrossAppTransportEvent.Requested(CrossAppRequest(freshId, CrossAppOperation.SNAPSHOT))), events)
        transport.claim(freshId) { }
        assertEquals(listOf(freshId), claims)
    }

    @Test fun serviceStopClosesTheOwningPairingExactlyOnce() {
        var closed = 0
        var claims = 0
        var results = 0
        val transport = SessionCrossAppTransport(
            claimRequest = { _, _ -> claims++ },
            finishRequest = { _, _ -> results++ },
            onClaimWithdrawn = { error("Stopped transport must not resume polling.") },
            onClosed = { reason, held ->
                assertEquals(CrossAppClose.END_SESSION, reason)
                assertEquals(false, held)
                closed++
            },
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
        val transport = SessionCrossAppTransport({ _, _ -> claims++ }, { _, _ -> }, {}, { _, _ -> })
        transport.start { }
        var claim: CrossAppClaim? = null
        transport.claim("old-session-request") { claim = it }
        assertEquals(CrossAppClaim.Withdrawn, claim)
        assertEquals(0, claims)
    }

    @Test fun temporaryLossWithdrawsPendingClaimsAndReturnsOnlyTheirPollContinuation() {
        for (reason in listOf(CrossAppClose.SCREEN_OFF, CrossAppClose.BINDING_LOST, CrossAppClose.SERVICE_LOST)) {
        for (stage in listOf("idle", "claim", "finished")) {
            lateinit var reply: (CrossAppClaim) -> Unit
            val closures = mutableListOf<Pair<CrossAppClose, Boolean>>()
            var reports = 0
            val transport = SessionCrossAppTransport({ _, complete -> reply = complete }, { _, _ -> reports++ },
                { error("Late claims cannot start another poll") }, { reason, held -> closures += reason to held })
            transport.start { }
            val request = CrossAppRequest("old", CrossAppOperation.SNAPSHOT)
            if (stage != "idle") {
                assertTrue(transport.offer(request))
                transport.claim(request.id) { error("A stale grant reached the accessibility dispatcher") }
                if (stage == "finished") transport.finish(request.id, CrossAppReceipt(CrossAppOutcome.UNAVAILABLE))
            }
            transport.close(reason)
            transport.close()
            if (stage != "idle") reply(CrossAppClaim.Granted(1000))
            transport.finish(request.id, CrossAppReceipt(CrossAppOutcome.COMPLETED))
            assertEquals(listOf(reason to (stage == "claim")), closures)
            assertEquals(if (stage == "finished") 1 else 0, reports)
        }
        }
    }

    @Test fun readinessRevocationCannotDeliverAQueuedAction() {
        lateinit var transport: SessionCrossAppTransport
        val events = mutableListOf<CrossAppTransportEvent>()
        transport = SessionCrossAppTransport({ _, _ -> error("No claim") }, { _, _ -> error("No result") }, {},
            { reason, held -> assertEquals(CrossAppClose.SCREEN_OFF, reason); assertTrue(held) },
            onReady = { transport.close(CrossAppClose.SCREEN_OFF) })
        assertTrue(transport.offer(CrossAppRequest("queued", CrossAppOperation.SNAPSHOT)))
        transport.start(events::add)
        assertEquals(listOf(CrossAppTransportEvent.Connected), events)
    }

    @Test fun lateClaimConflictLeavesPollingToTheResult() {
        lateinit var reply: (CrossAppClaim) -> Unit
        var results = 0
        var resumes = 0
        val transport = SessionCrossAppTransport(
            claimRequest = { _, complete -> reply = complete },
            finishRequest = { _, _ -> results++ },
            onClaimWithdrawn = { resumes++ },
            onClosed = { _, _ -> },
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
            onClosed = { _, _ -> },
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
