package dev.aicore.app.phone.browser

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserAppOriginTest {
    private val first = "1".repeat(32)
    private val second = "2".repeat(32)

    @Test fun usesInstallationIdentityAsDistinctRegistrableHost() {
        val firstHost = browserAppHost(first)
        val secondHost = browserAppHost(second)
        assertEquals("$first-control-app.invalid", firstHost)
        assertNotEquals(firstHost, secondHost)
        assertThrows(IllegalArgumentException::class.java) { browserAppHost("../other") }
    }

    @Test fun onlyServesItsOwnHttpsEntryAndIndexDocument() {
        val origin = BrowserAppOrigin(first)
        val host = browserAppHost(first)
        assertTrue(origin.isEntry(URI(origin.entry)))
        assertTrue(origin.isEntry(URI("${origin.entry}index.html?view=main")))
        assertFalse(origin.isEntry(URI("https://${browserAppHost(second)}/")))
        assertFalse(origin.isEntry(URI("https://$host:443/")))
        assertFalse(origin.isEntry(URI("https://user@$host/")))
        assertFalse(origin.isEntry(URI("https://$host/style.css")))
        assertFalse(origin.isEntry(URI("http://$host/")))
    }

    @Test fun externalAddressRequiresRealHttpsAuthority() {
        val origin = BrowserAppOrigin(first)
        assertTrue(origin.externalAddress(URI("https://example.com/reports")))
        for (address in listOf(origin.entry, "https://${browserAppHost(second)}/", "https://example.invalid./",
            "http://example.com/", "https://user@example.com/", "https://example.com:0/", "content://local/page",
            "file:///android_asset/index.html", "intent://example.com/", "javascript:alert(0)")) {
            assertFalse(address, origin.externalAddress(URI(address)))
        }
    }
}
