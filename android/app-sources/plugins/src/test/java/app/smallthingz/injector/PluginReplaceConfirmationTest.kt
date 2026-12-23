package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginReplaceConfirmationTest {
    @Test fun pendingSaveDefersOneReviewAcrossReentrantAndQueuedSaveUpdates() {
        val pending = PluginReplaceConfirmation<String>()
        pending.request("old", "candidate", 4) {
            assertNull(pending.resolve("old", "candidate", 4, true, false, true, false))
        }
        assertNull(pending.resolve("old", "candidate", 4, true, false, true, false))
        // The first save publishes an idle model before the queued second edit is drained.
        assertNull(pending.resolve("old", "candidate", 5, true, true, true, false))
        assertEquals(PluginReplaceConfirmation.Review("old", "candidate"),
            pending.resolve("old", "candidate", 6, true, true, false, false))
        assertNull(pending.resolve("old", "candidate", 6, true, true, false, false))
    }
    @Test fun saveFailureNeverOpensOnLaterRecovery() {
        val pending = PluginReplaceConfirmation<String>()
        pending.request("old", "candidate", 0) {}
        pending.resolve("old", "candidate", 0, true, false, true, false)
        assertNull(pending.resolve("old", "candidate", 0, true, true, false, true))
        assertNull(pending.resolve("old", "candidate", 1, true, true, false, false))
    }
    @Test fun errorDuringSaveCancelsBeforeLaterSuccessfulCompletion() {
        val pending = PluginReplaceConfirmation<String>()
        pending.request("old", "candidate", 0) {}
        pending.resolve("old", "candidate", 0, true, false, true, false)
        assertNull(pending.resolve("old", "candidate", 0, true, false, true, true))
        assertNull(pending.resolve("old", "candidate", 1, true, true, false, false))
    }
    @Test fun navigationPauseGenerationAndCandidateChangesCancel() {
        for (cause in listOf("navigation", "pause", "generation", "candidate")) {
            val pending = PluginReplaceConfirmation<String>()
            pending.request("old", "candidate", 0) {}
            pending.resolve("old", "candidate", 0, true, false, true, false)
            if (cause == "navigation") pending.cancel()
            assertNull(pending.resolve(if (cause == "generation") "new" else "old",
                if (cause == "candidate") "different" else "candidate", 1,
                cause != "pause", true, false, false))
            assertNull(pending.resolve("old", "candidate", 1, true, true, false, false))
        }
    }
    @Test fun freshReviewAfterPreviousReplacementErrorNeedsNoInventedSave() {
        val pending = PluginReplaceConfirmation<String>()
        pending.request("old", "candidate", 1) {}
        assertNotNull(pending.resolve("old", "candidate", 1, true, true, false, true))
        assertNull(pending.resolve("old", "candidate", 1, true, true, false, true))
    }
}
