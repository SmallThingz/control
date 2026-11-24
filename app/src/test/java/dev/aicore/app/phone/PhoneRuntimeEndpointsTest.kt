package dev.aicore.app.phone

import dev.aicore.app.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.URI

class PhoneRuntimeEndpointsTest {
    @Test fun compiledVariantKeepsProductionDefaultsAndIsolatesQa() {
        val endpoints = PhoneRuntimeEndpoints.current
        if (BuildConfig.BUILD_TYPE == "uiQa") {
            assertEquals("app.smallthingz.control.uiqa.cloud", BuildConfig.APPLICATION_ID)
            assertEquals(18765, endpoints.pairPort)
            assertEquals(18766, endpoints.mcpPort)
            assertFalse(BuildConfig.DEBUG)
        } else {
            assertEquals(8765, endpoints.pairPort)
            assertEquals(8766, endpoints.mcpPort)
        }
        assertEquals(BuildConfig.BUILD_TYPE == "privateQa", BuildConfig.PRIVATE_CHATGPT_BOOTSTRAP)
    }

    @Test fun derivesBothClientsFromTheSameImmutablePorts() {
        for ((pairPort, mcpPort) in listOf(8765 to 8766, 18765 to 18766, 1024 to 65535)) {
            val endpoints = PhoneRuntimeEndpoints(pairPort, mcpPort)
            val pair = URI(endpoints.pairOrigin)
            val mcp = URI(endpoints.mcpUrl)
            for (uri in listOf(pair, mcp)) {
                assertEquals("http", uri.scheme)
                assertEquals("127.0.0.1", uri.host)
                assertEquals(null, uri.userInfo)
                assertEquals(null, uri.query)
                assertEquals(null, uri.fragment)
            }
            assertEquals(pairPort, pair.port)
            assertEquals("", pair.path)
            assertEquals(mcpPort, mcp.port)
            assertEquals("/mcp", mcp.path)
            assertEquals(endpoints.mcpUrl, "${endpoints.mcpOrigin}/mcp")
        }
    }

    @Test fun rejectsPrivilegedOverflowingAndDuplicatePorts() {
        for (invalid in listOf(Int.MIN_VALUE, -1, 0, 1, 1023, 65536, 65536 + 18765, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { PhoneRuntimeEndpoints(invalid, 18766) }
            assertThrows(IllegalArgumentException::class.java) { PhoneRuntimeEndpoints(18765, invalid) }
        }
        for (same in listOf(1024, 8765, 18765, 65535)) {
            assertThrows(IllegalArgumentException::class.java) { PhoneRuntimeEndpoints(same, same) }
        }
    }
}
