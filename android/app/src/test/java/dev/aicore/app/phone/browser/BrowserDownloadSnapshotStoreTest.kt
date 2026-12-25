package dev.aicore.app.phone.browser

import smallthingz.ui.reverb.ReverbDownloadAction
import smallthingz.ui.reverb.ReverbDownloadRow
import smallthingz.ui.reverb.ReverbDownloadState
import org.junit.Assert.*
import org.junit.Test

class BrowserDownloadSnapshotStoreTest {
    private class Clock {
        var now = 0L
        var pending: Pair<Runnable, Long>? = null
        fun store() = BrowserDownloadSnapshotStore({}, { now }, { r, delay ->
            check(pending == null); pending = r to (now + delay)
        }, { r -> if (pending?.first === r) pending = null })
        fun advance(time: Long) {
            now = time
            pending?.takeIf { it.second <= now }?.let { pending = null; it.first.run() }
        }
    }
    private fun row(revision: Long, bytes: Long, state: ReverbDownloadState, pause: Boolean = false) =
        ReverbDownloadRow("fixture", revision, "file.bin", bytes, 100, state, state.name, "$bytes", pauseEligible = pause)

    @Test fun progressCoalescesWithoutPollingAndStructuralEventsRetireStaleActions() {
        val clock = Clock()
        val store = clock.store()
        val delivered = mutableListOf<List<ReverbDownloadRow>>()
        val subscription = store.observe { delivered += it }
        assertTrue(store.update(row(1,0,ReverbDownloadState.QUEUED)))
        assertTrue(store.update(row(2,0,ReverbDownloadState.ACTIVE,true)))
        assertEquals(ReverbDownloadAction.PAUSE, store.admitAction("fixture",2,ReverbDownloadAction.PAUSE)?.actions()?.first())
        for (i in 1L..5L) assertTrue(store.update(row(2,i,ReverbDownloadState.ACTIVE,true)))
        assertNotNull(clock.pending)
        assertEquals(0L, delivered.last().single().bytes)
        clock.advance(499)
        assertEquals(0L, delivered.last().single().bytes)
        clock.advance(500)
        assertEquals(5L, delivered.last().single().bytes)
        assertNull(clock.pending)
        assertTrue(store.update(row(2,6,ReverbDownloadState.ACTIVE,true)))
        assertFalse(store.update(row(2,4,ReverbDownloadState.ACTIVE,true)))
        assertFalse(store.update(row(2,6,ReverbDownloadState.PAUSED)))
        assertTrue(store.update(row(3,6,ReverbDownloadState.PAUSED)))
        assertNull(clock.pending)
        assertNull(store.admitAction("fixture",2,ReverbDownloadAction.PAUSE))
        assertFalse(store.removeRow("fixture",3))
        assertTrue(store.update(row(4,6,ReverbDownloadState.CANCELLED)))
        assertTrue(store.removeRow("fixture",4))
        assertTrue(delivered.last().isEmpty())
        store.update(row(5,0,ReverbDownloadState.ACTIVE))
        store.update(row(5,1,ReverbDownloadState.ACTIVE))
        subscription.close()
        assertNull(clock.pending)
        val before = delivered.size
        clock.advance(50_000)
        assertEquals(before, delivered.size)
    }

    @Test fun actionClaimsRetireBeforeReentrantObserversAndOldProgress() {
        val store = Clock().store()
        assertTrue(store.update(row(1, 0, ReverbDownloadState.ACTIVE, true)))
        var observedWorking = false
        val subscription = store.observe { rows ->
            if (rows.singleOrNull()?.state == ReverbDownloadState.WORKING) {
                observedWorking = true
                assertNull(store.admitAction("fixture", 1, ReverbDownloadAction.CANCEL))
                assertNull(store.admitAction("fixture", 2, ReverbDownloadAction.CANCEL))
                assertNull(store.consumeAction("fixture", 1, ReverbDownloadAction.PAUSE, "stale"))
            }
        }
        val claim = store.consumeAction("fixture", 1, ReverbDownloadAction.PAUSE, "Working")!!
        assertTrue(observedWorking)
        assertEquals(2L, claim.revision)
        assertTrue(claim.actions().isEmpty())
        assertFalse(store.update(row(1, 50, ReverbDownloadState.ACTIVE, true)))
        assertTrue(store.update(row(3, 0, ReverbDownloadState.PAUSED)))
        assertFalse(store.finishRemoval(claim))
        assertTrue(store.update(row(4, 0, ReverbDownloadState.CANCELLED)))
        val remove = store.consumeAction("fixture", 4, ReverbDownloadAction.REMOVE, "Working")!!
        assertTrue(store.finishRemoval(remove))
        assertNull(store.current("fixture"))
        assertFalse(store.finishRemoval(remove))
        subscription.close()
    }

}
