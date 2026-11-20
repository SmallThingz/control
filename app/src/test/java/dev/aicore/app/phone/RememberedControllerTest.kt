package dev.aicore.app.phone

import java.io.ByteArrayInputStream
import java.io.EOFException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RememberedControllerTest {
    private val profile = RememberedControllerProfile("12345678-1234-1234-1234-123456789abc", "Laptop",
        RememberedControllerKind.EXISTING_BRIDGE_PAIRING, "https://Bridge.example:8443/")
    private val fixtureBearer = "0123456789abcdef".repeat(4)

    @Test fun preservesTypeAndExactOriginWithoutLoggingBearer() {
        for (expected in listOf(profile, profile.copy(kind = RememberedControllerKind.ON_DEVICE_MCP, origin = null))) {
            val encoded = RememberedControllerRecord.encode(expected, fixtureBearer)
            val record = decode(encoded)
            assertEquals(expected, record.profile)
            val result = record.loadForStart(expected) { true }
            assertTrue(result is RememberedControllerRead.Ready)
            val credentials = (result as RememberedControllerRead.Ready).value
            assertEquals(expected, credentials.profile)
            assertEquals(fixtureBearer, credentials.bearer)
            assertFalse(result.toString().contains(fixtureBearer))
        }
    }

    @Test fun requiresAnExactSupportedOriginForExistingBridgeOnly() {
        assertEquals("http://127.0.0.1:8765", profile.copy(origin = "http://127.0.0.1:8765").origin)
        for (origin in listOf(null, "http://bridge.example", "https://a@bridge.example", "https://bridge.example/mcp",
            "https://bridge.example/?q=1", "https://bridge.example/#top", "https://bridge.example:65536", " https://bridge.example")) {
            assertThrows(IllegalArgumentException::class.java) { profile.copy(origin = origin) }
        }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(kind = RememberedControllerKind.ON_DEVICE_MCP) }
    }

    @Test fun refusesChangedOrCancelledAdmission() {
        val record = decode(RememberedControllerRecord.encode(profile, fixtureBearer))
        val newer = profile.copy(id = "98765432-4321-4321-4321-987654321abc")
        assertEquals(RememberedControllerRead.Changed, record.loadForStart(newer) { true })
        assertEquals(RememberedControllerRead.Cancelled, record.loadForStart(profile) { false })
    }

    @Test fun rejectsWrongBearerAndUnboundedOrIncompleteRecords() {
        assertThrows(IllegalArgumentException::class.java) { RememberedControllerRecord.encode(profile, "BAD") }
        val encoded = RememberedControllerRecord.encode(profile, fixtureBearer)
        assertThrows(EOFException::class.java) { decode(encoded.copyOf(encoded.size - 1)) }
        assertThrows(IllegalArgumentException::class.java) { decode(encoded + byteArrayOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { decode(byteArrayOf(-1, -1)) }
    }

    private fun decode(encoded: ByteArray) = RememberedControllerRecord.read(ByteArrayInputStream(encoded))
}
