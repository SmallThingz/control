package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneDisableDecisionTest {
    private class Dialog {
        var admitted = true
        val receipts = mutableListOf<String?>()
        val dispatches = mutableListOf<(String?) -> Unit>()
        val decision = PhoneDisableDecision({ admitted }, { receipts += it }, { dispatches += it })
    }

    @Test fun allowDispatchesOnceAndReportsTheClientResultOnce() {
        for (result in listOf(null, "provider_changed")) {
            val dialog = Dialog()
            dialog.decision.allow()
            dialog.decision.allow()
            dialog.decision.deny()
            val complete = dialog.dispatches.single()
            complete(result)
            complete("provider_unavailable")
            assertEquals(listOf(result), dialog.receipts)
        }
    }

    @Test fun denyOrDismissEndsTheAttemptBeforeAQueuedAllow() {
        val dialog = Dialog()
        dialog.admitted = false // Back has already dismissed the native dialog.
        dialog.decision.deny()
        dialog.decision.allow()
        assertEquals(0, dialog.dispatches.size)
        assertEquals(listOf("provider_denied"), dialog.receipts)
    }

    @Test fun withdrawalPreventsDispatchButPreservesAnAcknowledgedWrite() {
        val pending = Dialog()
        pending.admitted = false
        pending.decision.allow()
        assertEquals(0, pending.dispatches.size)
        assertEquals(listOf("provider_forbidden"), pending.receipts)

        val queued = Dialog()
        queued.decision.allow()
        queued.admitted = false
        queued.dispatches.single()(null)
        assertEquals(listOf<String?>(null), queued.receipts)
    }
}
