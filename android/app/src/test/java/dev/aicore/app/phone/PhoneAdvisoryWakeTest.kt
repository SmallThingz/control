package dev.aicore.app.phone

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PhoneAdvisoryWakeTest {
    private class Call(val revision: Long, val complete: (Result<Long>) -> Unit) {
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
        fun complete(call: Call, result: Result<Long>) {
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
        o.complete(old, Result.success(4))
        assertEquals(0, o.polls)
        val next = o.calls.last()
        assertEquals(5L, next.revision)
        o.complete(next, Result.success(6))
        assertEquals(1, o.polls)
        assertEquals(2, o.calls.size)
        assertTrue(o.wake.accepted(6))
        assertEquals(6L, o.calls.last().revision)
        assertFalse(o.wake.accepted(5))
    }

    @Test fun idleTimeoutOrFailureNeverSpinsAndNextFactsRearmExactlyOnce() {
        val o = Owner()
        assertTrue(o.wake.accepted(0))
        o.complete(o.calls.single(), Result.success(0))
        assertEquals(1, o.calls.size)
        assertEquals(0, o.polls)
        assertTrue(o.wake.accepted(0))
        o.complete(o.calls.last(), Result.failure(java.io.IOException("fixture")))
        assertEquals(2, o.calls.size)
        assertEquals(0, o.polls)
        assertTrue(o.wake.accepted(0))
        assertEquals(3, o.calls.size)
    }

    @Test fun exactCancelAndDelayedCompletionCannotAffectNewCallOrClosedOwner() {
        val o = Owner()
        assertTrue(o.wake.accepted(1))
        val old = o.calls.single()
        old.complete(Result.success(2)) // queued before cancellation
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
        o.complete(successor, Result.success(4))
        assertEquals(0, o.polls)
        assertEquals(2, o.calls.size)
        assertFalse(o.wake.accepted(4))
    }

    @Test fun oldSessionCompletionCannotWakeOrCancelReconnectedOwner() {
        val old = Owner()
        assertTrue(old.wake.accepted(0))
        val oldCall = old.calls.single()
        oldCall.complete(Result.success(1))
        old.wake.close()
        val reconnected = Owner()
        assertTrue(reconnected.wake.accepted(0))
        val newCall = reconnected.calls.single()
        old.callbacks.removeAt(0).invoke()
        assertEquals(0, old.polls)
        assertEquals(0, reconnected.polls)
        assertEquals(0, newCall.cancelled)
        reconnected.complete(newCall, Result.success(1))
        assertEquals(1, reconnected.polls)
    }

    @Test fun eventDuringOrdinaryPollRearmsFromActualAcceptedRevision() {
        for (accepted in listOf(1L, 2L)) {
            val o = Owner()
            assertTrue(o.wake.accepted(1))
            o.pollInFlight = true
            o.complete(o.calls.single(), Result.success(2))
            assertEquals(0, o.polls) // existing ordinary poll owns the worker
            o.pollInFlight = false
            assertTrue(o.wake.accepted(accepted))
            assertEquals(2, o.calls.size)
            assertEquals(accepted, o.calls.last().revision)
            o.complete(o.calls.last(), Result.success(2))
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
        o.complete(old, Result.success(3))
        assertEquals(0, o.polls)
        assertEquals(2, o.calls.size)
        assertTrue(o.wake.accepted(2)) // actual ordinary fact deadline
        assertEquals(3, o.calls.size)
    }

    @Test fun factDeadlineIsDerivedFromExactNegotiatedBudgetNotTheReplyTime() {
        val valid = JSONObject().put("wake_stream_v1", true)
            .put("command_facts_freshness_ms", 5000).put("wake_wait_budget_ms", 4000)
        val protocol = checkNotNull(PhoneWakeProtocol.fromPairing(valid))
        assertEquals(3500L, protocol.remainingFactBudget(1000, 1500))
        assertEquals(0L, protocol.remainingFactBudget(1000, 5100))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject()))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("wake_wait_budget_ms", 5000)))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("wake_wait_budget_ms", 1)))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("wake_wait_budget_ms", "4000")))
        assertNull(PhoneWakeProtocol.fromPairing(JSONObject(valid.toString()).put("wake_stream_v1", false)))
    }
}
