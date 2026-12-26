package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserIntegrationTest {
    @Test fun acceptsOnlyWebLinksAndUpgradesCleartext() {
        assertEquals("https://example.org/path?a=1#part", browserLink("http://example.org/path?a=1#part"))
        assertEquals("https://example.org/", browserLink("https://example.org/"))
        listOf(null, "intent://a", "content://data", "file:///a", "javascript:alert(1)",
            "https://user@example.org/", "http://example.org/\n").forEach { assertNull(browserLink(it)) }
    }

    @Test fun authorizationEntryAndCallbackNeverUseOrdinaryCleartextUpgrade() {
        val google = "https://accounts.google.com/o/oauth2/v2/auth?response_type=code&client_id=fixture&redirect_uri=fixture"
        assertEquals(google, browserLink(google))
        assertNull(browserLink(google.replace("https://", "http://")))
        assertNull(browserLink(google + "%GG"))
        val callback = "http://localhost:32123/?code=synthetic&state=state"
        assertNull(browserLink(callback))
        assertNull(browserLink(callback.replace("http://", "https://")))
        assertNull(browserLink("http://localhost:32123/?%63ode=synthetic"))
        assertNull(browserLink("http://localhost:32123/?error=synthetic"))
        assertNull(browserLink("http://localhost:32123/#access_token=synthetic"))
        assertNull(browserLink("https://localhost:32123/#?%63ode=synthetic"))
        assertEquals("https://localhost:32123/#section", browserLink("http://localhost:32123/#section"))
        assertEquals("https://localhost:32123/#code", browserLink("http://localhost:32123/#code"))
        assertEquals("https://localhost:32123/ordinary#code=example", browserLink("http://localhost:32123/ordinary#code=example"))
        val lateCallback = "http://localhost:32123/?" + "unrelated=&".repeat(100) + "code=synthetic"
        assertNull(browserLink(lateCallback))
        val longCallback = "http://localhost:32123/?unrelated=" + "x".repeat(20_000) + "&code=synthetic"
        assertNull(browserLink(longCallback))
        assertEquals("https://localhost:32123/?view=ordinary", browserLink("http://localhost:32123/?view=ordinary"))
        assertEquals("https://accounts.google.com/help", browserLink("http://accounts.google.com/help"))
    }

    @Test fun credentialSettingsFallbackNeverOpensUnrelatedAccountSync() {
        for (workingRoute in listOf(0, 1, -1)) {
            val calls = mutableListOf<Pair<String, String?>>()
            val opened = openCredentialProviderSettings("synthetic.browser") { action, target ->
                calls += action to target
                calls.lastIndex == workingRoute
            }
            val scoped = "android.settings.CREDENTIAL_PROVIDER" to "synthetic.browser"
            assertEquals(if (workingRoute == 0) listOf(scoped)
                else listOf(scoped, "android.settings.CREDENTIAL_PROVIDER" to null), calls)
            assertEquals(workingRoute >= 0, opened)
        }
    }

    @Test fun standaloneScopeIsRestrictedToTheInstallingOrigin() {
        val target = WebAppTarget.resolve("https://example.org/app/", "https://example.org/app/start", "https://example.org/app/")
        assertTrue(target.contains("https://example.org/app/inbox?q=1"))
        assertFalse(target.contains("https://example.org/app/../elsewhere"))
        assertFalse(target.contains("https://example.org/app2/"))
        assertFalse(target.contains("https://example.org:123/app/"))
        assertFalse(target.contains("https://example.org.evil.invalid/app/"))
    }

    @Test fun unrelatedManifestFallsBackToCurrentDocument() {
        val page = "https://example.org/app/index.html"
        assertEquals(WebAppTarget(page, "https://example.org/app/"),
            WebAppTarget.resolve(page, "https://other.invalid/start", "https://example.org/unrelated/"))
    }
}
