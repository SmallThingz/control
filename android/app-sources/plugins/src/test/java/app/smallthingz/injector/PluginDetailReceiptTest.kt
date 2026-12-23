package app.smallthingz.injector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginDetailReceiptTest {
    private fun receipt(key: String, status: String) = PluginReceipt(key, "plugin", "run", status, status)

    @Test fun lateSubmissionDoesNotEraseCompletionOrWaiting() {
        for (status in listOf("success", "fail", "cancelled", "unknown", "waiting")) {
            assertFalse(status, acceptDetailReceipt(receipt("a", status), receipt("a", "running")))
        }
    }

    @Test fun completionAndWaitingResolutionReplaceRunningState() {
        assertTrue(acceptDetailReceipt(receipt("a", "running"), receipt("a", "success")))
        assertTrue(acceptDetailReceipt(receipt("a", "running"), receipt("a", "fail")))
        assertTrue(acceptDetailReceipt(receipt("a", "waiting"), receipt("a", "success")))
    }

    @Test fun newRequestCanStartAfterPreviousCompletion() {
        assertTrue(acceptDetailReceipt(null, receipt("a", "running")))
        assertTrue(acceptDetailReceipt(receipt("a", "success"), receipt("b", "running")))
    }

    @Test fun rootProbeMayResumeWaitingButCannotUndoCompletion() {
        assertTrue(acceptDetailReceipt(receipt("a", "waiting"), receipt("a", "running"), freshSnapshot = true))
        assertFalse(acceptDetailReceipt(receipt("a", "success"), receipt("a", "running"), freshSnapshot = true))
    }
    @Test fun durableRevisionsRejectOldRequestsAndLateSnapshots() {
        val waiting = receipt("a", "waiting").copy(revision = 2)
        val running = receipt("a", "running").copy(revision = 3)
        val finished = receipt("a", "success").copy(revision = 4)
        val newer = receipt("b", "running").copy(revision = 5)
        assertTrue(acceptDetailReceipt(waiting, running))
        assertTrue(acceptDetailReceipt(running, finished))
        assertFalse(acceptDetailReceipt(finished, waiting, freshSnapshot = true))
        assertFalse(acceptDetailReceipt(finished, finished))
        assertFalse(acceptDetailReceipt(newer, finished))
        assertFalse(acceptDetailReceipt(finished, receipt("a", "running")))
    }

    @Test fun lateWaitingCannotReplaceFinalUnknownEvenWithoutRevision() {
        assertFalse(acceptDetailReceipt(receipt("a", "unknown"), receipt("a", "waiting"), freshSnapshot = true))
    }
}
