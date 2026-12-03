package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginDetailSettingsTest {
    @Test fun rejectsReadsSpanningConfigureEvenIfItsReceiptHasNotAdvanced() {
        assertEquals(14L, settingsReadRevision(14, 14, false, false))
        assertNull(settingsReadRevision(14, 15, false, false))
        assertNull(settingsReadRevision(14, 14, true, false))
        assertNull(settingsReadRevision(14, 14, false, true))
    }

    @Test fun rejectsPostedReadOlderThanObservedCommit() {
        assertFalse(isCurrentSettingsRead(null, 0))
        assertFalse(isCurrentSettingsRead(14, 15))
        assertTrue(isCurrentSettingsRead(15, 15))
        assertTrue(isCurrentSettingsRead(16, 15))
    }

    @Test fun laterRawEditWithSameParsedValueIsADifferentDraft() {
        val queued = PluginInputDraftSnapshot(true, 1.0, "1.0")
        assertNotEquals(queued, queued.copy(raw = "1.00"))
        assertNotEquals(queued, queued.copy(parsed = null, raw = "-"))
        assertNotEquals(PluginInputDraftSnapshot(true, null, null), PluginInputDraftSnapshot(false, null, null))
        assertEquals(queued, queued.copy())
    }

    @Test fun foreignTerminalCanDrainButUnknownCannotRedispatch() {
        for (status in listOf("success", "fail", "cancelled")) assertTrue(drainsSettingsAfterReceipt(status))
        for (status in listOf("running", "waiting", "unknown")) assertFalse(drainsSettingsAfterReceipt(status))
    }
}
