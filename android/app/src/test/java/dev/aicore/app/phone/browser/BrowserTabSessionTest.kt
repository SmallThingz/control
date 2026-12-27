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

    @Test fun callbackShapedHttpsLocalhostIsNeverSerializedOrRestored() {
        val preview = "c".repeat(32)
        val ordinary = BrowserTabSession.Entry("https://localhost:41234/?view=main", "Local page", "a".repeat(32))
        val blank = BrowserTabSession.Entry(null, null, null)
        for (address in listOf("localhost:41234/", "localhost:041234/", "localhost.:41234/",
                "localhost:41234/./", "localhost:41234/health/..", "localhost:41234/%2e")) {
            for (extra in listOf("", "&bad=%zz")) {
                val callback = "https://$address?code=synthetic_only&state=Synthetic_State_Only_123456789$extra"
                val encoded = BrowserTabSession(listOf(BrowserTabSession.Entry(callback, "Callback", preview), ordinary), 1).encode()
                assertFalse(encoded.contains("synthetic_only"))
                assertFalse(encoded.contains("Callback")); assertFalse(encoded.contains(preview))
                assertEquals(listOf(blank, ordinary), requireNotNull(BrowserTabSession.decode(encoded)).tabs)
                // Simulate a session saved before the sanitization was corrected.
                val legacy = """{"selected":0,"tabs":[{"url":"$callback","title":"Callback","preview":"$preview"}]}"""
                assertEquals(listOf(blank), requireNotNull(BrowserTabSession.decode(legacy)).tabs)
            }
        }
    }

    @Test fun malformedMicrosoftAuthorizationNeverSerializesOrRestoresTabPayload() {
        val entry = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
        val ordinary = BrowserTabSession.Entry("https://login.microsoftonline.com/common/login?view=normal", "Normal", "a".repeat(32))
        val blank = BrowserTabSession.Entry(null, null, null)
        val preview = "c".repeat(32)
        for (address in listOf("$entry?state=synthetic_marker#fragment",
                "$entry?state=synthetic_marker&padding=${"x".repeat(17 * 1024)}",
                "$entry?state=synthetic_marker&bad=%zz")) {
            val encoded = BrowserTabSession(listOf(BrowserTabSession.Entry(address,"Authorization",preview),ordinary),1).encode()
            assertFalse(encoded.contains("synthetic_marker")); assertFalse(encoded.contains("Authorization")); assertFalse(encoded.contains(preview))
            assertEquals(listOf(blank,ordinary),requireNotNull(BrowserTabSession.decode(encoded)).tabs)
            val legacy = """{"selected":0,"tabs":[{"url":"$address","title":"Authorization","preview":"$preview"}]}"""
            assertEquals(listOf(blank),requireNotNull(BrowserTabSession.decode(legacy)).tabs)
        }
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
