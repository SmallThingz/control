package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Tests only fixture-owned scheduler instances; no PhoneTunnel singleton or network. */
class PhoneTunnelSchedulerTest {
    private fun await(latch: CountDownLatch) = assertTrue("callback deadline", latch.await(2, TimeUnit.SECONDS))

    private class Fixture : AutoCloseable {
        val stopped = AtomicBoolean(false)
        val workers = CopyOnWriteArrayList<ScheduledThreadPoolExecutor>()
        val threads = CopyOnWriteArrayList<Thread>()
        var make: (() -> ScheduledThreadPoolExecutor)? = null
        val scheduler = PhoneTunnelScheduler(stopped::get) {
            (make?.invoke() ?: ScheduledThreadPoolExecutor(1, ThreadFactory { action ->
                Thread(action, "owned-tunnel-control").also { threads.add(it) }
            })).also { workers.add(it) }
        }
        fun drained(index: Int = workers.lastIndex) {
            assertTrue("stopped owned worker must exit", workers[index].awaitTermination(2, TimeUnit.SECONDS))
        }
        override fun close() {
            workers.forEach { it.shutdownNow() }
            workers.forEach { assertTrue(it.awaitTermination(2, TimeUnit.SECONDS)) }
        }
    }

    @Test fun stoppedDrainsAndRestartCreatesUsableNewThread() = Fixture().use { f ->
        val first = CountDownLatch(1)
        f.scheduler.execute { f.stopped.set(true); first.countDown() }
        await(first)
        f.drained()
        val old = f.threads.single()
        val restarted = CountDownLatch(1)
        f.scheduler.execute { restarted.countDown() }
        await(restarted)
        f.drained()
        assertEquals(2, f.workers.size)
        assertNotSame(old, f.threads.last())
    }

    @Test fun delayedFutureSurvivesStoppedStateAndRunsExactlyOnce() = Fixture().use { f ->
        val armed = CountDownLatch(1)
        val fired = CountDownLatch(1)
        val count = AtomicInteger()
        f.scheduler.execute {
            f.scheduler.schedule({ count.incrementAndGet(); fired.countDown() }, 150, TimeUnit.MILLISECONDS)
            f.stopped.set(true)
            armed.countDown()
        }
        await(armed)
        assertFalse("pending delayed ownership forbids retirement", f.workers.single().isShutdown)
        await(fired)
        f.drained()
        assertEquals(1, count.get())
        assertEquals(1, f.workers.size)
    }

    @Test fun activeCallbackIsNotInterruptedAndAdmissionDoesNotBlockOnBody() = Fixture().use { f ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val submitted = CountDownLatch(1)
        val done = CountDownLatch(1)
        val interrupted = AtomicBoolean()
        val order = CopyOnWriteArrayList<Int>()
        val submitter = Thread {
            f.scheduler.execute { order.add(2); f.stopped.set(true); done.countDown() }
            submitted.countDown()
        }
        try {
            f.scheduler.execute {
                entered.countDown()
                try { release.await() } catch (e: InterruptedException) { interrupted.set(true) }
                order.add(1)
            }
            await(entered)
            submitter.start()
            await(submitted)
            assertTrue(order.isEmpty())
            assertFalse(f.workers.single().isShutdown)
        } finally {
            release.countDown()
            submitter.join(2000)
            assertFalse("submitter must exit after release", submitter.isAlive)
        }
        await(done)
        f.drained()
        assertFalse(interrupted.get())
        assertEquals(listOf(1, 2), order.toList())
    }

    @Test fun queuedStopStartAndStaleGenerationKeepSerialOwnership() = Fixture().use { f ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val drained = CountDownLatch(1)
        val order = CopyOnWriteArrayList<String>()
        var generation = 0
        var staleEffects = 0
        f.scheduler.execute { entered.countDown(); await(release) }
        await(entered)
        f.scheduler.execute { generation++; f.stopped.set(true); order.add("stop") }
        f.scheduler.execute { generation++; f.stopped.set(false); order.add("start") }
        f.scheduler.schedule({ if (generation == 0) staleEffects++; order.add("old-generation"); f.stopped.set(true); drained.countDown() }, 100, TimeUnit.MILLISECONDS)
        release.countDown()
        await(drained)
        f.drained()
        assertEquals(listOf("stop", "start", "old-generation"), order.toList())
        assertEquals(0, staleEffects)
        assertEquals(1, f.workers.size)
    }

    @Test fun supersededQueuedTimerCancelsOnceAndStoppedOwnerRetiresImmediately() = Fixture().use { f ->
        val armed = CountDownLatch(1)
        val obsolete = AtomicInteger()
        lateinit var old: PhoneTunnelScheduler.Timer
        f.scheduler.execute {
            old = f.scheduler.schedule({ obsolete.incrementAndGet() }, 30, TimeUnit.SECONDS)
            armed.countDown()
        }
        await(armed)
        val stopped = CountDownLatch(1)
        f.scheduler.execute {
            f.stopped.set(true)
            assertTrue(old.cancel())
            assertFalse(old.cancel())
            assertTrue(f.workers.single().queue.isEmpty())
            stopped.countDown()
        }
        await(stopped)
        f.drained()
        assertEquals(0, obsolete.get())
        val successor = CountDownLatch(1)
        f.scheduler.execute { successor.countDown() }
        await(successor)
        f.drained(1)
        assertEquals(2, f.workers.size)
        assertFalse(old.cancel())
    }

