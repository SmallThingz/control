package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginTileFeedbackTest {
    private val failure = PluginReceipt("tile/one", "fixture", "run", "fail",
        "Previously authorized root is unavailable.\nPRIVATE hook output", 12)
    private val current = PluginRuntimeState("fixture", "generation", true, failure)

    private fun feedback(receipt: PluginReceipt = failure, state: PluginRuntimeState = current,
                         reported: String? = null): String? =
        tileFailureSummary(receipt, state, "generation", reported, "Fallback", "Start denied", "Review unknown")

    @Test fun showsOnlyShortSummaryAndPreservesAppliedState() {
        assertEquals("Previously authorized root is unavailable.", feedback())
        assertTrue(current.enabled)
        val long = failure.copy(message = "x".repeat(200) + "\nhook output")
        assertEquals("x".repeat(120), feedback(long, current.copy(receipt = long)))
    }

    @Test fun normalizesForegroundServiceDenialAndUnknownOutcome() {
        val denied = failure.copy(message = "startForegroundService() not allowed due to mAllowStartForeground false")
        assertEquals("Start denied", feedback(denied, current.copy(receipt = denied)))
        val unknown = failure.copy(status = "unknown", message = "Private runtime output")
        assertEquals("Review unknown", feedback(unknown, current.copy(receipt = unknown)))
        val blank = failure.copy(message = "\nPRIVATE hook output")
        assertEquals("Fallback", feedback(blank, current.copy(receipt = blank)))
    }

    @Test fun ignoresOtherGenerationsSupersededReceiptsAndRepeatedFeedback() {
        assertNull(feedback(state = current.copy(installationId = "replacement")))
        assertNull(feedback(state = current.copy(receipt = failure.copy(key = "tile/new"))))
        assertNull(feedback(state = current.copy(receipt = failure.copy(revision = 13))))
        assertNull(feedback(reported = failure.key))
    }

    @Test fun onlyFailAndUnknownAreReported() {
        for (status in listOf("success", "running", "waiting", "cancelled")) {
            val receipt = failure.copy(status = status)
            assertNull(feedback(receipt, current.copy(receipt = receipt)))
        }
    }

    @Test fun miuiPendingWriteFailureUsesSharedExplanationWithoutChangingReceiptOrState() {
        for (field in listOf("hide_self", "show_hidden")) {
            val receipt = miuiFailure(field)
            val state = current.copy(id = MIUI_RETENTION_ID, receipt = receipt)
            val originalReceipt = receipt.copy()
            val originalState = state.copy()
            assertEquals("MIUI's activity list changed during an unfinished write. Recovery is still required.",
                feedback(receipt, state))
            assertEquals(originalReceipt, receipt)
            assertEquals(originalState, state)
            assertSame(receipt, state.receipt)
            assertTrue(state.enabled)
        }
    }

    @Test fun miuiExplanationRequiresExactPluginAndCompleteLogLine() {
        for (field in listOf("hide_self", "show_hidden")) {
            val receipt = miuiFailure(field)
            val summary = receipt.message.substringBefore('\n')
            val line = "MIUI worker failure java.io.IOException: Pending write differs from both saved images for $field"
            val unrelated = listOf(
                receipt.copy(id = "other"),
                receipt.copy(id = "$MIUI_RETENTION_ID-copy"),
                receipt.copy(message = summary),
                receipt.copy(message = "$summary\nquoted: $line"),
                receipt.copy(message = "$summary\n$line extra"),
                receipt.copy(message = "$summary\n${line.replace(field, "unknown")}"),
                receipt.copy(message = "$summary\n${line.replace("java.io.IOException", "java.lang.IllegalStateException")}"),
            )
            for (candidate in unrelated)
                assertEquals(summary, feedback(candidate, current.copy(receipt = candidate)))
            val summaryOnly = receipt.copy(message = line)
            assertEquals(line.take(120), feedback(summaryOnly, current.copy(receipt = summaryOnly)))
            val blank = receipt.copy(message = "\nPRIVATE unrelated output")
            assertEquals("Fallback", feedback(blank, current.copy(receipt = blank)))
        }
    }

    @Test fun miuiDiagnosticDoesNotOverrideUnknownStartDenialOrReceiptFences() {
        val receipt = miuiFailure("hide_self")
        val state = current.copy(receipt = receipt)
        val unknown = receipt.copy(status = "unknown")
        assertEquals("Review unknown", feedback(unknown, state.copy(receipt = unknown)))
        for (reason in listOf("ForegroundServiceStartNotAllowedException", "mAllowStartForeground false",
            "startForegroundService() not allowed")) {
            val denied = receipt.copy(message = "$reason\n${receipt.message.substringAfter('\n')}")
            assertEquals("Start denied", feedback(denied, state.copy(receipt = denied)))
        }
        assertNull(feedback(receipt, state.copy(installationId = "replacement")))
        assertNull(feedback(receipt, state.copy(receipt = receipt.copy(key = "new"))))
        assertNull(feedback(receipt, state.copy(receipt = receipt.copy(revision = receipt.revision + 1))))
        assertNull(feedback(receipt, state, reported = receipt.key))
        for (status in listOf("success", "running", "waiting", "cancelled")) {
            val other = receipt.copy(status = status)
            assertNull(feedback(other, state.copy(receipt = other)))
        }
    }

    private fun miuiFailure(field: String) = failure.copy(id = MIUI_RETENTION_ID, event = "enable",
        message = "Hook exited with code 1. Side effects may have occurred.\n" +
            "MIUI stage: starting worker (enable)\n" +
            "MIUI worker failure java.io.IOException: Pending write differs from both saved images for $field\n" +
            "  at Txn.reconcileWrite(Txn.java:577)\n")
}
