package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginRawDraftTest {
    @Test fun exactRevertClearsMarkerSoLaterSavedValueCanBind() {
        assertEquals("B", pluginRawDraft("B", "A"))
        assertNull(pluginRawDraft("A", "A"))
        assertNull(pluginRawDraft("", ""))
    }

    @Test fun invalidAndAlternateFormattingRemainDrafts() {
        assertEquals("-", pluginRawDraft("-", "1"))
        assertEquals("1.00", pluginRawDraft("1.00", "1"))
    }

    @Test fun revertWhileSubmissionIsOutstandingKeepsMarker() {
        assertEquals("A", pluginRawDraft("A", null))
        assertEquals("", pluginRawDraft("", null))
    }
}
