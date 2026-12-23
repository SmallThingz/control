package app.smallthingz.injector

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class IdleExecutorsTest {
    @Test fun defaultsKeepFixedParallelismUnboundedQueueAndNonDaemonFactory() {
        val executor = idleUiExecutor(2)
        try {
            assertEquals(2, executor.corePoolSize)
            assertEquals(2, executor.maximumPoolSize)
            assertEquals(30L, executor.getKeepAliveTime(SECONDS))
            assertTrue(executor.allowsCoreThreadTimeOut())
            assertTrue(executor.queue is LinkedBlockingQueue<*>)
            assertEquals(Int.MAX_VALUE, executor.queue.remainingCapacity())
            assertEquals(0, executor.poolSize)
            val worker = executor.submit<Thread> { Thread.currentThread() }.get(5, SECONDS)
            assertFalse(worker.isDaemon)
            assertEquals(Thread.NORM_PRIORITY, worker.priority)
        } finally {
            close(executor)
        }
    }

    @Test fun singleWorkerRunsQueuedTasksSeriallyInFifoOrder() {
        val executor = idleUiExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val order = mutableListOf<Int>()
        val active = AtomicInteger()
        try {
            val first = executor.submit {
                assertEquals(1, active.incrementAndGet())
                entered.countDown()
                assertTrue(release.await(5, SECONDS))
                order += 0
                active.decrementAndGet()
            }
            assertTrue(entered.await(5, SECONDS))
            val queued = (1..20).map { value ->
                executor.submit {
                    assertEquals(1, active.incrementAndGet())
                    order += value
                    active.decrementAndGet()
                }
            }
            assertEquals(20, executor.queue.size)
            release.countDown()
            first.get(5, SECONDS)
            queued.forEach { it.get(5, SECONDS) }
            assertEquals((0..20).toList(), order)
            assertEquals(0, active.get())
        } finally {
            release.countDown()
            close(executor)
        }
    }

    @Test fun fixedPoolRunsTwoWorkersAndQueuesFurtherWork() {
        val executor = idleUiExecutor(2)
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        try {
            val running = (1..2).map {
                executor.submit {
                    entered.countDown()
                    assertTrue(release.await(5, SECONDS))
                }
            }
            assertTrue(entered.await(5, SECONDS))
            val queued = executor.submit<Int> { 42 }
            assertEquals(2, executor.poolSize)
            assertEquals(1, executor.queue.size)
            assertFalse(queued.isDone)
            release.countDown()
            running.forEach { it.get(5, SECONDS) }
            assertEquals(42, queued.get(5, SECONDS).toInt())
        } finally {
            release.countDown()
            close(executor)
        }
    }

    @Test fun shutdownDrainsAcceptedTasksAndRejectsNewWork() {
        val executor = idleUiExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = AtomicInteger()
        try {
            val first = executor.submit {
                entered.countDown()
                assertTrue(release.await(5, SECONDS))
                completed.incrementAndGet()
            }
            assertTrue(entered.await(5, SECONDS))
            val queued = (1..20).map { executor.submit { completed.incrementAndGet() } }
            executor.shutdown()
            assertFalse(executor.isTerminated)
            assertEquals(20, executor.queue.size)
            try {
                executor.execute { fail("Work submitted after shutdown must be rejected") }
                fail("Expected rejection after shutdown")
            } catch (_: RejectedExecutionException) {
                // The standard executor rejection policy is unchanged.
            }
            release.countDown()
            assertTrue(executor.awaitTermination(5, SECONDS))
            first.get(5, SECONDS)
            queued.forEach { it.get(5, SECONDS) }
            assertEquals(21, completed.get())
        } finally {
            release.countDown()
            close(executor)
        }
    }

    @Test fun idleWorkerRetiresAndLaterTaskRunsExactlyOnceWithSuppliedFactory() {
        val created = LinkedBlockingQueue<Thread>()
        val executor = idleUiExecutor(keepAlive = 20, timeUnit = MILLISECONDS) { task ->
            Thread(task, "injector-theme").apply {
                isDaemon = true
                created.add(this)
            }
        }
        val executions = AtomicInteger()
        try {
            val first = executor.submit<Thread> { Thread.currentThread() }.get(5, SECONDS)
            assertSame(first, created.poll(5, SECONDS))
            assertTrue(first.isDaemon)
            assertEquals("injector-theme", first.name)
            // Join observes actual retirement; no fixed sleep or assumed scheduling window.
            first.join(SECONDS.toMillis(5))
            assertFalse("Idle worker should retire while the executor remains open", first.isAlive)
            assertEquals(0, executor.poolSize)
            assertFalse(executor.isShutdown)

            val next = executor.submit<Thread> {
                executions.incrementAndGet()
                Thread.currentThread()
            }.get(5, SECONDS)
            assertNotSame(first, next)
            assertSame(next, created.poll(5, SECONDS))
            assertTrue(next.isDaemon)
            assertEquals("injector-theme", next.name)
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, SECONDS))
            assertEquals(1, executions.get())
            assertTrue(created.isEmpty())
        } finally {
            close(executor)
        }
    }

    private fun close(executor: ThreadPoolExecutor) {
        executor.shutdownNow()
        assertTrue("Test executor should terminate", executor.awaitTermination(5, SECONDS))
    }
}
