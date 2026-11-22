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
    @Test fun collapsedTitleUsesExecutableAndFirstLineWithoutDumpingTheScript() {
        assertEquals("git status --short", transcriptTitle("/data/data/com.termux/files/usr/bin/git status --short"))
        val script = "/bin/sh -lc 'printf hello\n" + "private body\n".repeat(100)
        assertEquals("sh -lc 'printf hello…", transcriptTitle(script))
        assertEquals("Patch file /tmp/project", transcriptTitle("Patch file /tmp/project"))
    }

    @Test fun collapsedTitleNeverSplitsASupplementaryCharacter() {
        val title = transcriptTitle("😀".repeat(200))
        assertEquals("😀".repeat(160) + "…", title)
    }

    @Test fun evictedAnchorKeepsTheNearestChronologicalRow() {
        assertEquals(3, transcriptAnchorPosition(3, 7))
        assertEquals(3, transcriptAnchorPosition(-4, 7))
        assertEquals(7, transcriptAnchorPosition(-9, 7))
    }

}
