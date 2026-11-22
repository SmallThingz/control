package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserTabOverviewTest {
    @Test
    fun measuredWidthChoosesGridColumnsAtBothBreakpoints() {
        assertEquals(1, browserTabColumns(359.9f, 1f))
        assertEquals(2, browserTabColumns(360f, 1f))
        assertEquals(2, browserTabColumns(719.9f, 1f))
        assertEquals(3, browserTabColumns(720f, 1f))
    }

    @Test
    fun closingTheFinalTabLeavesNoSelectedTab() {
        assertNull(browserTabIndexAfterClose(selectedIndex = 0, closedIndex = 0, remainingCount = 0))
    }

    @Test
    fun closingTheSelectedTabPicksTheNextOrPreviousTab() {
        assertEquals(1, browserTabIndexAfterClose(selectedIndex = 1, closedIndex = 1, remainingCount = 2))
        assertEquals(1, browserTabIndexAfterClose(selectedIndex = 2, closedIndex = 2, remainingCount = 2))
    }

    @Test
    fun closingAnotherTabRetainsTheSelectedTab() {
        assertEquals(1, browserTabIndexAfterClose(selectedIndex = 2, closedIndex = 0, remainingCount = 2))
        assertEquals(0, browserTabIndexAfterClose(selectedIndex = 0, closedIndex = 2, remainingCount = 2))
    }

    @Test
    fun largeFontChoosesSingleColumnEvenWhenTheWindowIsWide() {
        assertEquals(3, browserTabColumns(900f, 1.3f))
        assertEquals(1, browserTabColumns(900f, 1.31f))
    }
}
