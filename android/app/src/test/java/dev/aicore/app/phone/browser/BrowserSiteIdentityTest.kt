package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserSiteIdentityTest {
    @Test
    fun onlyCurrentCompletedHttpsPageWithCertificateHasVerifiedOrigin() {
        val committed = "https://example.com/page"
        assertEquals("https://example.com", verifiedBrowserSiteOrigin(true, committed, committed, true))
        assertNull(verifiedBrowserSiteOrigin(false, committed, committed, true))
        assertNull(verifiedBrowserSiteOrigin(true, committed, committed, false))
        assertNull(verifiedBrowserSiteOrigin(true, committed, "https://example.com/redirect", true))
        assertNull(verifiedBrowserSiteOrigin(true, "http://example.com", "http://example.com", true))
        assertNull(verifiedBrowserSiteOrigin(true, null, null, true))
    }
}
