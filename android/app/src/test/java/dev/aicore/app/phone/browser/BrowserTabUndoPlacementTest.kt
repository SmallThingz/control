package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserTabUndoPlacementTest {
    @Test
    fun recreationRetainsOriginalDeadlineNeverAFullNewTimeout() {
        val deadline = browserTabUndoDeadline(1000, 5000)
        assertEquals(6000L, deadline)
        assertEquals(4800L, browserTabUndoRemaining(deadline, 1200))
        assertEquals(1L, browserTabUndoRemaining(deadline, 5999))
        assertNull(browserTabUndoRemaining(deadline, 6000))
        assertNull(browserTabUndoRemaining(deadline, 8000))
        assertNull(browserTabUndoRemaining(null, 1200))
        assertNull(browserTabUndoDeadline(1, 0))
        assertNull(browserTabUndoDeadline(Long.MAX_VALUE - 1, 2))
    }

    @Test
    fun menuCloseWithBottomAddressBarPlacesNoticeAboveChromeAndSafeInset() {
        assertEquals(80, browserTabUndoBottomObstruction(24, null, true, true, 56, 0))
        assertEquals(56, browserTabUndoBottomObstruction(0, null, true, true, 56, 0))
    }

    @Test
    fun topAddressBarOrGoneChromeOnlyObstructsTheSafeInset() {
        assertEquals(24, browserTabUndoBottomObstruction(24, null, false, true, 56, 0))
        assertEquals(24, browserTabUndoBottomObstruction(24, null, true, false, 56, 0))
    }

    @Test
    fun animatedBottomBarUsesOnlyItsCurrentlyVisibleHeight() {
        assertEquals(52, browserTabUndoBottomObstruction(24, null, true, true, 56, -28))
        assertEquals(24, browserTabUndoBottomObstruction(24, null, true, true, 56, -56))
        assertEquals(24, browserTabUndoBottomObstruction(24, null, true, true, 56, -100))
        assertEquals(80, browserTabUndoBottomObstruction(24, null, true, true, 56, 0))
    }

    @Test
    fun keyboardInsetMovesNoticeAndDoesNotAssumeFixedChromeHeight() {
        assertEquals(382, browserTabUndoBottomObstruction(310, null, true, true, 72, 0))
        assertEquals(310, browserTabUndoBottomObstruction(310, null, false, true, 72, 0))
        assertEquals(96, browserTabUndoBottomObstruction(24, null, true, true, 72, 0))
    }

    @Test
    fun overviewOwnsItsDockAndSafeInsetWithoutCountingEitherTwice() {
        assertEquals(112, browserTabUndoBottomObstruction(24, 112, true, true, 56, 0))
        assertEquals(112, browserTabUndoBottomObstruction(24, 112, false, false, 56, 0))
        // Overview pending first measurement or an inset increase.
        assertEquals(310, browserTabUndoBottomObstruction(310, 112, true, false, 56, 0))
        assertEquals(398, browserTabUndoBottomObstruction(310, 398, true, false, 56, 0))
    }

    @Test
    fun unmeasuredOrDegenerateChromeCannotCreateNegativeObstruction() {
        assertEquals(24, browserTabUndoBottomObstruction(24, null, true, true, 0, -70))
        assertEquals(0, browserTabUndoBottomObstruction(-1, null, true, true, -1, 20))
        assertEquals(Int.MAX_VALUE, browserTabUndoBottomObstruction(Int.MAX_VALUE, null, true, true, 56, 0))
    }
}
