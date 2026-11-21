package dev.aicore.app.phone

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSessionTransportRecoveryTest {
    private class Fixture {
        var active = true
        var admitted = true
        var recoverable = true
        var admissionLosses = 0
        val transport = ArrayDeque<() -> Unit>()
        val owner = ArrayDeque<() -> Unit>()
        val retry = ArrayDeque<Pair<Long, () -> Unit>>()
        val requests = PhoneSessionRequests(
            { transport.addLast(it) }, { owner.addLast(it) },
            { active }, { admitted }, { admissionLosses++ },
        )
        fun <T> submit(work: () -> T, complete: (Result<T>) -> Unit) =
            requests.submitWithRetry(work, { if (recoverable) ({ recoverable }) else null },
                { delay, task -> retry.addLast(delay to task) }, complete)
        fun exchange() {
            transport.removeFirst().invoke()
            owner.removeFirst().invoke()
        }
        fun resume(): Long {
            val (delay, task) = retry.removeFirst()
            task()
            return delay
        }
    }

    @Test fun lostPollResponseRetainsOwnershipAndDispatchesTheRepeatedOfferOnce() {
        val f = Fixture()
        var polls = 0
        var dispatches = 0
        var stops = 0
        f.submit({
            polls++
            if (polls == 1) throw SocketTimeoutException("synthetic lost poll reply")
            "same-offer"
        }) { reply ->
            reply.fold({ assertEquals("same-offer", it); dispatches++ }, { stops++ })
        }
        f.exchange()
        assertTrue(f.active)
        assertEquals(0, stops)
        assertEquals(0, dispatches)
        assertEquals(1000L, f.resume())
        f.exchange()
        assertEquals(2, polls)
        assertEquals(1, dispatches)
        assertEquals(0, stops)
        assertTrue(f.retry.isEmpty())
    }

    @Test fun acceptedResultWithLostAckIsDeliveredAgainWithoutRepeatingExecution() {
        val f = Fixture()
        var executions = 0
        var sends = 0
        var committed: String? = null
        var completions = 0
        fun dispatch() {
            executions++
            val report = "immutable-result"
            f.submit({
                sends++
                check(committed == null || committed == report)
                committed = report
                if (sends == 1) throw IOException("synthetic lost result ack")
                report
            }) { assertEquals(report, it.getOrThrow()); completions++ }
        }
        dispatch()
        f.exchange()
        assertEquals("immutable-result", committed)
        assertEquals(0, completions)
        f.resume()
        f.exchange()
        assertEquals(1, executions)
        assertEquals(2, sends)
        assertEquals(1, completions)
    }

    @Test fun explicitStopBeforeScheduledRetryCannotSendOrCompleteAgain() {
        val f = Fixture()
        var sends = 0
        var callbacks = 0
        f.submit<String>({ sends++; throw SocketTimeoutException() }) { callbacks++ }
        f.exchange()
        f.active = false
        f.resume()
        assertEquals(1, sends)
        assertEquals(0, callbacks)
        assertTrue(f.transport.isEmpty())
        assertFalse(f.active)
    }

    @Test fun stopAfterRetryTransportBeforeAckPreventsOwnerContinuation() {
        val f = Fixture()
        var sends = 0
        var callbacks = 0
        f.submit({
            if (++sends == 1) throw IOException()
            "ack"
        }) { callbacks++ }
        f.exchange()
        f.resume()
        f.transport.removeFirst().invoke()
        f.active = false
        f.owner.removeFirst().invoke()
        assertEquals(2, sends)
        assertEquals(0, callbacks)
    }

    @Test fun lostAdmissionBeforeRetryUsesExistingRevocationPathWithoutSending() {
        val f = Fixture()
        var sends = 0
        f.submit<String>({ sends++; throw IOException() }) { error("No result after admission loss") }
        f.exchange()
        f.admitted = false
        f.resume()
        assertEquals(1, sends)
        assertEquals(1, f.admissionLosses)
        assertTrue(f.transport.isEmpty())
    }

    @Test fun withdrawalAfterRetryIsQueuedPreventsAnotherTransportSend() {
        val f = Fixture()
        var sends = 0
        var withdrawn = false
        f.submit<String>({ sends++; throw IOException() }) {
            withdrawn = it.exceptionOrNull() is PhoneTransportRetryWithdrawn
        }
        f.exchange()
        f.resume()
        f.recoverable = false
        f.exchange()
        assertEquals(1, sends)
        assertTrue(withdrawn)
        assertTrue(f.retry.isEmpty())
    }

    @Test fun unsupportedRecoveryOrNonIoFailureNeverRetries() {
        for (failure in listOf(SecurityException(), IllegalStateException(),
            PhoneLocalBridgeLost(IOException()), PhoneResultAuthorizationLost())) {
            val f = Fixture()
            var completions = 0
            f.submit<String>({ throw failure }) {
                assertSame(failure, it.exceptionOrNull())
                completions++
            }
            f.exchange()
            assertEquals(1, completions)
            assertTrue(f.retry.isEmpty())
        }
        val f = Fixture()
        f.recoverable = false
        var completions = 0
        f.submit<String>({ throw IOException() }) { completions++ }
        f.exchange()
        assertEquals(1, completions)
        assertTrue(f.retry.isEmpty())
    }

    @Test fun retryBackoffIsBoundedAndNeverCreatesTwoPendingAttempts() {
        val f = Fixture()
        var sends = 0
        var completed = false
        f.submit({
            if (++sends <= 7) throw IOException()
            "ready"
        }) { assertEquals("ready", it.getOrThrow()); completed = true }
        val delays = mutableListOf<Long>()
        repeat(7) {
            f.exchange()
            assertEquals(1, f.retry.size)
            assertTrue(f.transport.isEmpty())
            delays += f.resume()
            assertEquals(1, f.transport.size)
        }
        f.exchange()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L), delays)
        assertTrue(completed)
        assertEquals(8, sends)
        assertTrue(f.retry.isEmpty())
    }
}
