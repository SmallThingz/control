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

    @Test fun separatesExecutableFolderAndCommandForAProcess() {
        val command = "'/some folder/shell' -lc 'printf hello\nnext line\nlast line'"
        val entry = PhoneCommandEntry(1, "termux", command, PhoneCommandPhase.RUNNING,
            workingDirectory = "/work/property with spaces", hasWorkingDirectory = true)
        val fields = transcriptFields(entry)
        assertEquals("shell", fields.action)
        assertEquals("property with spaces", compactTranscriptFolder(fields.folder))
        assertEquals("/work/property with spaces", fields.folder)
        assertEquals(command, fields.command)
        assertEquals("'/some folder/shell' -lc 'printf hello\nnext line…", compactTranscriptCommand(command))
    }

    @Test fun fileTitleUsesParentFolderAndAddsNoRepeatedActionToTheSubtitle() {
        val entry = PhoneCommandEntry(2, "root", "Read file '/app/it'\\''s/config.json'",
            PhoneCommandPhase.FAILED, kind = PhoneCommandKind.READ_FILE)
        val fields = transcriptFields(entry)
        assertEquals("Read file", fields.action)
        assertEquals("it's", compactTranscriptFolder(fields.folder))
        assertEquals("/app/it's", fields.folder)
        assertEquals("'/app/it'\\''s/config.json'", fields.command)
    }

    @Test fun hidesUnavailableExecutableAndKeepsTheRootFolder() {
        val entry = PhoneCommandEntry(3, "android", "[command unavailable]", PhoneCommandPhase.UNAVAILABLE,
            workingDirectory = "/")
        assertNull(transcriptFields(entry).action)
        assertEquals("/", compactTranscriptFolder(transcriptFields(entry).folder))
        assertEquals("[command unavailable]", transcriptFields(entry).command)
        val bareTarget = entry.copy(summary = "Change directory", kind = PhoneCommandKind.CHANGE_DIRECTORY)
        assertNull(transcriptFields(bareTarget).command)
        assertNull(transcriptFields(bareTarget).folder)
    }

    @Test fun compactCommandNeverSplitsASupplementaryCharacter() {
        assertEquals("😀".repeat(160) + "…", compactTranscriptCommand("😀".repeat(200)))
        assertEquals("/bin/true", compactTranscriptCommand("/bin/true"))
    }

    @Test fun evictedAnchorKeepsTheNearestChronologicalRow() {
        assertEquals(3, transcriptAnchorPosition(3, 7))
        assertEquals(3, transcriptAnchorPosition(-4, 7))
        assertEquals(7, transcriptAnchorPosition(-9, 7))
    }

}
