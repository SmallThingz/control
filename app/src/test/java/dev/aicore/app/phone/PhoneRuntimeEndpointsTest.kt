package dev.aicore.app.phone

import dev.aicore.app.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class PhoneRuntimeEndpointsTest {
    @Test fun compiledVariantKeepsProductionDefaultsAndIsolatesQa() {
        val endpoints = PhoneRuntimeEndpoints.current
        val expectedPorts = when (BuildConfig.BUILD_TYPE) {
            "diagnostic" -> {
                assertTrue(BuildConfig.DEBUG)
                assertEquals("app.smallthingz.control.diagnostic", BuildConfig.APPLICATION_ID)
                28765 to 28766
            }
            "uiQa" -> {
                assertFalse(BuildConfig.DEBUG)
                // The manual review adapter keeps uiQa but isolates its package and listeners.
                when (BuildConfig.APPLICATION_ID) {
                    "app.smallthingz.control.uiqa.cloud" -> 18765 to 18766
                    "app.smallthingz.control.uiqa.review20261127" -> 28765 to 28766
                    else -> throw AssertionError("Unexpected uiQa application ID: ${BuildConfig.APPLICATION_ID}")
                }
            }
            "debug", "release", "privateQa" -> {
                assertEquals("app.smallthingz.control", BuildConfig.APPLICATION_ID)
                8765 to 8766
            }
            else -> throw AssertionError("Unexpected build type: ${BuildConfig.BUILD_TYPE}")
        }
        assertEquals(expectedPorts.first, endpoints.pairPort)
        assertEquals(expectedPorts.second, endpoints.mcpPort)
        assertEquals(BuildConfig.BUILD_TYPE == "privateQa", BuildConfig.PRIVATE_CHATGPT_BOOTSTRAP)
    }

    @Test fun derivesBothClientsFromTheSameImmutablePorts() {
        for ((pairPort, mcpPort) in listOf(8765 to 8766, 18765 to 18766, 28765 to 28766, 1024 to 65535)) {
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
