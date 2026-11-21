package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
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
    fun largeFontChoosesSingleColumnEvenWhenTheWindowIsWide() {
        assertEquals(3, browserTabColumns(900f, 1.3f))
        assertEquals(1, browserTabColumns(900f, 1.31f))
    }
}
