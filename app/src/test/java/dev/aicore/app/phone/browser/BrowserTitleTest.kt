package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserTitleTest {
    @Test fun dropsTheWholeEmojiWhenOnlyOneCodeUnitFits() {
        val prefix = "a".repeat(119)
        assertEquals(prefix, (prefix + "😀").browserTitle())
    }

    @Test fun keepsTheWholeEmojiWhenBothCodeUnitsFit() {
        val title = "a".repeat(118) + "😀"
        assertEquals(title, title.browserTitle())
        assertEquals(title, (title + "z").browserTitle())
    }

    @Test fun asciiStillUsesTheFullBudgetAfterFilteringAndTrimming() {
        val prefix = "a".repeat(119)
        assertEquals(prefix + "b", ("  " + prefix + "\u202e\nbc  ").browserTitle())
    }
}
