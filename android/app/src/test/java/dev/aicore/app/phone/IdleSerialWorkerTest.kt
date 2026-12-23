package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class IdleSerialWorkerTest {
    @Test fun idleThreadExitsAndTheNextTaskStartsANewWorker() {
        val worker = newIdleSerialWorker()
        try {
            assertEquals(0, worker.poolSize)
            assertEquals(15L, worker.getKeepAliveTime(TimeUnit.SECONDS))
            assertTrue(worker.allowsCoreThreadTimeOut())
            worker.setKeepAliveTime(10, TimeUnit.MILLISECONDS)
            val first = worker.submit<Thread> { Thread.currentThread() }.get(5, TimeUnit.SECONDS)
            first.join(5_000)
            assertFalse("idle worker must release its thread", first.isAlive)
            assertFalse(worker.isShutdown)
            val next = worker.submit<Thread> { Thread.currentThread() }.get(5, TimeUnit.SECONDS)
            assertNotSame(first, next)
        } finally {
            worker.shutdown()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun idleTimeoutDoesNotInterruptAnActiveTask() {
        val worker = newIdleSerialWorker()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            worker.setKeepAliveTime(10, TimeUnit.MILLISECONDS)
            val checkTask = worker.submit<Boolean> {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            // Let several idle-timeout periods pass while the check is still running.
            assertFalse(release.await(100, TimeUnit.MILLISECONDS))
            assertFalse(checkTask.isDone)
            release.countDown()
            assertTrue(checkTask.get(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            worker.shutdown()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun queuedTasksAndFinalCleanupStaySerialAndDrainOnShutdown() {
        val worker = newIdleSerialWorker()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val events = mutableListOf<String>()
        try {
            val checkTask = worker.submit {
                events.add("check-start")
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                events.add("check-end")
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val queued = worker.submit { events.add("queued-check") }
            val cleanup = worker.submit { events.add("cleanup") }
            assertEquals(1, worker.maximumPoolSize)
            assertEquals(2, worker.queue.size)
            worker.shutdown()
            assertFalse(checkTask.isDone)
            assertFalse(queued.isDone)
            assertFalse(cleanup.isDone)
            release.countDown()
            checkTask.get(5, TimeUnit.SECONDS)
            queued.get(5, TimeUnit.SECONDS)
            cleanup.get(5, TimeUnit.SECONDS)
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            assertEquals(listOf("check-start", "check-end", "queued-check", "cleanup"), events)
            try {
                worker.execute { throw AssertionError("accepted work after shutdown") }
                throw AssertionError("expected rejection after shutdown")
            } catch (_: RejectedExecutionException) {
                // The service's existing shutdown contract is unchanged.
            }
        } finally {
            release.countDown()
            worker.shutdown()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun shutdownNowInterruptsActiveWorkReturnsQueuedWorkAndRejectsNewWork() {
        val worker = newIdleSerialWorker()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val queuedRan = AtomicBoolean(false)
        val queued = Runnable { queuedRan.set(true) }
        try {
            val interrupted = worker.submit<Boolean> {
                entered.countDown()
                try {
                    release.await(5, TimeUnit.SECONDS)
                    false
                } catch (_: InterruptedException) {
                    true
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            worker.execute(queued)
            assertEquals(listOf(queued), worker.shutdownNow())
            assertTrue(interrupted.get(5, TimeUnit.SECONDS))
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            assertFalse(queuedRan.get())
            try {
                worker.execute(queued)
                throw AssertionError("expected rejection after shutdownNow")
            } catch (_: RejectedExecutionException) {
                // Execution owners retain their existing immediate-close behavior.
            }
        } finally {
            release.countDown()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}
