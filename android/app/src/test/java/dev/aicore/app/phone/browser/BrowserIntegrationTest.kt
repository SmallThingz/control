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