    @Test fun actualTimerSlotRetiresOnlyItsObsoleteCallbackAndRetainsOtherOwner() = Fixture().use { f ->
        val slot = PhoneTunnelTimerSlot()
        val other = PhoneTunnelTimerSlot()
        val events = CopyOnWriteArrayList<String>()
        val done = CountDownLatch(2)
        fun complete(name: String) {
            events.add(name)
            if (events.size == 2) f.stopped.set(true)
            done.countDown()
        }
        f.scheduler.execute {
            slot.replace(f.scheduler, 30, TimeUnit.SECONDS) { events.add("obsolete") }
            other.replace(f.scheduler, 20, TimeUnit.MILLISECONDS) { complete("other") }
            slot.replace(f.scheduler, 0, TimeUnit.MILLISECONDS) { complete("successor") }
        }
        await(done); f.drained()
        assertEquals(setOf("successor", "other"), events.toSet())
        assertEquals(2, events.size)
        assertEquals(1, f.workers.size)
    }

    @Test fun claimedTimerCannotBeCancelledAndExactSuccessorStillRuns() = Fixture().use { f ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val first = AtomicInteger()
        val timer = f.scheduler.schedule({
            entered.countDown(); await(release); first.incrementAndGet()
        }, 0, TimeUnit.MILLISECONDS)
        await(entered)
        try {
            assertFalse(timer.cancel())
            f.scheduler.execute { f.stopped.set(true); done.countDown() }
            assertFalse(f.workers.single().isShutdown)
        } finally { release.countDown() }
        await(done); f.drained()
        assertEquals(1, first.get())
        assertFalse(timer.cancel())
    }

    @Test fun failedChildCleanupRetainsRetryUntilFinalCleanupReturns() = Fixture().use { f ->
        val retryEntered = CountDownLatch(1)
        val allowCleanup = CountDownLatch(1)
        val done = CountDownLatch(1)
        val ownsChild = AtomicBoolean(true)
        f.scheduler.execute {
            // PhoneTunnel remains RETRYING with running != null after failed reap.
            f.stopped.set(false)
            f.scheduler.schedule({
                retryEntered.countDown()
                await(allowCleanup)
                ownsChild.set(false)
                f.stopped.set(true)
                done.countDown()
            }, 50, TimeUnit.MILLISECONDS)
        }
        await(retryEntered)
        try {
            assertTrue(ownsChild.get())
            assertFalse(f.workers.single().isShutdown)
        } finally { allowCleanup.countDown() }
        await(done)
        f.drained()
        assertFalse(ownsChild.get())
    }

    @Test fun callbackFailureStillReleasesItsOwnership() = Fixture().use { f ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        f.scheduler.execute { entered.countDown(); await(release); throw IllegalStateException("fixture failure") }
        await(entered)
        f.scheduler.execute { f.stopped.set(true); done.countDown() }
        release.countDown()
        await(done)
        f.drained()
        assertEquals(1, f.workers.size)
    }

    @Test fun enqueueAtRetirementBoundaryExecutesOnceInFifoOnNewWorker() = Fixture().use { f ->
        val retiring = CountDownLatch(1)
        val releaseRetirement = CountDownLatch(1)
        val admissionAttempt = CountDownLatch(1)
        val done = CountDownLatch(1)
        val events = CopyOnWriteArrayList<Int>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        f.make = {
            if (f.workers.isEmpty()) object : ScheduledThreadPoolExecutor(1) {
                override fun shutdown() { retiring.countDown(); await(releaseRetirement); super.shutdown() }
            } else ScheduledThreadPoolExecutor(1)
        }
        f.scheduler.execute {
            peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
            events.add(0)
            active.decrementAndGet()
            f.stopped.set(true)
        }
        await(retiring)
        val submitter = Thread {
            admissionAttempt.countDown()
            f.scheduler.execute {
                peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                events.add(1)
                f.stopped.set(false)
                active.decrementAndGet()
            }
            f.scheduler.execute { events.add(2); f.stopped.set(true); done.countDown() }
        }
        submitter.start()
        try { await(admissionAttempt) } finally { releaseRetirement.countDown(); submitter.join(2000) }
        await(done)
        f.drained(0)
        f.drained(1)
        assertEquals(listOf(0, 1, 2), events.toList())
        assertEquals(1, peak.get())
        assertEquals(2, f.workers.size)
    }

    @Test fun rejectedSubmissionBalancesOwnershipAndAllowsLaterWork() = Fixture().use { f ->
        f.stopped.set(true)
        f.make = {
            if (f.workers.isEmpty()) object : ScheduledThreadPoolExecutor(1) {
                override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> =
                    throw RejectedExecutionException("fixture rejection before accept")
            } else ScheduledThreadPoolExecutor(1)
        }
        try { f.scheduler.execute { fail("rejected body ran") }; fail("rejection hidden") }
        catch (_: RejectedExecutionException) { }
        f.drained(0)
        val done = CountDownLatch(1)
        f.scheduler.execute { done.countDown() }
        await(done)
        f.drained(1)
        assertEquals(2, f.workers.size)
    }
}
