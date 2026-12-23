package dev.aicore.app.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptTailFollowTest {
    @Test fun stationaryInputAndStreamingCanPauseAlignmentWithoutForgettingTheTail() {
        val follow = TranscriptTailFollow()
        repeat(2) {
            assertFalse(follow.canFollow(interacting = true, readingRow = false))
        }
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
    }

    @Test fun onlyMovementTowardOlderCommandsLeavesTheTail() {
        val follow = TranscriptTailFollow()
        follow.userScrolled(atTail = false, towardHistory = false) // An append can keep the tail just out of reach.
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
        follow.userScrolled(atTail = false, towardHistory = true)
        assertFalse(follow.canFollow(interacting = false, readingRow = false))
        follow.userScrolled(atTail = false, towardHistory = false)
        assertFalse(follow.canFollow(interacting = false, readingRow = false))
        follow.userScrolled(atTail = true, towardHistory = false)
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
    }

    @Test fun yieldsToActiveInputAndAccordionRevealWithoutChangingFollowState() {
        val follow = TranscriptTailFollow()
        assertFalse(follow.canFollow(interacting = true, readingRow = false))
        assertFalse(follow.canFollow(interacting = false, readingRow = true))
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
    }

    @Test fun openingAnOlderCommandKeepsReadingUntilTheUserReturnsToTheTail() {
        val follow = TranscriptTailFollow()
        follow.commandOpened(isLatest = true)
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
        follow.commandOpened(isLatest = false)
        assertFalse(follow.canFollow(interacting = false, readingRow = false))
        follow.commandOpened(isLatest = true)
        assertFalse(follow.canFollow(interacting = false, readingRow = false))
        follow.userScrolled(atTail = true, towardHistory = false)
        assertTrue(follow.canFollow(interacting = false, readingRow = false))
    }

    @Test fun retainsManualReadingAcrossViewRecreation() {
        val old = TranscriptTailFollow()
        old.userScrolled(atTail = false, towardHistory = true)
        val replacement = TranscriptTailFollow()
        replacement.restore(old.isFollowing)
        assertFalse(replacement.canFollow(interacting = false, readingRow = false))
    }
}
