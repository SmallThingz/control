package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import smallthingz.ui.reverb.ReverbIncidentLoadStatus

class IncidentReadControllerTest {
    private class Scheduled(val delay: Long, val action: () -> Unit) {
        var cancelled = false
    }

    /** No clocks, threads, runtime events or Android loopers; each boundary is independently held. */
    private class Harness<T>(read: () -> T, publish: (Result<T>) -> Unit = {}) {
        val timers = mutableListOf<Scheduled>()
        val workers = mutableListOf<() -> Unit>()
        val deliveries = mutableListOf<() -> Unit>()
        val results = mutableListOf<Result<T>>()
        val controller = IncidentReadController(read,
            execute = { workers.add(it) },
            dispatch = { deliveries.add(it) },
            schedule = { delay, action ->
                val timer = Scheduled(delay, action)
                timers += timer
                AutoCloseable { timer.cancelled = true }
            },
            onResult = { results += it; publish(it) })
        val pendingDelays get() = timers.filterNot { it.cancelled }.map { it.delay }
        fun fire(): Long {
            val timer = timers.first { !it.cancelled }
            timers.remove(timer)
            timer.action()
            return timer.delay
        }
        fun read(index: Int = 0) { workers.removeAt(index).invoke() }
        fun deliver(index: Int = 0) { deliveries.removeAt(index).invoke() }
        fun attempt(): Long {
            val delay = fire()
            read()
            deliver()
            return delay
        }
    }

    private fun incident() = PluginIncident(10, "request", 7, "plugin", "generation", "run",
        "fail", "Failure", "details", null, false, false)

    @Test fun historyRetriesFailOnceWithoutARevisionChangeOrAnotherEvent() {
        val unchanged = incidentHistory(listOf(incident()), emptyMap())
        val presentation = IncidentSelectionHistory()
        var reads = 0
        val h = Harness(read = {
            if (reads++ == 0) error("transient name/history lookup failure")
            unchanged
        }, publish = { result ->
            result.onSuccess(presentation::loaded).onFailure { presentation.failed() }
        })
        h.controller.start()
        assertEquals(0L, h.attempt())
        assertEquals(ReverbIncidentLoadStatus.UNAVAILABLE, presentation.history.status)
        assertFalse(presentation.history.empty)
        assertEquals(500L, h.attempt())
        assertEquals(unchanged, presentation.history)
        assertTrue(presentation.history.canMutate)
        assertEquals(2, reads)
        assertTrue(h.pendingDelays.isEmpty())
    }

    @Test fun failedRefreshPreservesRowsAndRecoversTheSameHistoryRevision() {
        val unchanged = incidentHistory(listOf(incident()), emptyMap())
        val presentation = IncidentSelectionHistory()
        var fail = false
        val h = Harness(read = { if (fail) error("temporary read failure") else unchanged }, publish = { result ->
            result.onSuccess(presentation::loaded).onFailure { presentation.failed() }
        })
        h.controller.start()
        h.attempt()
        fail = true
        h.controller.refresh()
        h.attempt()
        assertEquals(unchanged.rows, presentation.history.rows)
        assertEquals(ReverbIncidentLoadStatus.UNAVAILABLE, presentation.history.status)
        assertFalse(presentation.history.canMutate)
        fail = false
        assertEquals(500L, h.attempt())
        assertEquals(unchanged, presentation.history)
    }

    @Test fun firstHomeReadRecoversAfterOneFailureWithUnchangedIncidents() {
        val unchanged = listOf(incident())
        var alert = false
        var reads = 0
        val h = Harness(read = {
            if (reads++ == 0) error("temporary read failure")
            hasUnacknowledgedPluginIncidents(unchanged)
        }, publish = { it.onSuccess { value -> alert = value } })
        h.controller.start()
        h.attempt()
        assertFalse(alert)
        assertEquals(500L, h.attempt())
        assertTrue(alert)
        assertEquals(2, reads)
    }

    @Test fun homeFailurePreservesExistingAlertUntilSuccessfulRead() {
        var alert = false
        var failure = false
        var rows = listOf(incident())
        val h = Harness(read = {
            if (failure) error("temporary read failure")
            hasUnacknowledgedPluginIncidents(rows)
        }, publish = { it.onSuccess { value -> alert = value } })
        h.controller.start()
        h.attempt()
        assertTrue(alert)
        failure = true
        h.controller.refresh()
        h.attempt()
        assertTrue(alert)
        failure = false
        rows = listOf(incident().copy(acknowledged = true))
        h.attempt()
        assertFalse(alert)
    }

