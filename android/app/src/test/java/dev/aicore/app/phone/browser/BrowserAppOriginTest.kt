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

    @Test fun externalAppAddressCannotReplayCallbackShapedLocalhost() {
        val origin = BrowserAppOrigin(first)
        assertTrue(origin.externalAddress(URI("https://localhost:41234/?view=main")))
        assertTrue(origin.externalAddress(URI("https://localhost:41234/health?code=diagnostic")))
        assertFalse(origin.externalAddress(URI("https://localhost:41234/?code=synthetic_only")))
        assertFalse(origin.externalAddress(URI("https://localhost:041234/?code=synthetic_only")))
        assertFalse(origin.externalAddress(URI("https://localhost.:41234/?code=synthetic_only")))
        assertFalse(origin.externalAddress(URI("https://localhost:41234/health/..?code=synthetic_only")))
        assertFalse(origin.externalAddress(URI("https://localhost:41234/%2e?code=synthetic_only")))
        assertTrue(origin.externalAddress(URI("https://localhost:41234//?code=diagnostic")))
        assertFalse(origin.externalAddress(URI("https://localhost:41234/#id_token=synthetic_only")))
    }

    @Test fun localPathsRejectTraversalAndPrivateMetadata() {
        val origin = BrowserAppOrigin(first)
        assertEquals("ui/a b.js", origin.assetPath(URI(origin.entry + "ui/a%20b.js?v=1")))
        for (path in listOf("start.sh", "backend.port", "title.txt", ".installation", "../a.js",
            "x/%2E%2E/a.js", "x%2fa.js", "x/%5ca.js", ".private/a.js", "x//a.js")) {
            assertEquals(path, null, origin.assetPath(URI(origin.entry + path)))
        }
        assertEquals(null, origin.assetPath(URI("https://example.com/ui/a.js")))
    }

    @Test fun backendRequiresApprovalAndExactLoopbackAuthority() {
        val api = URI("http://127.0.0.1:8123/api")
        assertFalse(BrowserAppNetworkBackend(8123, false).permits(api))
        assertFalse(BrowserAppNetworkBackend(null, true).permits(api))
        val backend = BrowserAppNetworkBackend(8123, true)
        assertTrue(backend.permits(api))
        val loopback = "http://127.0.0.1:8123"
        val directives = appContentPolicy(backend).split(';').filter { loopback in it }
        assertEquals(listOf(" connect-src 'self' https: $loopback"), directives)
        assertFalse(appContentPolicy(BrowserAppNetworkBackend(8123, false)).contains(loopback))
        for (host in listOf("127.0.0.1:8124", "user@127.0.0.1:8123", "localhost:8123",
            "127.0.0.2:8123", "127.0.0.1.example.org:8123")) {
            assertFalse(host, backend.permits(URI("http://$host/api")))
        }
    }
}
