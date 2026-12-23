package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneCommandTranscriptViewTest {
    @Test fun omissionPrecedesCommandsWithoutChangingTheirIndices() {
        val ordinary = TranscriptListPositions(3, 0)
        val truncated = TranscriptListPositions(3, 4)
        assertEquals(3, ordinary.count)
        assertEquals(false, ordinary.isOmission(0))
        assertEquals(0, ordinary.commandIndex(0))
        assertEquals(4, truncated.count)
        assertEquals(true, truncated.isOmission(0))
        assertEquals(false, truncated.isOmission(1))
        assertEquals(-1, truncated.commandIndex(0))
        assertEquals(0, truncated.commandIndex(1))
        assertEquals(2, truncated.commandIndex(truncated.count - 1))
    }

    @Test fun onlyTheOmissionRowIsSkippedBySelection() {
        val ordinary = TranscriptListPositions(2, 0)
        val truncated = TranscriptListPositions(2, 4)
        assertEquals(true, ordinary.isEnabled(0))
        assertEquals(true, ordinary.isEnabled(1))
        assertEquals(false, truncated.isEnabled(0))
        assertEquals(true, truncated.isEnabled(1))
        assertEquals(true, truncated.isEnabled(2))
    }

    @Test fun omissionAndCommandAnchorsKeepTheirOwnViewportOffsets() {
        val truncated = TranscriptListPositions(3, 4)
        assertEquals(0 to -8, truncated.anchor(TranscriptAnchor(TRANSCRIPT_OMISSION_ID, -8), -1))
        assertEquals(2 to -32, truncated.anchor(TranscriptAnchor(17L, -32), 1))
        assertEquals(1 to 0, truncated.anchor(TranscriptAnchor(12L, -32), -1))
        assertEquals(3 to 0, truncated.anchor(TranscriptAnchor(19L, -32), -4))
        val ordinary = TranscriptListPositions(3, 0)
        assertEquals(0 to 0, ordinary.anchor(TranscriptAnchor(TRANSCRIPT_OMISSION_ID, -8), -1))
        assertEquals(1 to -32, ordinary.anchor(TranscriptAnchor(17L, -32), 1))
    }

    @Test fun startsAtTheTailOnlyBeforeThereIsAVisibleAnchor() {
        assertNull(transcriptAnchor(null, 0, null, 0))
        assertEquals(TranscriptAnchor(17L, -32), transcriptAnchor(null, 0, 17L, -32))
    }

    @Test fun keepsTheFirstPartiallyVisibleRowAndItsOffset() {
        assertEquals(TranscriptAnchor(17L, -32), transcriptAnchor(null, 0, 17L, -32))
    }

    @Test fun keyboardOrAccessibilityFocusTakesPriorityOverTailFollowing() {
        assertEquals(TranscriptAnchor(18L, 56), transcriptAnchor(18L, 56, 17L, -32))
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

    @Test fun revealsOnlyThePartOfAnOpenRowBelowTheViewport() {
        assertEquals(0, transcriptRevealScroll(380, 380, 100, 0, 500))
        assertEquals(40, transcriptRevealScroll(380, 380, 160, 0, 500))
        assertEquals(0, transcriptRevealScroll(380, 340, 160, 0, 500))
    }

    @Test fun longDisclosureNeverScrollsItsHeaderAboveTheTopInset() {
        assertEquals(368, transcriptRevealScroll(380, 380, 1100, 12, 500))
        assertEquals(0, transcriptRevealScroll(380, 12, 1100, 12, 500))
        assertEquals(0, transcriptRevealScroll(12, 12, 1100, 12, 500))
        assertEquals(0, transcriptRevealScroll(-8, -8, 1100, 12, 500))
    }

    @Test fun keepsOpenedHeaderAnchoredWhenAnEarlierRowShrinks() {
        assertEquals(-55, transcriptRevealScroll(310, 255, 120, 0, 500))
        assertEquals(-15, transcriptRevealScroll(310, 255, 230, 0, 500))
    }

}