    @Test fun retriesUseReverbBackoffCapAndRefreshResetsTheDelay() {
        val h = Harness<Boolean>(read = { error("unavailable") })
        h.controller.start()
        val delays = (0..8).map { h.attempt() }
        assertEquals(listOf(0L, 500L, 1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L), delays)
        h.controller.refresh()
        assertEquals(listOf(0L), h.pendingDelays)
        h.attempt()
        assertEquals(listOf(500L), h.pendingDelays)
    }

    @Test fun refreshInvalidatesOldCompletionBeforeNewReadStarts() {
        val h = Harness(read = { true })
        h.controller.start()
        h.fire()
        h.read()
        h.controller.refresh()
        h.deliver()
        assertTrue(h.results.isEmpty())
        h.attempt()
        assertEquals(listOf(true), h.results.map { it.getOrThrow() })
    }

    @Test fun olderSuccessCannotOverwriteNewerCompletion() {
        var value = true
        val h = Harness(read = { value })
        h.controller.start()
        h.fire()
        h.read() // Hold the old true result.
        value = false
        h.controller.refresh()
        h.fire()
        h.read()
        h.deliver(1)
        h.deliver()
        assertEquals(listOf(false), h.results.map { it.getOrThrow() })
    }

    @Test fun olderFailureCannotPublishUnavailableOrScheduleRetryAfterNewerSuccess() {
        var fail = true
        val h = Harness(read = { if (fail) error("old failure") else true })
        h.controller.start()
        h.fire()
        h.read()
        fail = false
        h.controller.refresh()
        h.fire()
        h.read()
        h.deliver(1)
        h.deliver()
        assertEquals(listOf(true), h.results.map { it.getOrThrow() })
        assertTrue(h.pendingDelays.isEmpty())
    }

    @Test fun stoppedOwnerRejectsSuccessAndFailureCompletions() {
        for (fail in listOf(false, true)) {
            val h = Harness(read = { if (fail) error("late failure") else true })
            h.controller.start()
            h.fire()
            h.read()
            h.controller.stop()
            h.deliver()
            assertTrue(h.results.isEmpty())
            assertTrue(h.pendingDelays.isEmpty())
        }
    }

    @Test fun destroyedOwnerRejectsCompletionsAndCannotRestart() {
        for (fail in listOf(false, true)) {
            val h = Harness(read = { if (fail) error("late failure") else true })
            h.controller.start()
            h.fire()
            h.read()
            h.controller.destroy()
            h.deliver()
            h.controller.start()
            h.controller.refresh()
            assertTrue(h.results.isEmpty())
            assertTrue(h.pendingDelays.isEmpty())
        }
    }

    @Test fun stopCancelsRetryAndResumeLoadsWithoutWaitingForAnEvent() {
        var fail = true
        val h = Harness(read = { if (fail) error("temporary failure") else true })
        h.controller.start()
        h.attempt()
        val oldTimer = h.timers.last()
        h.controller.stop()
        assertTrue(oldTimer.cancelled)
        oldTimer.action() // Even a callback already taken out of the platform queue is harmless.
        assertTrue(h.workers.isEmpty())
        fail = false
        h.controller.start()
        assertEquals(0L, h.attempt())
        assertEquals(true, h.results.last().getOrThrow())
    }

    @Test fun completionFromBeforeStopCannotEnterResumedOwner() {
        val h = Harness(read = { true })
        h.controller.start()
        h.fire()
        h.read()
        h.controller.stop()
        h.controller.start()
        h.deliver()
        assertTrue(h.results.isEmpty())
        h.attempt()
        assertEquals(1, h.results.size)
    }

    @Test fun destroyedOwnerCancelsPendingRetry() {
        val h = Harness<Boolean>(read = { error("unavailable") })
        h.controller.start()
        h.attempt()
        val retry = h.timers.last()
        h.controller.destroy()
        retry.action()
        assertTrue(retry.cancelled)
        assertTrue(h.workers.isEmpty())
        assertTrue(h.pendingDelays.isEmpty())
    }
}
