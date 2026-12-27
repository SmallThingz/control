package dev.aicore.app.phone

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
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

    @Test fun operationIdentitySurvivesDuplicateRefreshAndRetiresWithExactDelivery() {
        val delivery = OwnerQueue()
        val reads = AtomicInteger()
        val published = mutableListOf<Int>()
        val owner = PhoneMcpProviderDiscovery(delivery, read = { reads.incrementAndGet() },
            onResult = { published += it.getOrThrow() })
        try {
            assertNull(owner.activeOperationId)
            owner.refresh()
            val first = requireNotNull(owner.activeOperationId)
            val oldDelivery = delivery.next()
            owner.refresh()
            assertEquals(first, owner.activeOperationId)
            owner.refresh(force = true)
            val second = requireNotNull(owner.activeOperationId)
            assertNotEquals(first, second)
            oldDelivery.run()
            assertEquals(second, owner.activeOperationId)
            assertTrue(published.isEmpty())
            delivery.next().run()
            assertNull(owner.activeOperationId)
            assertEquals(listOf(2), published)
            owner.refresh()
            assertTrue(owner.activeOperationId != null)
            val invalidated = delivery.next()
            owner.invalidate()
            assertNull(owner.activeOperationId)
            invalidated.run()
            assertEquals(listOf(2), published)
        } finally {
            owner.close()
            assertNull(owner.activeOperationId)
        }
    }

    @Test fun presentationNeverInventsBusyAndRetainsEmptyAndFailureGuidance() {
        fun status(phase: PhoneMcpDiscoveryPhase, id: Long?, shown: Boolean, empty: Boolean) =
            phoneMcpDiscoveryPresentation(phase, id, shown, empty)
        assertEquals(PhoneMcpDiscoveryPresentation.None, status(PhoneMcpDiscoveryPhase.INITIAL, null, true, true))
        assertEquals(PhoneMcpDiscoveryPresentation.None, status(PhoneMcpDiscoveryPhase.INITIAL, 4, false, true))
        assertEquals(PhoneMcpDiscoveryPresentation.Busy(4), status(PhoneMcpDiscoveryPhase.INITIAL, 4, true, true))
        assertEquals(PhoneMcpDiscoveryPresentation.Unavailable, status(PhoneMcpDiscoveryPhase.UNAVAILABLE, 4, true, true))
        assertEquals(PhoneMcpDiscoveryPresentation.Empty, status(PhoneMcpDiscoveryPhase.READY, null, true, true))
        assertEquals(PhoneMcpDiscoveryPresentation.None, status(PhoneMcpDiscoveryPhase.READY, null, true, false))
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

class PhoneMcpProviderDiscoveryTest {
    @Test fun blockedDiscoveryDoesNotDelayCredentialReadOrConsumeItsPendingDraft() {
        val delivery = OwnerQueue()
        val discoveryEntered = CountDownLatch(1)
        val releaseDiscovery = CountDownLatch(1)
        val providers = mutableListOf<String>()
        val discovery = PhoneMcpProviderDiscovery(delivery, read = {
            discoveryEntered.countDown()
            releaseDiscovery.await()
            "discovered"
        }, onResult = { providers += it.getOrThrow() })
        val credentialWorker = Executors.newSingleThreadExecutor()
        try {
            val edits = mapOf(TunnelProvider.CHATGPT to listOf("draft-id", " draft-key "))
            val restoration = PhoneTunnelDraftRestoration().apply { restore(TunnelProvider.CHATGPT, edits) }
            val revision = restoration.beginRead()
            discovery.refresh()
            assertTrue(discoveryEntered.await(5, SECONDS))

            // Same serial-worker shape as PhoneActivity's existing credential/consent worker.
            // This must complete while the production discovery worker is still blocked.
            val stored = credentialWorker.submit<Map<TunnelProvider, List<String>>> {
                mapOf(TunnelProvider.CHATGPT to listOf("saved-id", "saved-key"))
            }.get(5, SECONDS)
            assertEquals(1L, releaseDiscovery.count)
            assertTrue(providers.isEmpty())
            assertTrue(restoration.awaitingStorage) // Only accepted credential delivery clears loading.
            val pending = requireNotNull(restoration.reconcile(revision, succeeded = true))
            assertEquals(edits, stored + pending.credentials)
            assertFalse(restoration.awaitingStorage)

            releaseDiscovery.countDown()
            delivery.next().run()
            assertEquals(listOf("discovered"), providers) // Discovery still completes normally.
            assertFalse(restoration.awaitingStorage)
        } finally {
            releaseDiscovery.countDown()
            discovery.close()
            credentialWorker.shutdownNow()
        }
    }

    @Test fun refreshCoalescesAndForcedRefreshRetiresQueuedAndRunningResults() {
        val delivery = OwnerQueue()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        val published = mutableListOf<Int>()
        val discovery = PhoneMcpProviderDiscovery(delivery, read = {
            val value = reads.incrementAndGet()
            if (value == 1) { entered.countDown(); release.await() }
            value
        }, onResult = { published += it.getOrThrow() })
        try {
            discovery.refresh()
            assertTrue(entered.await(5, SECONDS))
            repeat(3) { discovery.refresh() }
            discovery.refresh(force = true)
            discovery.refresh(force = true)
            assertEquals(1, reads.get())
            release.countDown()
            val oldResult = delivery.next()
            val latestResult = delivery.next()
            latestResult.run()
            oldResult.run()
            assertEquals(listOf(2), published)
            assertEquals(2, reads.get()) // Superseded queued discovery never queries providers.
        } finally {
            release.countDown()
            discovery.close()
        }
    }

    @Test fun leavingSettingsAndClosingOwnerRejectAlreadyPostedResults() {
        val delivery = OwnerQueue()
        val reads = AtomicInteger()
        val published = mutableListOf<Int>()
        val discovery = PhoneMcpProviderDiscovery(delivery, read = { reads.incrementAndGet() },
            onResult = { published += it.getOrThrow() })
        try {
            discovery.refresh()
            val leftOwnerResult = delivery.next()
            discovery.invalidate()
            leftOwnerResult.run()
            assertTrue(published.isEmpty())

            discovery.refresh()
            val closedOwnerResult = delivery.next()
            discovery.close()
            closedOwnerResult.run()
            discovery.refresh(force = true)
            assertTrue(published.isEmpty())
            assertEquals(2, reads.get())
        } finally { discovery.close() }
    }

    @Test fun failedDiscoveryPublishesFailureAndAllowsRetry() {
        val delivery = OwnerQueue()
        val reads = AtomicInteger()
        val results = mutableListOf<Result<String>>()
        val unavailable = IllegalStateException("unavailable")
        val discovery = PhoneMcpProviderDiscovery(delivery, read = {
            if (reads.incrementAndGet() == 1) throw unavailable
            "available"
        }, onResult = { results += it })
        try {
            discovery.refresh()
            delivery.next().run()
            assertEquals(unavailable, results.single().exceptionOrNull())
            discovery.refresh()
            delivery.next().run()
            assertEquals("available", results.last().getOrThrow())
        } finally { discovery.close() }
    }

    private class OwnerQueue : Executor {
        private val tasks = LinkedBlockingQueue<Runnable>()
        override fun execute(command: Runnable) { tasks.add(command) }
        fun next(): Runnable = tasks.poll(5, SECONDS) ?: throw AssertionError("Missing discovery delivery")
    }
}
