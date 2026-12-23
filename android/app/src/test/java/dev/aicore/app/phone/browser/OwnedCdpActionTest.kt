package dev.aicore.app.phone.browser

import dev.aicore.app.phone.browser.cdp.OwnedCdpAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnedCdpActionTest {
    @Test fun openRequiresAnExplicitHttpsUrlWithoutCredentials() {
        val open = OwnedCdpAction.OPEN
        assertTrue(open.accepts("https://example.org/docs?q=one#section"))
        assertTrue(open.accepts("HTTPS://example.org/"))
        for (value in listOf("", "example.org", "http://example.org/", "file:///tmp/index.html",
            "javascript:alert(1)", "https://user:secret@example.org/", "https://example.org:65536/",
            "https://example.org/a b", "https://example.org/" + "x".repeat(2048))) {
            assertFalse(value, open.accepts(value))
        }
    }

    @Test fun historyAndReloadHaveNoCallerSuppliedArguments() {
        val history = OwnedCdpAction.entries.filter { it != OwnedCdpAction.OPEN }
        assertEquals(listOf(-1, 1, 0), history.map { it.historyOffset })
        for (action in history) {
            assertTrue(action.accepts(""))
            assertFalse(action.accepts("https://example.org/"))
        }
    }
}
