package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneCommandTranscriptViewTest {
    @Test fun followsTailOnlyIfNoReaderIsAnchored() {
        assertNull(transcriptAnchor(null, 0, 17L, -32, followsEnd = true))
        assertNull(transcriptAnchor(null, 0, null, 0, followsEnd = false))
    }

    @Test fun keepsTheFirstPartiallyVisibleRowAndItsOffset() {
        assertEquals(TranscriptAnchor(17L, -32), transcriptAnchor(null, 0, 17L, -32, followsEnd = false))
    }

    @Test fun keyboardOrAccessibilityFocusTakesPriorityOverTailFollowing() {
        assertEquals(TranscriptAnchor(18L, 56), transcriptAnchor(18L, 56, 17L, -32, followsEnd = true))
    }
}
