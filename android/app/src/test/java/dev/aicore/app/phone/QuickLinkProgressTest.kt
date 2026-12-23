package dev.aicore.app.phone

import dev.aicore.app.R
import org.junit.Assert.*
import org.junit.Test

class QuickLinkProgressTest {
    @Test fun failureBeforeReadyKeepsCreationFeedbackThroughStopAndReap() {
        val link = QuickLinkProgress()
        val failed = link.close(requested = false)
        assertEquals(QuickLinkPhase.CREATION_FAILED, failed)
        assertEquals(R.string.rc_cloudflare_quick_start_failed, failed.feedbackResource)
        assertFalse(link.markReady())
        // PhoneSession.stop calls stopQuick before the worker finishes retiring the listener.
        assertEquals(failed, link.close(requested = true))
        assertEquals(failed, link.close(requested = false))
    }

    @Test fun rateLimitedCreationKeepsItsFeedbackThroughCleanupAndRejectsLateReadiness() {
        val link = QuickLinkProgress()
        val limited = link.close(requested = false, rateLimited = true)
        assertEquals(QuickLinkPhase.RATE_LIMITED, limited)
        assertEquals(R.string.rc_cloudflare_quick_rate_limited, limited.feedbackResource)
        assertFalse(link.markReady())
        assertEquals(limited, link.close(requested = true))
        assertEquals(limited, link.close(requested = false))
    }

    @Test fun rateLimitEvidencePreservesExplicitStopAndPostReadyLoss() {
        val stopped = QuickLinkProgress()
        assertEquals(QuickLinkPhase.STOP_REQUESTED, stopped.close(requested = true, rateLimited = true))
        assertEquals(QuickLinkPhase.STOP_REQUESTED, stopped.close(requested = false, rateLimited = true))
        val ready = QuickLinkProgress()
        assertTrue(ready.markReady())
        assertEquals(QuickLinkPhase.CONNECTION_LOST, ready.close(requested = false, rateLimited = true))
    }

    @Test fun explicitStopStaysQuietEvenIfAChildFailureArrivesDuringCleanup() {
        for (alreadyReady in listOf(false, true)) {
            val link = QuickLinkProgress()
            if (alreadyReady) assertTrue(link.markReady())
            val stopped = link.close(requested = true)
            assertEquals(QuickLinkPhase.STOP_REQUESTED, stopped)
            assertNull(stopped.feedbackResource)
            assertFalse(link.markReady())
            assertEquals(stopped, link.close(requested = false))
        }
    }

    @Test fun lossAfterAReadyLinkKeepsDisconnectFeedback() {
        val link = QuickLinkProgress()
        assertTrue(link.markReady())
        assertTrue(link.markReady())
        val lost = link.close(requested = false)
        assertEquals(QuickLinkPhase.CONNECTION_LOST, lost)
        assertEquals(R.string.rc_diag_bridge_disconnected, lost.feedbackResource)
        assertEquals(lost, link.close(requested = true))
        assertEquals(QuickLinkPhase.CREATING, QuickLinkProgress().phase)
    }
}
