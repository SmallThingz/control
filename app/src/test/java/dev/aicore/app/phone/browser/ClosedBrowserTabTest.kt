package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedBrowserTabTest {
    @Test
    fun retainsOnlyTheLatestUserCloseAndConsumesItOnce() {
        val closed = ClosedBrowserTab<String>()
        assertFalse(closed.available)
        closed.remember(index = 1, wasLast = false, hadPage = true, history = "old", popupProvenance = BrowserPopupProvenance())
        closed.remember(index = 2, wasLast = false, hadPage = true, history = "latest", popupProvenance = BrowserPopupProvenance())
        assertTrue(closed.available)
        val entry = requireNotNull(closed.take())
        assertEquals("latest", entry.history)
        assertEquals(2, entry.insertionIndex(openTabCount = 3))
        assertEquals(1, entry.insertionIndex(openTabCount = 1))
        assertFalse(closed.available)
        assertNull(closed.take())
    }

    @Test
    fun lastBlankTabCanReopenAndDiscardingHistoryErasesTheEntry() {
        val closed = ClosedBrowserTab<String>()
        closed.remember(index = 0, wasLast = true, hadPage = false, history = null, popupProvenance = BrowserPopupProvenance())
        val entry = requireNotNull(closed.take())
        assertTrue(entry.wasLast)
        assertFalse(entry.hadPage)
        assertNull(entry.history)
        assertEquals(0, entry.insertionIndex(openTabCount = 0))
        closed.remember(index = 0, wasLast = true, hadPage = true, history = "history", popupProvenance = BrowserPopupProvenance())
        closed.clear()
        assertFalse(closed.available)
        assertNull(closed.take())
    }
}
