package dev.aicore.app.phone.browser.cdp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class InstalledBrowserTabTitleTest {
    private fun parsedTitle(title: String): String {
        val page = JSONObject()
            .put("id", "tab-1")
            .put("type", "page")
            .put("url", "about:blank")
            .put("webSocketDebuggerUrl", "ws://localhost/devtools/page/tab-1")
            .put("title", title)
        return OwnedCdpTransport(pid = 0, uid = 0)
            .parseBrowserTabs(JSONArray().put(page).toString()).single().title
    }

    @Test fun dropsTheWholePairWhenOnlyOneCodeUnitFits() {
        val prefix = "a".repeat(255)
        assertEquals(prefix, parsedTitle(prefix + "😀"))
    }

    @Test fun keepsTheWholePairWhenItEndsAtTheLimit() {
        val prefix = "a".repeat(254) + "😀"
        assertEquals(prefix, parsedTitle(prefix + "z"))
    }

    @Test fun asciiRetainsTheFullBudget() {
        val prefix = "a".repeat(256)
        assertEquals(prefix, parsedTitle(prefix))
        assertEquals(prefix, parsedTitle(prefix + "z"))
    }
}
