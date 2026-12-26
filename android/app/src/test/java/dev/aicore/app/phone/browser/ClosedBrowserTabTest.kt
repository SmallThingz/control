package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedBrowserTabTest {
    @Test
    fun recreationTransfersOneExactEntryAndCannotReplaceNewerClosedTab() {
        val old = ClosedBrowserTab<String>()
        old.remember(0, false, true, "history", BrowserPopupProvenance(), pageUrl = "https://example.org/")
        val transferred = requireNotNull(old.take())
        assertFalse(old.available)
        val successor = ClosedBrowserTab<String>()
        assertTrue(successor.restoreTransferred(transferred))
        assertSame(transferred, successor.take())
        assertNull(successor.take())
        successor.remember(1, false, false, "newer", BrowserPopupProvenance())
        assertFalse(successor.restoreTransferred(transferred))
        assertEquals("newer", successor.take()?.history)
    }

    @Test
    fun undoRetainsExactDraftTextAndSelectionInsteadOfTheRestoredPageUrl() {
        val committed = "https://example.org/previous"
        val restoredPage = "https://example.org/redirected"
        val rawDraft = "  café.example/unsent?q=a b  "
        val editor = StringBuilder(rawDraft)
        val binding = BrowserAddressBinding().apply { bind(committed) }
        val snapshot = requireNotNull(binding.capture(editor, focused = true,
            preserveDraft = false, start = 9, end = 2))
        editor.clear()
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, false, true, "history", BrowserPopupProvenance(), snapshot,
            pageUrl = committed, title = "Previous page")

        val entry = requireNotNull(closed.take())
        val recovered = requireNotNull(entry.address)
        assertSame(snapshot, recovered)
        assertEquals(rawDraft, recovered.text)
        assertTrue(recovered.focused)
        assertTrue(recovered.draft)
        assertFalse(recovered.tooLong)
        assertEquals(rawDraft, recovered.restoredText(restoredPage))
        assertEquals(rawDraft, recovered.restoredText(null))
        assertEquals(9 to 2, recovered.selectionIn(rawDraft))
        assertEquals("history", entry.history)
        assertEquals(committed, entry.pageUrl)
        assertEquals("Previous page", entry.title)
        assertFalse(closed.available)
        assertNull(closed.take())
    }

    @Test
    fun undoKeepsAnUntouchedEditorAsDisplayUrlNotAnUnsubmittedDraft() {
        val committed = "https://example.org/previous"
        val restoredPage = "https://example.org/"
        val binding = BrowserAddressBinding().apply { bind(committed) }
        val snapshot = requireNotNull(binding.capture(committed, focused = true,
            preserveDraft = false, start = 2, end = committed.length))
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, false, true, "history", BrowserPopupProvenance(), snapshot)

        val recovered = requireNotNull(requireNotNull(closed.take()).address)
        assertSame(snapshot, recovered)
        assertEquals(committed, recovered.text)
        assertTrue(recovered.focused)
        assertFalse(recovered.draft)
        assertEquals(restoredPage, recovered.restoredText(restoredPage))
        assertEquals(2 to restoredPage.length, recovered.selectionIn(restoredPage))
    }

    @Test
    fun undoPreservesADeliberatelyClearedAddressEvenWithoutEditorFocus() {
        val committed = "https://example.org/previous"
        val binding = BrowserAddressBinding().apply { bind(committed) }
        val snapshot = requireNotNull(binding.capture("", focused = false,
            preserveDraft = false, start = 0, end = 0))
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, false, true, "history", BrowserPopupProvenance(), snapshot)

        val recovered = requireNotNull(requireNotNull(closed.take()).address)
        assertTrue(recovered.draft)
        assertFalse(recovered.focused)
        assertEquals("", recovered.restoredText(committed))
        assertEquals(0 to 0, recovered.selectionIn(""))
    }

    @Test
    fun replacementAndClearDiscardThePreviouslyRetainedSnapshot() {
        val binding = BrowserAddressBinding()
        val first = requireNotNull(binding.capture("first unsent draft", true, false, 1, 5))
        val second = requireNotNull(binding.capture("second unsent draft", false, false, 2, 7))
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, false, false, null, BrowserPopupProvenance(), first)
        closed.remember(1, false, false, null, BrowserPopupProvenance(), second)
        assertSame(second, requireNotNull(closed.take()).address)
        assertNull(closed.take())

        closed.remember(0, false, false, null, BrowserPopupProvenance(), first)
        closed.remember(1, false, false, null, BrowserPopupProvenance())
        assertNull(requireNotNull(closed.take()).address)

        closed.remember(0, false, false, null, BrowserPopupProvenance(), second)
        closed.clear()
        assertFalse(closed.available)
        assertNull(closed.take())
        closed.remember(0, true, false, null, BrowserPopupProvenance())
        assertNull(requireNotNull(closed.take()).address)
    }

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

    @Test
    fun unfocusedCommittedPageSurvivesMissingHistoryWithoutAnEditorSnapshot() {
        val url = "https://example.org/committed?q=kept#position"
        val binding = BrowserAddressBinding().apply { bind(url) }
        val snapshot = binding.capture(url, focused = false, preserveDraft = false, start = 0, end = 0)
        assertNull(snapshot)
        val opener = BrowserPopupProvenance()
        val popup = opener.child(userGesture = false, operation = 7)
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, true, true, null, popup, snapshot, pageUrl = url, title = "Committed title")

        val entry = requireNotNull(closed.take())
        assertNull(entry.history)
        assertNull(entry.address)
        assertEquals(url, entry.pageUrl)
        assertEquals("Committed title", entry.title)
        assertTrue(entry.hadPage)
        assertSame(popup, entry.popupProvenance)
        assertTrue(entry.popupProvenance.isAutomaticChildOf(opener, 99, restoredOpener = true))
        assertFalse(closed.available)
        assertNull(closed.take())
    }

    @Test
    fun invalidOrOversizedPageUrlsNeverBecomeRetryTargets() {
        val closed = ClosedBrowserTab<String>()
        val invalid = listOf(null, "", "http://example.org/", "javascript:alert(1)", "about:blank",
            "https://user:password@example.org/", "https://", "https://example.org/bad path",
            "https://example.org/\n", "https://example.org/" + "x".repeat(BrowserAddress.MAX_RETAINED_ADDRESS_CHARS))
        for (url in invalid) {
            closed.remember(0, false, true, null, BrowserPopupProvenance(), pageUrl = url)
            val entry = requireNotNull(closed.take())
            assertNull(entry.pageUrl)
            assertTrue(entry.hadPage)
        }
    }

    @Test
    fun maximumLengthHttpsPageUrlIsRetainedWithoutTruncatingItsTarget() {
        val prefix = "https://example.org/?q="
        val url = prefix + "x".repeat(BrowserAddress.MAX_RETAINED_ADDRESS_CHARS - prefix.length)
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, false, true, null, BrowserPopupProvenance(), pageUrl = url)
        assertEquals(url, requireNotNull(closed.take()).pageUrl)
        closed.remember(0, false, true, null, BrowserPopupProvenance(), pageUrl = url + "x")
        assertNull(requireNotNull(closed.take()).pageUrl)
    }

    @Test
    fun retainedTitleUsesTheExistingBoundedDisplayTitleRules() {
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, false, true, null, BrowserPopupProvenance(),
            pageUrl = "https://example.org/", title = "  Café\n\u202e page  ")
        assertEquals("Café page", requireNotNull(closed.take()).title)
        closed.remember(0, false, true, null, BrowserPopupProvenance(), title = "t".repeat(500))
        assertEquals("t".repeat(120), requireNotNull(closed.take()).title)
        closed.remember(0, false, false, null, BrowserPopupProvenance())
        assertNull(requireNotNull(closed.take()).title)
    }

    @Test
    fun replacementAndClearCannotResurrectOldPageMetadata() {
        val closed = ClosedBrowserTab<String>()
        closed.remember(0, false, true, "first history", BrowserPopupProvenance(),
            pageUrl = "https://example.org/first", title = "First")
        closed.remember(1, false, true, null, BrowserPopupProvenance(),
            pageUrl = "https://example.org/second", title = "Second")
        val second = requireNotNull(closed.take())
        assertEquals("https://example.org/second", second.pageUrl)
        assertEquals("Second", second.title)
        assertNull(second.history)

        closed.remember(0, false, true, null, BrowserPopupProvenance(), pageUrl = second.pageUrl, title = second.title)
        closed.remember(0, true, false, null, BrowserPopupProvenance())
        val blank = requireNotNull(closed.take())
        assertNull(blank.pageUrl)
        assertNull(blank.title)
        closed.remember(0, false, true, null, BrowserPopupProvenance(), pageUrl = second.pageUrl, title = second.title)
        closed.clear()
        assertNull(closed.take())
        assertFalse(closed.available)
    }
}
