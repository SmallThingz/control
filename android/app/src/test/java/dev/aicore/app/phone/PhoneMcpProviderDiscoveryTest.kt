package dev.aicore.app.phone

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
