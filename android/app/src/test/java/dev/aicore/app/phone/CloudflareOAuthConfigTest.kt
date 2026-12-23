package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class CloudflareOAuthConfigTest {
    private val key = "a".repeat(64)
    private val first = "00000000-0000-4000-8000-000000000001"
    private val next = "00000000-0000-4000-8000-000000000002"
    private fun config(origin: String = "https://control.example.com", owner: String = key) =
        requireNotNull(CloudflareOAuthConfig.fromFields(origin, owner))

    @Test fun publicConnectionUsesTheExactAppliedOriginAndCallback() {
        assertEquals("https://control.example.com/mcp", config().serverUrl)
        assertEquals("https://control.example.com:8443/mcp", config("https://control.example.com:8443").serverUrl)
        assertEquals("remote-control", CloudflareOAuthConfig.SCOPE)
        assertEquals("https://chatgpt.com/connector_platform_oauth_redirect", CloudflareOAuthConfig.REDIRECT_URI)
    }

    @Test fun rejectsOriginsThatCouldRedirectCredentialsOrChangeTheResource() {
        for (origin in listOf("http://control.example.com", "https://control.example.com/", "https://control.example.com/mcp",
            "https://user:secret@control.example.com", "https://control.example.com?x=1", "https://control.example.com#x",
            "https://control.example.com:0", "https://control.example.com:65536", "https://", "https://control.example.com\n",
            "https://control.example.com/%2f", "https://control.example.com\\other")) {
            assertFalse(origin, CloudflareOAuthConfig.validOrigin(origin))
        }
    }

    @Test fun ownerKeyMustBeIndependentPrintableBoundedMaterial() {
        assertTrue(CloudflareOAuthConfig.validOwnerKey("a".repeat(32)))
        assertTrue(CloudflareOAuthConfig.validOwnerKey("a".repeat(256)))
        for (value in listOf("a".repeat(31), "a".repeat(257), "a".repeat(32) + "\n",
            "a".repeat(32) + " ", "a".repeat(32) + "é")) assertFalse(CloudflareOAuthConfig.validOwnerKey(value))
        assertFalse(config().toString().contains(key))
        assertFalse(StoredCloudflareOAuth(config(), first).toString().contains(key))
    }

    @Test fun unchangedApplyKeepsTheLiveDurableTokenGeneration() {
        val saved = StoredCloudflareOAuth(config(), first)
        val unchanged = StoredCloudflareOAuth.forCommit(config(), saved, imported = false) { error("must not rotate") }
        assertEquals(first, unchanged.generation)
        assertEquals("control-4c6d9f34055f88a0f6201bb2921f5148410c9b88aa77b4eb54080bafe2eb9edf", saved.fallbackClientId)
        assertEquals(saved.fallbackClientId, unchanged.fallbackClientId)
    }

    @Test fun ownerAndOriginChangesNeverReuseAnOldTokenState() {
        val saved = StoredCloudflareOAuth(config(), first)
        assertEquals(next, StoredCloudflareOAuth.forCommit(config(owner = "b".repeat(64)), saved, false) { next }.generation)
        assertEquals(next, StoredCloudflareOAuth.forCommit(config(origin = "https://other.example.com"), saved, false) { next }.generation)
        assertEquals(first, saved.generation)
        assertNotEquals(saved.fallbackClientId, StoredCloudflareOAuth(config(), next).fallbackClientId)
    }

    @Test fun importingEvenAnIdenticalOwnerCannotRestoreOldRefreshCredentials() {
        val saved = StoredCloudflareOAuth(config(), first)
        assertEquals(next, StoredCloudflareOAuth.forCommit(config(), saved, imported = true) { next }.generation)
    }

    @Test fun removingSavedConfigurationPreventsIdenticalReconfigurationFromReusingGrants() {
        val retained = StoredCloudflareOAuth(config(), first)
        val afterRemoval = StoredCloudflareOAuth.forCommit(config(), previous = null, imported = false) { next }
        assertNotEquals(retained.generation, afterRemoval.generation)
        assertEquals(next, afterRemoval.generation)
    }

    @Test fun rejectsStatePathTraversal() {
        for (generation in listOf("../oauth", "/tmp/oauth", "", "$first/../other")) {
            assertThrows(IllegalArgumentException::class.java) { StoredCloudflareOAuth(config(), generation) }
        }
    }
}
