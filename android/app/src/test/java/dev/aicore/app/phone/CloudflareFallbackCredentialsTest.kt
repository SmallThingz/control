package dev.aicore.app.phone

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class CloudflareFallbackCredentialsTest {
    private val origin = "https://managed.example.com"

    private fun prepared() = CloudflarePreparedNamedSetup(
        CloudflareNamedBinding("account", "tunnel", "zone", "dns", origin, "epoch", "fingerprint", emptyList()),
        CloudflareSecret.of("cloudflare-issued-connector"),
    )

    @Test fun rotateAllCreatesTwoIndependent256BitSecretsOnEveryCall() {
        val encodings = mutableSetOf<String>()
        repeat(32) {
            val pair = CloudflareFallbackCredentials.generate()
            val owner = Base64.getUrlDecoder().decode(pair.ownerKey)
            assertEquals(32, owner.size)
            assertNotNull(McpBearer.supplied(pair.clientBearer))
            assertTrue(encodings.add(owner.toHexString()))
            assertTrue(encodings.add(pair.clientBearer))
            assertFalse(pair.toString().contains(pair.ownerKey))
            assertFalse(pair.toString().contains(pair.clientBearer))
        }
    }

    @Test fun newManagedSetupHasACompleteStableDraftAndRetainsCloudflareValues() {
        val setup = prepared()
        val pair = setup.fallbackForDraft(null, null)
        val repeated = setup.fallbackForDraft(null, null)
        assertEquals(pair.ownerKey, repeated.ownerKey)
        assertEquals(pair.clientBearer, repeated.clientBearer)
        val next = prepared().fallbackForDraft(null, null)
        assertNotEquals(pair.ownerKey, next.ownerKey)
        assertNotEquals(pair.clientBearer, next.clientBearer)
        assertEquals("cloudflare-issued-connector", setup.connectorToken.value())
        assertEquals(origin, setup.binding.publicOrigin)
    }

    @Test fun resumeFillsOnlyMissingCredentialsAndKeepsTheSharedClientAcrossOrigins() {
        val setup = prepared()
        val previous = checkNotNull(CloudflareOAuthConfig.fromFields(origin, "o".repeat(40)))
        val bearer = "a".repeat(64)
        assertEquals(previous.ownerKey, setup.fallbackForDraft(previous, null).ownerKey)
        assertEquals(bearer, setup.fallbackForDraft(null, bearer).clientBearer)
        val complete = setup.fallbackForDraft(previous, bearer)
        assertEquals(previous.ownerKey, complete.ownerKey)
        assertEquals(bearer, complete.clientBearer)
        val other = checkNotNull(CloudflareOAuthConfig.fromFields("https://other.example.com", previous.ownerKey))
        val moved = setup.fallbackForDraft(other, bearer)
        assertNotEquals(other.ownerKey, moved.ownerKey)
        assertEquals(bearer, moved.clientBearer)
    }

    @Test fun malformedOrReusedStoredBearerCannotProduceAPartialPair() {
        val setup = prepared()
        val previous = checkNotNull(CloudflareOAuthConfig.fromFields(origin, "a".repeat(64)))
        assertThrows(IllegalArgumentException::class.java) { setup.fallbackForDraft(previous, "") }
        assertThrows(IllegalArgumentException::class.java) { setup.fallbackForDraft(previous, previous.ownerKey) }
    }
}
