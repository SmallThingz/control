package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class QuickCloudflareCommandTest {
    @Test fun quickTunnelSendsTheOwnedMcpAuthorityToTheOrigin() {
        for (mcpPort in listOf(1024, 23456, 65535)) {
            val origin = "http://127.0.0.1:$mcpPort"
            val args = QuickCloudflareConnector.TunnelCommand(origin).arguments(metricsPort = 43210)
            assertEquals(listOf("tunnel", "--no-autoupdate", "--loglevel", "info", "--output", "json",
                "--metrics", "127.0.0.1:43210", "--url", origin, "--http-host-header", "127.0.0.1:$mcpPort"), args)
        }
    }

    @Test fun commandRejectsForeignOrNoncanonicalLeaseOrigins() {
        for (origin in listOf("https://127.0.0.1:23456", "http://example.invalid:23456",
            "http://localhost:23456", "http://127.0.0.1@other.invalid:23456", "http://user@127.0.0.1:23456",
            "http://127.0.0.1", "http://127.0.0.1:1023", "http://127.0.0.1:65536", "http://127.0.0.1:023456",
            "http://127.0.0.1:23456/", "http://127.0.0.1:23456?x", "http://127.0.0.1:23456#x")) {
            assertThrows(origin, IllegalArgumentException::class.java) { QuickCloudflareConnector.TunnelCommand(origin) }
        }
    }
}
