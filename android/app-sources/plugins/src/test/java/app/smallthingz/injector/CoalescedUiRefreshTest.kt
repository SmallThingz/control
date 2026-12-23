package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Test

class CoalescedUiRefreshTest {
    @Test fun lifecycleBurstReadsLatestStateOnce() {
        val queue = mutableListOf<Runnable>()
        var state = "initial"
        val reads = mutableListOf<String>()
        val refresh = CoalescedUiRefresh({ queue.add(it) }, { queue.remove(it) }) { reads += state }
        repeat(4) { refresh.request() }
        state = "latest provider result"
        assertEquals(1, queue.size)
        queue.removeAt(0).run()
        assertEquals(listOf(state), reads)
        state = "subsequent result"
        refresh.request()
        queue.removeAt(0).run()
        assertEquals(listOf("latest provider result", state), reads)
    }

    @Test fun pauseCancelsAndOldCallbackCannotConsumeResumeRefresh() {
        val queue = mutableListOf<Runnable>()
        var reads = 0
        val refresh = CoalescedUiRefresh({ queue.add(it) }, { queue.remove(it) }) { reads++ }
        refresh.request()
        val stale = queue.single()
        refresh.cancel()
        assertEquals(0, queue.size)
        refresh.request()
        stale.run()
        assertEquals(0, reads)
        queue.removeAt(0).run()
        assertEquals(1, reads)
    }

    @Test fun observationDuringRefreshSchedulesAnotherFreshRead() {
        val queue = mutableListOf<Runnable>()
        var reads = 0
        lateinit var refresh: CoalescedUiRefresh
        refresh = CoalescedUiRefresh({ queue.add(it) }, { queue.remove(it) }) {
            reads++
            if (reads == 1) refresh.request()
        }
        refresh.request()
        queue.removeAt(0).run()
        assertEquals(1, queue.size)
        queue.removeAt(0).run()
        assertEquals(2, reads)
    }
}
