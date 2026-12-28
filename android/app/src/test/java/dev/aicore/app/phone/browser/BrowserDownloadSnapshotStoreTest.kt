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

    @Test fun synchronousObserverReplacingWorkingRowRetiresExactActionClaim() {
        val store = Clock().store()
        assertTrue(store.update(row(1, 0, ReverbDownloadState.ACTIVE, true)))
        val observer = store.observe { rows ->
            if (rows.singleOrNull()?.state == ReverbDownloadState.WORKING) {
                assertTrue(store.update(row(3, 0, ReverbDownloadState.PAUSED)))
            }
        }
        assertNull(store.consumeAction("fixture", 1, ReverbDownloadAction.PAUSE, "Working"))
        assertEquals(3L, store.current("fixture")!!.revision)
        assertEquals(ReverbDownloadState.PAUSED, store.current("fixture")!!.state)
        observer.close()
    }

    @Test fun recoveryFailureCanOnlyExplicitlyRetryItsExactSentinelAndRetainsCapacity() {
        val gate = BrowserDownloadRecoveryGate()
        val initial = gate.beginInitial()!!
        assertNull(gate.beginInitial())
        assertEquals(48, gate.normalJobLimit(64, 16))
        assertTrue(gate.fail(initial, 12))
        assertFalse(gate.completed)
        assertNull(gate.beginInitial()) // ordinary reopen/enqueue never retries
        assertNull(gate.beginRetry(13)) // unrelated uncertain row cannot retry
        assertEquals(48, gate.normalJobLimit(64, 16))
        val retry = gate.beginRetry(12)!!
        assertNull(gate.beginRetry(12))
        assertFalse(gate.complete(initial)) // stale completion cannot publish duplicate jobs
        assertFalse(gate.fail(initial, 12))
        assertFalse(gate.fail(retry, 13))
        assertTrue(gate.fail(retry, 12)) // retain the exact same sentinel on failure
        assertEquals(48, gate.normalJobLimit(64, 16))
        val success = gate.beginRetry(12)!!
        assertFalse(gate.isCurrent(retry))
        assertEquals(48, gate.normalJobLimit(64, 16)) // reserve through publication
        assertTrue(gate.complete(success))
        assertTrue(gate.completed)
        assertEquals(64, gate.normalJobLimit(64, 16))
        assertNull(gate.beginRetry(12))
        assertNull(gate.beginInitial())
        assertFalse(gate.complete(success))
    }

    @Test fun recoveryReviewStartsOnlyTheExactRetryAndNeverAnnouncesPrematureFailure() {
        val gate = BrowserDownloadRecoveryGate()
        val initial = gate.beginInitial()!!
        assertTrue(gate.fail(initial, 12))
        var guidance = 0
        var retry: BrowserDownloadRecoveryGate.Attempt? = null
        assertTrue(gate.review(13, retry = { fail("Ordinary uncertain row started recovery") },
            guidance = { guidance++; true }))
        assertEquals(1, guidance)
        assertTrue(gate.review(12, retry = { retry = it }, guidance = { fail("Recovery announced failure"); false }))
        assertEquals(12, retry!!.retryId)
        assertEquals(1, guidance)
        assertTrue(gate.complete(retry!!))
        assertTrue(gate.review(14, retry = { fail("Completed recovery restarted") }, guidance = { guidance++; true }))
        assertEquals(2, guidance)
    }

    @Test fun retiredReviewOwnerCannotPresentStorageGuidance() {
        var current = true
        var shown = 0
        showBrowserDownloadReviewGuidance({ current }) { shown++ }
        current = false
        showBrowserDownloadReviewGuidance({ current }) { shown++ }
        assertEquals(1, shown)
    }

    @Test fun workingClaimCannotBeRemovedByAnEqualButDifferentRow() {
        val store = Clock().store()
        assertTrue(store.update(row(1, 0, ReverbDownloadState.CANCELLED)))
        val claim = store.consumeAction("fixture", 1, ReverbDownloadAction.REMOVE, "Working")!!
        assertFalse(store.finishRemoval(claim.copy()))
        assertTrue(store.finishRemoval(claim))
    }

    @Test fun recoveryRetryRetiresOnlyItsSentinelAndPublishesOneResult() {
        val store = Clock().store()
        val gate = BrowserDownloadRecoveryGate()
        val initial = gate.beginInitial()!!
        assertTrue(gate.fail(initial, 12))
        assertTrue(store.update(row(0, 0, ReverbDownloadState.STORAGE_UNCERTAIN).copy(id = "12")))
        val claim = store.consumeAction("12", 0, ReverbDownloadAction.REVIEW, "Working")!!
        val retry = gate.beginRetry(12)!!
        assertNull(store.consumeAction("12", 0, ReverbDownloadAction.REVIEW, "stale"))
        assertNull(gate.beginRetry(12))
        assertFalse(gate.isCurrent(initial))
        assertTrue(gate.isCurrent(retry))
        assertTrue(store.finishRemoval(claim))
        assertTrue(store.update(row(0, 10, ReverbDownloadState.WAITING_LINK).copy(id = "13")))
        assertEquals(48, gate.normalJobLimit(64, 16))
        assertTrue(gate.complete(retry))
        assertNull(store.current("12"))
        assertEquals(ReverbDownloadState.WAITING_LINK, store.current("13")!!.state)
        assertFalse(gate.isCurrent(retry))
        assertNull(gate.beginRetry(12))
        assertEquals(64, gate.normalJobLimit(64, 16))
    }

    private fun waiting(store: BrowserDownloadSnapshotStore, id: String, revision: Long): ReverbDownloadRow =
        row(revision, 10, ReverbDownloadState.WAITING_LINK).copy(id = id).also { assertTrue(store.update(it)) }

    @Test fun readmitSelectionDoesNotInterceptForeignBrowserOrExternalOwner() {
        val store = Clock().store()
        val a = BrowserDownloadReadmitOwner()
        val b = BrowserDownloadReadmitOwner()
        val selected = waiting(store, "a", 1)
        assertTrue(store.armReadmit(a, selected))
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(b) { error("foreign owner predicate invoked") })
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(null) { error("external owner predicate invoked") })
        assertEquals(BrowserDownloadReadmit.Admitted(selected), store.takeReadmit(a) { it === selected })
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(a) { error("replayed selection") })
    }

    @Test fun independentSelectionsAndSameOwnerWrongLinkAreOneShot() {
        val store = Clock().store()
        val a = BrowserDownloadReadmitOwner()
        val b = BrowserDownloadReadmitOwner()
        val first = waiting(store, "a", 1)
        val second = waiting(store, "b", 1)
        assertTrue(store.armReadmit(a, first))
        assertTrue(store.armReadmit(b, second))
        assertEquals(BrowserDownloadReadmit.Mismatch, store.takeReadmit(a) { row ->
            assertSame(first, row)
            false
        })
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(a) { error("wrong link replayed") })
        assertEquals(BrowserDownloadReadmit.Admitted(second), store.takeReadmit(b) { it === second })
    }

    @Test fun rowReplacementRetiresClaimBeforeObserversAndRequiresExactNewRow() {
        val store = Clock().store()
        val a = BrowserDownloadReadmitOwner()
        val b = BrowserDownloadReadmitOwner()
        val initial = waiting(store, "a", 1)
        assertFalse(store.armReadmit(a, initial.copy()))
        assertTrue(store.armReadmit(a, initial))
        var observedWorking = false
        val observer = store.observe { rows ->
            if (rows.singleOrNull()?.state == ReverbDownloadState.WORKING) {
                observedWorking = true
                assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(a) { error("old revision admitted") })
            }
        }
        val claim = store.consumeAction("a", 1, ReverbDownloadAction.READMIT_LINK, "Working")!!
        assertTrue(observedWorking)
        val replacement = waiting(store, "a", claim.revision + 1)
        assertFalse(store.armReadmit(a, initial))
        assertTrue(store.armReadmit(b, replacement))
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(a) { error("old owner admitted") })
        assertEquals(BrowserDownloadReadmit.Admitted(replacement), store.takeReadmit(b) { true })
        observer.close()
    }

    @Test fun managerRearmReplacesOnlyItsOwnSelectionAndRetiredManagerCannotRearm() {
        val store = Clock().store()
        val a = BrowserDownloadReadmitOwner()
        val b = BrowserDownloadReadmitOwner()
        val c = BrowserDownloadReadmitOwner()
        val first = waiting(store, "a", 1)
        val second = waiting(store, "b", 1)
        val third = waiting(store, "c", 1)
        assertTrue(store.armReadmit(a, first))
        assertTrue(store.armReadmit(b, second))
        assertTrue(store.armReadmit(a, third))
        // The abandoned first row remains available, not globally owned.
        assertTrue(store.armReadmit(c, first))
        store.retireReadmitOwner(a)
        assertFalse(store.armReadmit(a, third))
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(a) { error("disposed manager admitted") })
        assertEquals(BrowserDownloadReadmit.Admitted(second), store.takeReadmit(b) { true })
        assertEquals(BrowserDownloadReadmit.Admitted(first), store.takeReadmit(c) { true })
        val recreated = BrowserDownloadReadmitOwner()
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(recreated) { error("retired manager claim transferred") })
        assertTrue(store.armReadmit(recreated, third))
    }

    @Test fun sameRowHasOnlyOneOwnerAndRemovalOrStaleHostCannotReplay() {
        val store = Clock().store()
        val a = BrowserDownloadReadmitOwner()
        val b = BrowserDownloadReadmitOwner()
        val selected = waiting(store, "a", 1)
        assertTrue(store.armReadmit(a, selected))
        assertTrue(store.armReadmit(b, selected))
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(a) { error("superseded row owner") })
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(b) { null }) // host job no longer owns receipt
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(b) { error("stale host replayed") })
        assertTrue(store.armReadmit(b, selected))
        assertTrue(store.update(row(2, 10, ReverbDownloadState.CANCELLED).copy(id = "a")))
        assertTrue(store.removeRow("a", 2))
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(b) { error("removed row admitted") })
        val sameId = waiting(store, "a", 3)
        assertFalse(store.armReadmit(b, selected))
        assertTrue(store.armReadmit(b, sameId))
        assertEquals(BrowserDownloadReadmit.Admitted(sameId), store.takeReadmit(b) { true })
    }

    @Test fun reentrantHostReplacementOrDisposalRetiresClaimBeforeAdmission() {
        val store = Clock().store()
        val a = BrowserDownloadReadmitOwner()
        val first = waiting(store, "a", 1)
        assertTrue(store.armReadmit(a, first))
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(a) {
            waiting(store, "a", 2)
            true
        })
        val second = store.current("a")!!
        assertTrue(store.armReadmit(a, second))
        assertEquals(BrowserDownloadReadmit.None, store.takeReadmit(a) {
            store.retireReadmitOwner(a)
            true
        })
        assertFalse(store.armReadmit(a, second))
    }

}
