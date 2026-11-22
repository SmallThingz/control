package dev.aicore.app.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptTailFollowTest {
    @Test fun followsAppendsAndOutputUpdatesWhenSettledAtBottom() {
        val follow = TranscriptTailFollow()
        repeat(3) {
            follow.beforeContentChange(atTail = true)
            assertTrue(follow.canFollow(interacting = false, readingRow = false))
        }
    }

    @Test fun preservesReadingPositionThroughContentAndKeyboardRelayout() {
        val follow = TranscriptTailFollow()
        follow.userScrolled(atTail = false)
        follow.beforeContentChange(atTail = false)
        follow.beforeContentChange(atTail = true) // A larger viewport can expose the tail without a user scroll.
        assertFalse(follow.canFollow(interacting = false, readingRow = false))
        follow.userScrolled(atTail = true)
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
    }

    @Test fun transientGeometryBetweenQueuedUpdatesDoesNotDropTheTail() {
        val follow = TranscriptTailFollow()
        follow.beforeContentChange(atTail = true)
        follow.beforeContentChange(atTail = false, settled = false)
        follow.beforeContentChange(atTail = false, settled = false)
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
    }

    @Test fun measurementsBeforeContentChangeCatchAViewportThatIsAwayFromTheTail() {
        val follow = TranscriptTailFollow()
        follow.beforeContentChange(atTail = false)
        assertFalse(follow.canFollow(interacting = false, readingRow = false))
    }

    @Test fun yieldsToActiveInputAndAccordionRevealWithoutChangingFollowState() {
        val follow = TranscriptTailFollow()
        assertFalse(follow.canFollow(interacting = true, readingRow = false))
        assertFalse(follow.canFollow(interacting = false, readingRow = true))
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
    }

    @Test fun retainsManualReadingAcrossViewRecreation() {
        val old = TranscriptTailFollow()
        old.userScrolled(atTail = false)
        val replacement = TranscriptTailFollow()
        replacement.restore(old.isFollowing)
        assertFalse(replacement.canFollow(interacting = false, readingRow = false))
    }
}
