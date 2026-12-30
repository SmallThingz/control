package dev.aicore.app.phone

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PhoneAdvisoryWakeTest {
    private class Call(val revision: Long, val complete: (Result<PhoneWakeNotice>) -> Unit) {
        var cancelled = 0
    }
    private class Owner {
        val calls = mutableListOf<Call>()
        val callbacks = mutableListOf<() -> Unit>()
        var polls = 0
        var pollInFlight = false
        var retired = 0
        val wake = PhoneAdvisoryWake(
            start = { revision, complete ->
                val call = Call(revision, complete)
                calls.add(call)
                ({ call.cancelled++; Unit })
            },
            queueOwner = { callbacks.add(it) },
            wake = { if (!pollInFlight) polls++ },
            retire = { retired++ },
        )
        fun complete(call: Call, result: Result<PhoneWakeNotice>) {
            call.complete(result)
            callbacks.removeAt(0).invoke()
        }
    }

    @Test fun oneWaitSurvivesOrdinaryFactPollAndIgnoresOlderResult() {
        val o = Owner()
        assertTrue(o.wake.accepted(3))
        val old = o.calls.single()
        assertTrue(o.wake.accepted(5))
        assertEquals(1, o.calls.size)
        assertEquals(0, old.cancelled)
        o.complete(old, Result.success(PhoneWakeNotice(4)))
        assertEquals(0, o.polls)
        val next = o.calls.last()
        assertEquals(5L, next.revision)
        o.complete(next, Result.success(PhoneWakeNotice(6)))
        assertEquals(1, o.polls)
        assertEquals(2, o.calls.size)
        assertTrue(o.wake.accepted(6))
        assertEquals(6L, o.calls.last().revision)
        assertFalse(o.wake.accepted(5))
    }

    @Test fun trueIdleTimeoutRearmsReadOnlyAndMalformedOrFailureWaitsForRealRenewal() {
        val o = Owner()
        assertTrue(o.wake.accepted(0))
        repeat(3) {
            o.complete(o.calls.last(), Result.success(PhoneWakeNotice(0, idleWaitMs = 45_000)))
        }
        assertEquals(4, o.calls.size)
        assertEquals(0, o.polls)
        o.complete(o.calls.last(), Result.success(PhoneWakeNotice(0)))
        assertEquals(4, o.calls.size) // repeated revision without true wait proof
        o.wake.leaseConfirmed()
        assertEquals(5, o.calls.size)
        o.complete(o.calls.last(), Result.failure(java.io.IOException("fixture")))
        assertEquals(5, o.calls.size)
        assertEquals(0, o.polls)
        o.wake.leaseConfirmed()
        assertEquals(6, o.calls.size)
    }

    @Test fun unavailableAckRetainsOnlyNewerRealAuthorizationEvents() {
        val gate = PhoneRouteObservationGate()
        assertTrue(gate.pending)
        val initial = gate.sample()
        assertFalse(gate.actualEvent()) // in flight; prior status not unavailable yet
        gate.acknowledge(initial, unavailable = true)
        assertTrue(gate.pending)
        val retry = gate.sample()
        gate.acknowledge(retry, unavailable = true)
        assertFalse(gate.pending) // no event, no self-generated retry
        assertTrue(gate.actualEvent())
        val recovered = gate.sample()
        assertTrue(gate.actualEvent()) // new event during exact retry
        gate.acknowledge(recovered, unavailable = false)
        assertTrue(gate.pending)
        val successor = gate.sample()
        gate.acknowledge(successor, unavailable = false)
        gate.acknowledge(recovered, unavailable = true) // stale ACK cannot resurrect failure
        assertFalse(gate.pending)
        assertFalse(gate.unavailable)
        assertFalse(gate.actualEvent()) // healthy idle event needs no full poll
        assertFalse(gate.pending)
    }

    @Test fun catalogFailureOwnsOneRetryAndCannotDisplaceNewerActualEvent() {
        val gate = PhoneCatalogRetryGate()
        assertFalse(gate.retryAfterFailure(newerEventPending = true))
        assertTrue(gate.retryAfterFailure(newerEventPending = false))
        repeat(3) { assertFalse(gate.retryAfterFailure(newerEventPending = false)) }
        gate.actualEvent()
        assertTrue(gate.retryAfterFailure(newerEventPending = false))
    }

    @Test fun reclaimDueAtSameRevisionRequestsOneOrdinaryPollWithoutDuplicateHeartbeatWake() {
        val o = Owner()
        assertTrue(o.wake.accepted(3))
        o.complete(o.calls.single(), Result.success(PhoneWakeNotice(3, reclaimDue = true)))
        assertEquals(1, o.polls)
        o.wake.leaseConfirmed()
        assertEquals(1, o.calls.size) // actionable notice is waiting for its exact poll
        assertTrue(o.wake.accepted(3))
        assertEquals(2, o.calls.size)
    }

    @Test fun exactCancelAndDelayedCompletionCannotAffectNewCallOrClosedOwner() {
        val o = Owner()
        assertTrue(o.wake.accepted(1))
        val old = o.calls.single()
        old.complete(Result.success(PhoneWakeNotice(2))) // queued before cancellation
        o.wake.pause()
        assertEquals(1, old.cancelled)
        assertTrue(o.wake.accepted(3))
        val successor = o.calls.last()
        o.callbacks.removeAt(0).invoke()
        assertEquals(0, o.polls)
        assertEquals(2, o.calls.size)
        assertEquals(0, successor.cancelled)
        o.wake.close()
        o.wake.close()
        assertEquals(1, successor.cancelled)
        assertEquals(1, o.retired)
        o.complete(successor, Result.success(PhoneWakeNotice(4)))
        assertEquals(0, o.polls)
        assertEquals(2, o.calls.size)
        assertFalse(o.wake.accepted(4))
    }

    @Test fun oldSessionCompletionCannotWakeOrCancelReconnectedOwner() {
        val old = Owner()
        assertTrue(old.wake.accepted(0))
        val oldCall = old.calls.single()
        oldCall.complete(Result.success(PhoneWakeNotice(1)))
        old.wake.close()
        val reconnected = Owner()
        assertTrue(reconnected.wake.accepted(0))
        val newCall = reconnected.calls.single()
        old.callbacks.removeAt(0).invoke()
        assertEquals(0, old.polls)
        assertEquals(0, reconnected.polls)
        assertEquals(0, newCall.cancelled)
        reconnected.complete(newCall, Result.success(PhoneWakeNotice(1)))
        assertEquals(1, reconnected.polls)
    }

    @Test fun eventDuringOrdinaryPollRearmsFromActualAcceptedRevision() {
        for (accepted in listOf(1L, 2L)) {
            val o = Owner()
            assertTrue(o.wake.accepted(1))
            o.pollInFlight = true
            o.complete(o.calls.single(), Result.success(PhoneWakeNotice(2)))
            assertEquals(0, o.polls) // existing ordinary poll owns the worker
            o.pollInFlight = false
            assertTrue(o.wake.accepted(accepted))
            assertEquals(2, o.calls.size)
            assertEquals(accepted, o.calls.last().revision)
            o.complete(o.calls.last(), Result.success(PhoneWakeNotice(2)))
            assertEquals(if (accepted == 1L) 1 else 0, o.polls)
        }
    }

    @Test fun cancelledServerWaitSlotConflictUsesNextFactDeadlineNotRetrySpin() {
        val o = Owner()
        assertTrue(o.wake.accepted(1))
        val old = o.calls.single()
        o.wake.pause()
        assertTrue(o.wake.accepted(2))
        val next = o.calls.last()
        o.complete(next, Result.failure(PhoneHttpFailure(409)))
        assertEquals(0, o.polls)
        assertEquals(2, o.calls.size)
        o.complete(old, Result.success(PhoneWakeNotice(3)))
        assertEquals(0, o.polls)
        assertEquals(2, o.calls.size)
        o.wake.leaseConfirmed() // independent actual lease acknowledgement
        assertEquals(3, o.calls.size)
    }

    @Test fun factNoticeNeverLosesNewerRequestToEarlierOrdinaryReply() {
        val state = PhoneFactNotice()
        state.accept(PhoneWakeNotice(3, 10))
        state.accept(PhoneWakeNotice(2))
        assertEquals(10L, state.requestId)
        state.accept(PhoneWakeNotice(4, 11))
        state.accept(PhoneWakeNotice(3, 10))
        assertEquals(11L, state.requestId)
        state.accept(PhoneWakeNotice(5))
        assertNull(state.requestId)
        assertEquals(PhoneWakeNotice(6, 12), PhoneWakeNotice.parse(
            JSONObject().put("revision", 6).put("facts_request_id", 12), "revision"))
        for (invalid in listOf("12", 0, -1, JSONObject.NULL)) assertTrue(runCatching {
            PhoneWakeNotice.parse(JSONObject().put("revision", 6).put("facts_request_id", invalid), "revision")
        }.isFailure)
    }

    @Test fun finalNegotiationSeparatesLeaseFromFactFreshnessAndRejectsOldBridge() {
        val valid = JSONObject().put("wake_stream_v1", true).put("facts_demand_v1", true)
            .put("idle_events_v1", true).put("file_routes", true).put("command_admission", true)
            .put("command_facts_freshness_ms", 5000).put("wake_wait_budget_ms", 45000)
            .put("transport_lease_ms", 45000)
        val protocol = checkNotNull(PhoneWakeProtocol.fromPairing(valid))
        assertEquals(5000L, protocol.freshnessMs)
        assertEquals(45000L, protocol.waitBudgetMs)
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("idle_events_v1", false)))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("file_routes", false)))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("transport_lease_ms", 4000)))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject()))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("wake_wait_budget_ms", 5000)))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("wake_wait_budget_ms", 1)))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("wake_wait_budget_ms", "4000")))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("wake_stream_v1", false)))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("facts_demand_v1", false)))
    }
}
