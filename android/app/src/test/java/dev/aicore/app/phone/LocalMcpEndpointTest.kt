package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalMcpEndpointTest {
    @Test fun defaultUsesOnlyLoopbackAndThisVariantsMcpPort() {
        val endpoint = LocalMcpEndpoint.default
        assertEquals("127.0.0.1", endpoint.host)
        assertEquals(PhoneRuntimeEndpoints.current.mcpPort, endpoint.port)
        assertEquals(PhoneRuntimeEndpoints.current.mcpUrl, endpoint.serverUrl)
        assertNull(endpoint.publicOrigin)
        assertFalse(endpoint.toSettingsJson().has("publicOrigin"))
        assertEquals(endpoint, endpoint.toSettingsJson().toLocalMcpEndpoint())
    }

    @Test fun requiresConcreteNumericBindAddressAndDistinctUnprivilegedPort() {
        for (host in listOf("", "localhost", "0.0.0.0", "255.255.255.255", "224.0.0.1", "256.0.0.1",
            "127.00.0.1", "127.1", "0x7f000001", "::1", "192.0.2.1/24", "192.0.2.1:8100")) {
            assertNull(host, LocalMcpEndpoint.fromFields(host, "8100"))
        }
        for (port in listOf("", "1023", "65536", "0", "-1", "1e4", "1.23", "+8100", "08100",
            PhoneRuntimeEndpoints.current.pairPort.toString())) {
            assertNull(port, LocalMcpEndpoint.fromFields("192.0.2.1", port))
        }
        for (port in listOf("1024", "65535")) assertNotNull(LocalMcpEndpoint.fromFields("192.0.2.1", port))
    }

    @Test fun forwardedClientsUseAnExplicitAuthorityIndependentOfTheListener() {
        val direct = LocalMcpEndpoint("192.0.2.5", 8100)
        assertEquals("http://192.0.2.5:8100/mcp", direct.serverUrl)
        val nat = direct.copy(publicOrigin = "http://203.0.113.9:9210")
        assertEquals("http://203.0.113.9:9210", nat.publicOrigin)
        assertEquals("http://203.0.113.9:9210/mcp", nat.serverUrl)
        assertEquals(nat, nat.toSettingsJson().toLocalMcpEndpoint())
        val proxy = requireNotNull(LocalMcpEndpoint.fromFields(direct.host, "8100", "HTTPS://MCP.example.com:443/"))
        assertEquals("https://mcp.example.com", proxy.publicOrigin)
        assertEquals("https://mcp.example.com/mcp", proxy.serverUrl)
        assertEquals(direct.host, proxy.host)
        assertEquals(direct.port, proxy.port)
    }

    @Test fun refusesAmbiguousOrNonOriginPublicUrls() {
        for (origin in listOf("*", "http://*.example.com", "https://user:pass@host", "http://192.168.1.1:",
            "http://127.1", "http://0x7f000001", "http://0177.0.0.1", "http://0.0.0.0", "http://[::1]",
            "http://host:00080", "http://host:0", "http://host:65536", "https://host/path", "https://host?x",
            "https://host#x", "https://example.com%2f@host", "https://host\\@other", "file://host",
            "http://example.com\n", "https://example.com.", "http://host/path/..")) {
            assertNull(origin, LocalMcpEndpoint.fromFields("127.0.0.1", "8100", origin))
        }
    }
}
