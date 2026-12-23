package app.smallthingz.injector

import java.io.Closeable
import java.util.concurrent.RejectedExecutionException
import org.junit.Assert.*
import org.junit.Test

class InstallationObservationTest {
    /** Independently held worker/main queues exercise the real runtime event delivery contract. */
    private class Harness {
        val workers = ArrayDeque<() -> Unit>()
        val main = ArrayDeque<() -> Unit>()
        val events = PluginRuntimeEvents { main.addLast(it) }
        val received = mutableListOf<PluginRuntimeState>()
        val failures = mutableListOf<Exception>()
        val registrations = mutableListOf<List<PluginRuntimeState>>()
        var reads = 0
        var closes = 0
        var reject = false
        var readFailure: Exception? = null
        var beforeReturn: (() -> Unit)? = null
        var initial = listOf(state("first"))

        fun owner() = InstallationObservation(
            execute = {
                if (reject) throw RejectedExecutionException("stopped worker")
                workers.addLast(it)
            },
            dispatch = { main.addLast(it) },
            subscribe = { receive ->
                reads++
                readFailure?.let { throw it }
                val subscription = events.observe(null, initial, receive)
                beforeReturn?.invoke()
                Closeable { closes++; subscription.close() }
            },
            receive = received::add,
            onRegistered = { registrations += received.toList() },
            onFailure = failures::add,
        )

        fun work() = workers.removeFirst().invoke()
        fun deliver() { while (main.isNotEmpty()) main.removeFirst().invoke() }
    }

    @Test fun registrationRunsOnlyOnWorkerAndRepeatedStartKeepsOnePendingOwner() {
        val h = Harness()
        val owner = h.owner()
        owner.start()
        owner.start()
        assertEquals(0, h.reads)
        assertEquals(1, h.workers.size)
        assertTrue(h.received.isEmpty())
        h.work()
        assertEquals(1, h.reads)
        assertTrue("Runtime events still belong to the main queue", h.received.isEmpty())
        h.events.emit(state("second"), request = null)
        h.deliver()
        assertEquals(listOf("first", "second"), h.received.map { it.installationId })
        assertEquals(listOf(listOf(state("first"))), h.registrations)
        owner.close()
        owner.close()
        assertEquals(1, h.closes)
    }

    @Test fun initialEventBeforeReturnedHandleIsAdmittedAndReentrantStopClosesLateHandle() {
        val h = Harness()
        val owner = h.owner()
        h.beforeReturn = {
            h.deliver()
            assertEquals(listOf("first"), h.received.map { it.installationId })
            owner.close()
        }
        owner.start()
        h.work()
        assertEquals(1, h.closes)
        h.events.emit(state("late"), request = null)
        h.deliver()
        assertEquals(listOf("first"), h.received.map { it.installationId })
        owner.close()
        assertEquals(1, h.closes)
        assertTrue(h.registrations.isEmpty())
    }

    @Test fun removalBeforeRegistrationStillPublishesAnEmptyReadySnapshot() {
        val h = Harness()
        val owner = h.owner()
        owner.start()
        // No observer exists yet: the deletion event cannot update an earlier rendered list.
        h.events.emit(PluginRuntimeState("plugin", null, false, null), request = null)
        h.initial = emptyList()
        h.work()
        assertTrue(h.received.isEmpty())
        assertTrue(h.registrations.isEmpty())
        h.deliver()
        assertTrue("Deleted IDs are absent from runtime initial events", h.received.isEmpty())
        assertEquals("Ready must permit reconciliation even with no initial events",
            listOf(emptyList<PluginRuntimeState>()), h.registrations)
        owner.close()
        assertEquals(1, h.closes)
    }

    @Test fun stopBeforeWorkerStartsSkipsRegistrationAndCannotBeRestarted() {
        val h = Harness()
        val owner = h.owner()
        owner.start()
        owner.close()
        owner.start()
        h.work()
        h.deliver()
        assertEquals(0, h.reads)
        assertEquals(0, h.closes)
        assertTrue(h.workers.isEmpty())
        assertTrue(h.received.isEmpty())
    }

    @Test fun stopAndReopenDuringRegistrationRejectOldInitialEventsWithoutClosingNewHandle() {
        val h = Harness()
        val old = h.owner()
        val replacement = h.owner()
        h.beforeReturn = {
            h.beforeReturn = null
            old.close()
            h.initial = listOf(state("replacement"))
            replacement.start()
            // The one installed worker remains serial; replacement setup waits for this return.
            assertEquals(1, h.workers.size)
        }
        old.start()
        h.work()
        assertEquals(1, h.closes)
        h.work()
        h.deliver()
        assertEquals(listOf("replacement"), h.received.map { it.installationId })
        assertEquals(listOf(listOf(state("replacement"))), h.registrations)
        old.close()
        h.events.emit(state("current"), request = null)
        h.deliver()
        assertEquals(listOf("replacement", "current"), h.received.map { it.installationId })
        assertEquals(1, h.closes)
        replacement.close()
        assertEquals(2, h.closes)
    }

    @Test fun closingAdoptedHandleFencesQueuedEventsBeforeReplacement() {
        val h = Harness()
        val old = h.owner()
        old.start()
        h.work()
        h.events.emit(state("queued_old"), request = null)
        old.close()
        h.initial = listOf(state("current"))
        val current = h.owner()
        current.start()
        h.work()
        h.deliver()
        assertEquals(listOf("current"), h.received.map { it.installationId })
        assertEquals(listOf(listOf(state("current"))), h.registrations)
        assertEquals(1, h.closes)
        current.close()
        assertEquals(2, h.closes)
    }

    @Test fun workerFailureIsDeliveredOnMainAndReplacementCanSubscribe() {
        val h = Harness()
        val failure = IllegalStateException("initial snapshot failed")
        h.readFailure = failure
        val old = h.owner()
        old.start()
        h.work()
        assertTrue(h.failures.isEmpty())
        h.deliver()
        assertEquals(listOf(failure), h.failures)
        old.start()
        assertTrue(h.workers.isEmpty())
        h.readFailure = null
        val current = h.owner()
        current.start()
        h.work()
        h.deliver()
        assertEquals(listOf("first"), h.received.map { it.installationId })
        current.close()
        assertEquals(1, h.closes)
    }

    @Test fun rejectedExecutionDoesNotRegisterOrLeakAndRetirementSuppressesStaleFailure() {
        val h = Harness()
        h.reject = true
        val old = h.owner()
        old.start()
        assertTrue(h.workers.isEmpty())
        old.close()
        h.reject = false
        val current = h.owner()
        current.start()
        h.work()
        h.deliver()
        assertTrue(h.failures.isEmpty())
        assertEquals(1, h.reads)
        assertEquals(listOf("first"), h.received.map { it.installationId })
        current.close()
        assertEquals(1, h.closes)
    }

    @Test fun currentRejectedExecutionReportsOnceAndWorkerFailureAfterStopIsIgnored() {
        val h = Harness()
        h.reject = true
        val rejected = h.owner()
        rejected.start()
        h.deliver()
        assertTrue(h.failures.single() is RejectedExecutionException)
        rejected.start()
        h.deliver()
        assertEquals(1, h.failures.size)
        assertEquals(0, h.reads)

        h.reject = false
        h.readFailure = IllegalStateException("read failed")
        val stopped = h.owner()
        stopped.start()
        h.work()
        stopped.close()
        h.deliver()
        assertEquals(1, h.failures.size)
        assertEquals(0, h.closes)
    }

    companion object {
        private fun state(generation: String) = PluginRuntimeState("plugin", generation, false, null)
    }
}
