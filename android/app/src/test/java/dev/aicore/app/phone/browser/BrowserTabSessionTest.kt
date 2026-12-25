package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabSessionTest {
    @Test fun keepsOrderTitlesBlankTabsAndSeparatePreviewsForTheSameUrl() {
        val session = BrowserTabSession(listOf(
            BrowserTabSession.Entry("https://example.org/page?q=one", "First", "a".repeat(32)),
            BrowserTabSession.Entry(null, null, null),
            BrowserTabSession.Entry("https://example.org/page?q=one", "Second", "b".repeat(32)),
        ), 2)
        assertEquals(session, BrowserTabSession.decode(session.encode()))
    }

    @Test fun rejectsUnsafeTargetsAndNeverReadsArbitraryPreviewPaths() {
        val session = BrowserTabSession(listOf(
            BrowserTabSession.Entry("file:///private", "unsafe", "a".repeat(32)),
            BrowserTabSession.Entry("https://example.org/", "Valid", "../private"),
        ), 0)
        val restored = requireNotNull(BrowserTabSession.decode(session.encode()))
        assertEquals(BrowserTabSession.Entry(null, null, null), restored.tabs.first())
        assertNull(restored.tabs.last().preview)
        assertNull(BrowserTabSession.decode("broken"))
        assertNull(BrowserTabSession.decode(session.copy(selected = 3).encode()))
    }

    @Test fun restoredPopupStillCountsAgainstItsOpener() {
        val session = BrowserTabSession(listOf(
            BrowserTabSession.Entry("https://example.org/child", null, null, true, 1),
            BrowserTabSession.Entry("https://example.org/", null, null),
            BrowserTabSession.Entry("https://example.org/orphan", null, null, true, -1),
        ), 0)
        val lineage = requireNotNull(BrowserTabSession.decode(session.encode())).popupLineage()
        assertTrue(lineage[0].isAutomaticChildOf(lineage[1], 42, restoredOpener = true))
        assertTrue(lineage[2].isAutomaticPopup)
        assertFalse(lineage[2].isAutomaticChildOf(lineage[1], 42, restoredOpener = true))
    }

    @Test fun ignoresJitterAndRevealsOnReverseScrollOrAtTop() {
        val motion = BrowserScrollDirection(8)
        assertFalse(motion.hidden(40, 0, 50, false))
        assertTrue(motion.hidden(52, 40, 50, false))
        assertTrue(motion.hidden(49, 52, 50, true))
        assertTrue(motion.hidden(51, 49, 50, true))
        assertTrue(motion.hidden(44, 51, 50, true))
        assertFalse(motion.hidden(42, 44, 50, true))
        assertFalse(motion.hidden(0, 1, 50, true))
    }
}
