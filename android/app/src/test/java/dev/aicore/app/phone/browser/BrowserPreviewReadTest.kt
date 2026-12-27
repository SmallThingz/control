package dev.aicore.app.phone.browser

import java.util.ArrayDeque
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class BrowserPreviewReadTest {
    private val worker = ArrayDeque<Runnable>()
    private val ui = ArrayDeque<Runnable>()
    private val executor = Executor(worker::addLast)
    private val decoded = mutableListOf<String>()
    private val discarded = mutableListOf<String>()
    private val delivered = mutableListOf<String?>()

    private fun queue(lease: BrowserPreviewReadLease, id: String, duringDecode: () -> Unit = {},
        postAccepted: Boolean = true) = queueBrowserPreviewRead(executor, lease, decode = {
        decoded.add(id)
        duringDecode()
        id
    }, post = {
        if (postAccepted) ui.addLast(it)
        postAccepted
    }, discard = { discarded.add(it) }, deliver = { delivered.add(it) })

    private fun drainWorker() { while (worker.isNotEmpty()) worker.removeFirst().run() }
    private fun drainUi() { while (ui.isNotEmpty()) ui.removeFirst().run() }

    @Test fun retiredBatchDoesNotReadQueuedFilesOrDelayCurrentBatchWithDecodes() {
        val owner = BrowserPreviewReadOwner()
        val old = checkNotNull(owner.begin())
        repeat(16) { queue(old, "old$it") }
        assertNull(owner.begin()) // repeated presentation cannot enqueue a second batch
        owner.retire()
        queue(old, "rejected-before-enqueue")
        assertEquals(16, worker.size)

        val current = checkNotNull(owner.begin())
        assertTrue(owner.owns(current))
        assertFalse(owner.owns(old))
        old.retire() // stale retirement must never cancel a newer batch
        queue(current, "new")
        drainWorker()
        drainUi()
        assertEquals(listOf("new"), decoded)
        assertEquals(listOf("new"), delivered)
        assertTrue(discarded.isEmpty())
    }

    @Test fun retiringDuringDecodeOrBeforeMainDeliveryReleasesOnlyUnpublishedResults() {
        val during = BrowserPreviewReadLease()
        queue(during, "during", duringDecode = { during.retire() })
        drainWorker()
        assertEquals(listOf("during"), discarded)
        assertTrue(ui.isEmpty())

        val beforeDelivery = BrowserPreviewReadLease()
        queue(beforeDelivery, "pending")
        drainWorker()
        beforeDelivery.retire()
        drainUi()
        assertEquals(listOf("during", "pending"), discarded)
        assertTrue(delivered.isEmpty())

        val current = BrowserPreviewReadLease()
        queue(current, "published")
        drainWorker()
        drainUi()
        current.retire()
        assertEquals(listOf("published"), delivered)
        assertEquals(listOf("during", "pending"), discarded)
    }

    @Test fun failedUiPostReleasesTheUnpublishedResultExactlyOnce() {
        queue(BrowserPreviewReadLease(), "rejected", postAccepted = false)
        drainWorker()
        drainUi()
        assertEquals(listOf("rejected"), discarded)
        assertTrue(delivered.isEmpty())
    }
}
