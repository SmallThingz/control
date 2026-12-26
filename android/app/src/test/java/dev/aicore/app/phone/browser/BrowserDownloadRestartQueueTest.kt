package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserDownloadRestartQueueTest {
    private val cleared = BrowserPartialResult(BrowserPartialState.CANCELLED, null)
    private val receipt = BrowserPartialReceipt("00000000-0000-4000-8000-000000000001", 7,
        "a".repeat(64), "b".repeat(64), "\"fixture\"", 6, 3, "fixture.bin", "application/octet-stream")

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
