package dev.aicore.app.phone

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class PhoneLeaseHeartbeatTest {
    private class Fixture {
        data class Timer(val at: Long, val run: () -> Unit, var cancelled: Boolean = false)
        data class Call(val sentAt: Long, val complete: (Result<PhoneLeaseAck>) -> Unit, var cancelled: Boolean = false)
        var now = 0L
        var live = true
        var granted = true
        var retryAllowed = false
        var confirmations = 0
        val failures = mutableListOf<Throwable>()
        val timers = mutableListOf<Timer>()
        val calls = mutableListOf<Call>()
        val owner = PhoneLeaseHeartbeat(
            now = { now },
            schedule = { delay, task ->
                val timer = Timer(now + delay, task)
                timers.add(timer)
                ({ timer.cancelled = true })
            },
            start = { complete ->
                val call = Call(now, complete)
                calls.add(call)
                ({ call.cancelled = true })
            },
            queueOwner = { it() },
            admitted = { live },
            prepareRetry = { if (retryAllowed) ({ granted }) else null },
            confirmed = { confirmations++ },
            unavailable = { failures.add(it) },
        )
        fun advance(at: Long) {
            now = at
            timers.filter { !it.cancelled && it.at <= now }.toList().forEach {
                it.cancelled = true
                it.run()
            }
        }
        fun next() = timers.last { !it.cancelled }.at
    }

    @Test fun leaseDeadlineUsesActualSendSampleAndIndependentHeartbeatAckNotCallbackTime() {
        val f = Fixture()
        f.owner.accepted(0)
        assertEquals(25_000L, f.next())
        f.advance(24_999)
        assertTrue(f.calls.isEmpty())
        f.advance(25_000)
        val first = f.calls.single()
        assertEquals(25_000L, first.sentAt)
        f.now = 30_000
        first.complete(Result.success(PhoneLeaseAck(first.sentAt, 45_000)))
        assertEquals(50_000L, f.next())
        assertEquals(2, f.confirmations)
        f.advance(50_000)
        assertEquals(2, f.calls.size)
        f.owner.close()
        assertTrue(f.calls.last().cancelled)
    }

    @Test fun acceptedOrdinaryTrafficRebasesAndOlderHeartbeatFailureCannotStopOwner() {
        val f = Fixture()
        f.owner.accepted(0)
        f.advance(25_000)
        val pending = f.calls.single()
        f.now = 27_000
        f.owner.accepted(26_000)
        pending.complete(Result.failure(IOException("old transport response")))
        assertTrue(f.failures.isEmpty())
        assertEquals(51_000L, f.next())
        f.owner.accepted(20_000) // late old ordinary reply also cannot rebase
        assertEquals(51_000L, f.next())
        f.advance(50_999)
        assertEquals(1, f.calls.size)
        f.owner.close()
    }

    @Test fun retryRemainsBoundToOriginalGrantAndCloseFencesDelayedCallbacks() {
        val f = Fixture()
        f.retryAllowed = true
        f.owner.accepted(0)
        f.advance(25_000)
        f.calls.single().complete(Result.failure(IOException("retryable")))
        assertEquals(26_000L, f.next())
        f.granted = false
        f.advance(26_000)
        assertEquals(1, f.calls.size)
        assertTrue(f.failures.single() is PhoneTransportRetryWithdrawn)
        f.owner.close()
        val old = Fixture()
        old.owner.accepted(0)
        old.advance(25_000)
        val call = old.calls.single()
        old.owner.close()
        call.complete(Result.success(PhoneLeaseAck(call.sentAt, 45_000)))
        assertTrue(call.cancelled)
        assertEquals(1, old.confirmations)
        assertTrue(old.timers.all { it.cancelled })
    }
}
