package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserDownloadRestartQueueTest {
    private val cleared = BrowserPartialResult(BrowserPartialState.CANCELLED, null)
    private val receipt = BrowserPartialReceipt("00000000-0000-4000-8000-000000000001", 7,
        "a".repeat(64), "b".repeat(64), "\"fixture\"", 6, 3, "fixture.bin", "application/octet-stream")

    @Test fun initialForegroundNotificationUsesDurableResumeCheckpointBeforeNetworkProgress() {
        val initial = BrowserDownloadNotificationProgress.initial(receipt)
        assertEquals(3L, initial.copied)
        assertEquals(6L, initial.total)
        assertEquals(50, initial.percent)
        assertFalse(initial.indeterminate(stopping = false))

        val subsequent = BrowserDownloadNotificationProgress(4, 6)
        assertEquals(66, subsequent.percent)
        assertFalse(subsequent.indeterminate(stopping = false))
        // Existing stopped/cancelled notification semantics remain unchanged.
        assertTrue(initial.indeterminate(stopping = true))
    }

    @Test fun initialForegroundNotificationDistinguishesFreshFromKnownZeroAndComplete() {
        val fresh = BrowserDownloadNotificationProgress.initial(null)
        assertEquals(0L, fresh.copied)
        assertEquals(-1L, fresh.total)
        assertEquals(0, fresh.percent)
        assertTrue(fresh.indeterminate(stopping = false))

        val zero = BrowserDownloadNotificationProgress.initial(receipt.copy(committed = 0))
        assertEquals(0, zero.percent)
        assertFalse(zero.indeterminate(stopping = false))
        val full = BrowserDownloadNotificationProgress.initial(receipt.advanced(receipt.total))
        assertEquals(100, full.percent)
        assertFalse(full.indeterminate(stopping = false))
    }

    @Test fun rejectedForegroundStartKeepsExactDurablePartialAvailableForResume() {
        // Android can deny startForegroundService before a resumed worker
        // exists. The already-durable prefix must not become restart/discard-only.
        val failed = browserDownloadStartFailureSettlement(receipt)
        assertEquals(BrowserPartialState.INTERRUPTED, failed.state)
        assertSame(receipt, failed.receipt)
        assertEquals(3L, failed.receipt!!.committed)
        assertFalse(failed.absentOnly)
    }

    @Test fun rejectedForegroundStartWithoutPartialStillRequiresFreshRestart() {
        val failed = browserDownloadStartFailureSettlement(null)
        assertEquals(BrowserPartialState.RESTART_ONLY, failed.state)
        assertNull(failed.receipt)
        assertFalse(failed.absentOnly)
    }

    @Test fun serviceRetirementBeforeWorkerDoesNotEraseFreshQueuedRequest() {
        val interrupted = browserQueuedRetirementSettlement(null, explicitlyCancelled = false)
        assertEquals(BrowserPartialState.RESTART_ONLY, interrupted.state)
        assertNull(interrupted.receipt)
        val cancelled = browserQueuedRetirementSettlement(null, explicitlyCancelled = true)
        assertEquals(BrowserPartialState.CANCELLED, cancelled.state)
        assertNull(cancelled.receipt)
    }

    @Test fun queuedRetirementNeverClaimsAnOwnedReceiptWasDiscarded() {
        for (explicitCancel in listOf(false, true)) {
            val interrupted = browserQueuedRetirementSettlement(receipt, explicitlyCancelled = explicitCancel)
            assertEquals(BrowserPartialState.INTERRUPTED, interrupted.state)
            assertSame(receipt, interrupted.receipt)
            assertEquals(3L, interrupted.receipt!!.committed)
            assertFalse(interrupted.absentOnly)
        }
    }

    @Test fun successfulDiscardWhenQueueFilledKeepsFreshRestartAvailable() {
        // The queue initially had room when Restart was claimed; intervening
        // downloads can fill it before the worker's discard completion.
        val deferred = browserDiscardRestartSettlement(cleared, restart = true,
            requestAvailable = true, queueHasCapacity = false)
        assertEquals(BrowserPartialState.RESTART_ONLY, deferred?.state)
        assertNull(deferred?.receipt)
        assertFalse(deferred!!.absentOnly)
        // With free capacity a confirmed retirement can admit a fresh attempt.
        assertNull(browserDiscardRestartSettlement(cleared, restart = true,
            requestAvailable = true, queueHasCapacity = true))
    }

    @Test fun explicitDiscardAndUnavailableRequestStillSettleWithoutQueue() {
        for (hasCapacity in listOf(false, true)) {
            assertSame(cleared, browserDiscardRestartSettlement(cleared, restart = false,
                requestAvailable = true, queueHasCapacity = hasCapacity))
            assertSame(cleared, browserDiscardRestartSettlement(cleared, restart = true,
                requestAvailable = false, queueHasCapacity = hasCapacity))
        }
    }

    @Test fun uncertaintyOrBusyNeverRetiresReceiptOrStartsFreshTransfer() {
        for (state in listOf(BrowserPartialState.STORAGE_UNCERTAIN, BrowserPartialState.BUSY)) {
            val outcome = BrowserPartialResult(state, receipt)
            for (hasCapacity in listOf(false, true)) {
                assertSame(outcome, browserDiscardRestartSettlement(outcome, restart = true,
                    requestAvailable = true, queueHasCapacity = hasCapacity))
            }
        }
        val inconsistent = BrowserPartialResult(BrowserPartialState.CANCELLED, receipt)
        assertSame(inconsistent, browserDiscardRestartSettlement(inconsistent, restart = true,
            requestAvailable = true, queueHasCapacity = true))
    }
}
