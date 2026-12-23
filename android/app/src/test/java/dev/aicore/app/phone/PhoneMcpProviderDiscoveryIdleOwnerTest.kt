package dev.aicore.app.phone

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the actual discovery owner; no worker reflection or timeout overrides. */
class PhoneMcpProviderDiscoveryIdleOwnerTest {
    @Test fun idleOwnerReleasesItsNaturalThreadAndRefreshStartsAnother() {
        val delivery = OwnerQueue()
        val threads = ConcurrentLinkedQueue<Thread>()
        val published = mutableListOf<Thread>()
        val owner = PhoneMcpProviderDiscovery(delivery, read = {
            Thread.currentThread().also { threads.add(it) }
        }, onResult = { published += it.getOrThrow() })
        try {
            owner.refresh()
            delivery.next().run()
            val first = published.single()
            // Production's unchanged 15-second idle timeout; parent must fail this assertion.
            first.join(18_000)
            assertFalse("completed discovery retains an idle worker thread", first.isAlive)
            owner.refresh()
            delivery.next().run()
            assertEquals(2, published.size)
            assertNotSame("refresh must restart after natural idle exit", first, published.last())
        } finally {
            owner.close()
            assertThreadsExit(threads)
        }
    }

    @Test fun activeReadBeyondIdleTimeoutStaysSerialAndInvalidateRemovesQueuedRead() {
        val delivery = OwnerQueue()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val reads = AtomicInteger()
        val threads = ConcurrentLinkedQueue<Thread>()
        val events = CopyOnWriteArrayList<String>()
        val published = mutableListOf<Int>()
        val owner = PhoneMcpProviderDiscovery(delivery, read = {
            threads.add(Thread.currentThread())
            val value = reads.incrementAndGet()
            events.add("start-$value")
            if (value == 1) {
                entered.countDown()
                try { release.await() }
                catch (failure: InterruptedException) {
                    interrupted.countDown()
                    throw failure
                }
            }
            events.add("end-$value")
            value
        }, onResult = { published += it.getOrThrow() })
        try {
            owner.refresh()
            assertTrue(entered.await(5, SECONDS))
            owner.refresh(force = true)
            owner.invalidate() // Remove the queued replacement without interrupting the active read.
            owner.refresh()
            assertFalse("active discovery was interrupted by idle timeout or invalidate",
                interrupted.await(16_000, MILLISECONDS))
            assertEquals(1, reads.get())
            assertEquals(listOf("start-1"), events.toList())
            assertTrue(threads.first().isAlive)
            release.countDown()
            delivery.next().run() // Retired active result cannot publish.
            delivery.next().run()
            assertEquals(listOf(2), published)
            assertEquals(listOf("start-1", "end-1", "start-2", "end-2"), events.toList())
            assertEquals(2, reads.get()) // The invalidated queued read never entered its closure.
            assertEquals(1L, interrupted.count)
        } finally {
            release.countDown()
            owner.close()
            assertThreadsExit(threads)
        }
    }

    @Test fun closeInterruptsActiveReadAndRetiresQueuedReadAndLateDelivery() {
        val delivery = OwnerQueue()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val reads = AtomicInteger()
        val threads = ConcurrentLinkedQueue<Thread>()
        val published = mutableListOf<Result<Int>>()
        val owner = PhoneMcpProviderDiscovery(delivery, read = {
            threads.add(Thread.currentThread())
            val value = reads.incrementAndGet()
            entered.countDown()
            try { release.await() }
            catch (failure: InterruptedException) {
                interrupted.countDown()
                throw failure
            }
            value
        }, onResult = { published += it })
        try {
            owner.refresh()
            assertTrue(entered.await(5, SECONDS))
            owner.refresh(force = true)
            owner.close()
            assertTrue("close must retain shutdownNow interruption", interrupted.await(5, SECONDS))
            assertThreadsExit(threads)
            delivery.next().run()
            owner.refresh(force = true)
            assertEquals(1, reads.get())
            assertTrue(published.isEmpty())
            assertTrue(delivery.isEmpty())
        } finally {
            release.countDown()
            owner.close()
            assertThreadsExit(threads)
        }
    }

    private class OwnerQueue : Executor {
        private val tasks = LinkedBlockingQueue<Runnable>()
        override fun execute(command: Runnable) { tasks.add(command) }
        fun next(): Runnable = tasks.poll(5, SECONDS) ?: throw AssertionError("Missing owner delivery")
        fun isEmpty(): Boolean = tasks.isEmpty()
    }

    private fun assertThreadsExit(threads: Iterable<Thread>) {
        for (thread in threads.toSet()) {
            thread.join(5_000)
            assertFalse("closed discovery thread remains alive", thread.isAlive)
        }
    }
}
