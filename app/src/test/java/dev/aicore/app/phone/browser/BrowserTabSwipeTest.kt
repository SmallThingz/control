package dev.aicore.app.phone.browser

import dev.aicore.app.phone.browser.BrowserTabSwipePhase.CANCELED
import dev.aicore.app.phone.browser.BrowserTabSwipePhase.DRAGGING
import dev.aicore.app.phone.browser.BrowserTabSwipePhase.IDLE
import dev.aicore.app.phone.browser.BrowserTabSwipePhase.PENDING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabSwipeTest {
    @Test
    fun movementBelowTouchSlopLeavesNormalTapsAlone() {
        val phase = PENDING.move(8f, 0f, 8f, beforeLongPress = true)
        assertEquals(PENDING, phase)
        assertFalse(phase.ownsTouch)
        assertEquals(0, phase.release(8f, 0f, 0f, 56f, 8f, 350f))
    }

    @Test
    fun verticalAndDiagonalDragsStayAvailableForScrolling() {
        val vertical = PENDING.move(2f, 32f, 8f, beforeLongPress = true)
        val diagonal = PENDING.move(16f, 14f, 8f, beforeLongPress = true)
        assertEquals(IDLE, vertical)
        assertEquals(IDLE, diagonal)
        assertFalse(vertical.ownsTouch)
        assertEquals(IDLE, vertical.move(-80f, 4f, 8f, beforeLongPress = true))
        assertEquals(DRAGGING, PENDING.move(-16f, 4f, 8f, beforeLongPress = true))
    }

    @Test
    fun aLongPressDoesNotStartASwipe() {
        assertEquals(IDLE, PENDING.move(-16f, 4f, 8f, beforeLongPress = false))
    }

    @Test
    fun cancellationAfterClaimKeepsTheChildCanceledAndPreventsCompletion() {
        val phase = DRAGGING.cancel()
        assertEquals(CANCELED, phase)
        assertTrue(phase.ownsTouch)
        assertEquals(CANCELED, phase.move(80f, 0f, 8f, beforeLongPress = true))
        assertEquals(0, phase.release(80f, 500f, 0f, 56f, 8f, 350f))
        assertEquals(IDLE, PENDING.cancel())
    }

    @Test
    fun aLongDragCommitsInItsDisplacementDirection() {
        assertEquals(-1, DRAGGING.release(-56f, 0f, 0f, 56f, 8f, 350f))
        assertEquals(1, DRAGGING.release(56f, 0f, 0f, 56f, 8f, 350f))
        assertEquals(0, DRAGGING.release(55f, 0f, 0f, 56f, 8f, 350f))
    }

    @Test
    fun aShortFlingNeedsEnoughTravelAndMatchingHorizontalVelocity() {
        assertEquals(1, DRAGGING.release(20f, 400f, 120f, 56f, 8f, 350f))
        assertEquals(-1, DRAGGING.release(-20f, -400f, 120f, 56f, 8f, 350f))
        assertEquals(0, DRAGGING.release(12f, 400f, 0f, 56f, 8f, 350f))
        assertEquals(0, DRAGGING.release(20f, -400f, 0f, 56f, 8f, 350f))
        assertEquals(0, DRAGGING.release(20f, 400f, 350f, 56f, 8f, 350f))
    }
}
