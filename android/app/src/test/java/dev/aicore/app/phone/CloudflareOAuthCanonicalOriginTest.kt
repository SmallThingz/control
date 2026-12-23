package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class CloudflareOAuthCanonicalOriginTest {
    private val key = "a".repeat(64)
    private val origin = "https://control-android-qa-20261125.sanyambrar.com"

    private fun rejects(vararg values: String) {
        for (value in values) {
            assertFalse(value, CloudflareOAuthConfig.validOrigin(value))
            // Apply, import and stored-record loading all construct through this same boundary.
            assertNull(value, CloudflareOAuthConfig.fromFields(value, key))
        }
    }

    @Test fun explicitDefaultPortCannotBeCommitted() {
        rejects("$origin:443", "$origin:0443", "https://[::1]:443")
    }

    @Test fun hostAndSchemeCaseCannotBeCommitted() {
        rejects("https://CONTROL.example.com", "https://Control.Example.Com", "HTTPS://control.example.com")
    }

    @Test fun portSpellingMustAlreadyBeCanonical() {
        rejects("$origin:", "$origin:08443", "$origin:00080")
    }

    @Test fun numericHostSpellingsCannotChangeUnderNativeUrlParsing() {
        rejects("https://0177.0.0.1", "https://127.000.0.1", "https://127.1", "https://2130706433",
            "https://0x7f000001", "https://127.0.0.1.", "https://example.123", "https://example.0xff")
    }

    @Test fun ipv6MustAlreadyHaveCanonicalCompressionAndCase() {
        rejects("https://[0:0:0:0:0:0:0:1]", "https://[2001:0db8::1]", "https://[2001:DB8::1]",
            "https://[2001:db8:0:0:1::1]", "https://[fe80::1%25eth0]")
    }

    @Test fun urlSyntaxNormalizationsCannotReachStorage() {
        rejects("$origin/", "$origin/.", "$origin/a/..", "$origin?", "$origin#", "https://@control.example.com",
            "https://%63ontrol.example.com", "https://control.example.com\\", " $origin", "$origin\n")
    }

    @Test fun canonicalOriginsRetainExactResourceIdentity() {
        for (value in listOf(origin, "$origin:8443", "$origin:80", "https://127.0.0.1", "https://[::1]",
            "https://[2001:db8::1]:8443", "https://xn--bcher-kva.example", "https://control.example.com.")) {
            assertTrue(value, CloudflareOAuthConfig.validOrigin(value))
            val config = requireNotNull(CloudflareOAuthConfig.fromFields(value, key))
            assertEquals(value, config.publicOrigin)
            assertEquals("$value/mcp", config.serverUrl)
        }
    }

    @Test fun actualOriginChangesStillAllocateIndependentState() {
        val first = "00000000-0000-4000-8000-000000000001"
        val next = "00000000-0000-4000-8000-000000000002"
        fun config(value: String) = requireNotNull(CloudflareOAuthConfig.fromFields(value, key))
        val saved = StoredCloudflareOAuth(config(origin), first)
        assertEquals(first, StoredCloudflareOAuth.forCommit(config(origin), saved, false) { error("unexpected rotation") }.generation)
        for (value in listOf("$origin:8443", "https://other.example.com")) {
            assertEquals(next, StoredCloudflareOAuth.forCommit(config(value), saved, false) { next }.generation)
        }
        assertEquals(next, StoredCloudflareOAuth.forCommit(config(origin), saved, true) { next }.generation)
        assertEquals(first, saved.generation)
    }
}
