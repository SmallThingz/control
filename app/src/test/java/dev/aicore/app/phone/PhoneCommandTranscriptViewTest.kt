package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneCommandTranscriptViewTest {
    @Test fun aReaderFollowingTheEndKeepsFollowingWhenNewRowsArrive() {
        val original = listOf(TranscriptRowBounds(1, 0, 80), TranscriptRowBounds(2, 80, 160))
        val anchor = captureTranscriptScrollAnchor(56, followsEnd = true, rows = original)
        val appended = original + TranscriptRowBounds(3, 160, 250)

        assertEquals(146, transcriptScrollY(anchor, appended, maximum = 146))
    }

    @Test fun aReaderAwayFromTheEndKeepsTheSameRowAndOffsetAcrossTrimming() {
        val original = listOf(
            TranscriptRowBounds(1, 0, 60),
            TranscriptRowBounds(2, 60, 115),
            TranscriptRowBounds(3, 115, 175),
        )
        val anchor = captureTranscriptScrollAnchor(84, followsEnd = false, rows = original)
        val updated = listOf(
            TranscriptRowBounds(2, 0, 55),
            TranscriptRowBounds(3, 55, 110),
            TranscriptRowBounds(4, 110, 170),
        )

        assertEquals(24, transcriptScrollY(anchor, updated, maximum = 90))
    }

    @Test fun aFocusedRowKeepsItsPositionEvenWhenTheViewportWasAtTheEnd() {
        val original = listOf(
            TranscriptRowBounds(1, 0, 50),
            TranscriptRowBounds(2, 50, 110),
            TranscriptRowBounds(3, 110, 160),
        )
        val anchor = captureTranscriptScrollAnchor(60, followsEnd = true, rows = original, focusedRowId = 2)
        val updated = listOf(
            TranscriptRowBounds(2, 0, 65),
            TranscriptRowBounds(3, 65, 110),
            TranscriptRowBounds(4, 110, 210),
        )

        assertEquals(10, transcriptScrollY(anchor, updated, maximum = 110))
    }

    @Test fun anEvictedAnchorResolvesToTheFirstRemainingRow() {
        val original = listOf(TranscriptRowBounds(1, 0, 50), TranscriptRowBounds(2, 50, 110))
        val anchor = captureTranscriptScrollAnchor(16, followsEnd = false, rows = original)
        val updated = listOf(TranscriptRowBounds(2, 0, 60), TranscriptRowBounds(3, 60, 120))

        assertEquals(0, transcriptScrollY(anchor, updated, maximum = 70))
    }
}
