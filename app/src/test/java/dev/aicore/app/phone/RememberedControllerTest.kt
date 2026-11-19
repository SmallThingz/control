package dev.aicore.app.phone

import java.io.ByteArrayInputStream
import java.io.EOFException
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RememberedControllerTest {
    private val profile = RememberedControllerProfile("12345678-1234-1234-1234-123456789abc", "Laptop",
        RememberedControllerKind.EXISTING_BRIDGE_PAIRING, "https://Bridge.example:8443/")
    private val fixtureBearer = "0123456789abcdef".repeat(4)
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

    @Test fun preservesTypeAndExactOriginWithoutExposingBearer() {
        for (expected in listOf(profile, profile.copy(kind = RememberedControllerKind.ON_DEVICE_MCP, origin = null))) {
            val encoded = RememberedControllerRecord.encrypt(expected, fixtureBearer, key)
            assertFalse(encoded.toString(Charsets.ISO_8859_1).contains(fixtureBearer))
            val record = decode(encoded)
            assertEquals(expected, record.profile)
            val result = record.loadForStart(expected, { true }) { key }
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

    @Test fun profileChangesAndCancellationStopBeforeDecryption() {
        val record = decode(RememberedControllerRecord.encrypt(profile, fixtureBearer, key))
        val newer = profile.copy(id = "98765432-4321-4321-4321-987654321abc")
        assertEquals(RememberedControllerRead.Changed, record.loadForStart(newer, { true }) { error("unexpected key lookup") })
        assertEquals(RememberedControllerRead.Cancelled, record.loadForStart(profile, { false }) { error("unexpected key lookup") })
        var permitted = true
        assertEquals(RememberedControllerRead.Cancelled, record.loadForStart(profile, { permitted }) {
            permitted = false
            SecretKeySpec(ByteArray(32), "AES")
        })
        var checks = 0
        assertEquals(RememberedControllerRead.Cancelled, record.loadForStart(profile, { ++checks < 3 }) { key })
    }

    @Test fun modifiedMetadataCiphertextAndWrongKeyAreUnavailable() {
        val encoded = RememberedControllerRecord.encrypt(profile, fixtureBearer, key)
        val expectedLabelByte = encoded.toString(Charsets.ISO_8859_1).indexOf(profile.label)
        assertTrue(expectedLabelByte >= 0)
        val changedLabel = decode(encoded.copyOf().apply { this[expectedLabelByte] = 'T'.code.toByte() })
        assertEquals("Taptop", changedLabel.profile.label)
        assertEquals(RememberedControllerRead.Unavailable, changedLabel.loadForStart(changedLabel.profile, { true }) { key })
        val damaged = decode(encoded.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
        assertEquals(RememberedControllerRead.Unavailable, damaged.loadForStart(profile, { true }) { key })
        val wrongKey = SecretKeySpec(ByteArray(32), "AES")
        assertEquals(RememberedControllerRead.Unavailable, decode(encoded).loadForStart(profile, { true }) { wrongKey })
    }

    @Test fun rejectsWrongBearerAndUnboundedOrIncompleteRecords() {
        assertThrows(IllegalArgumentException::class.java) { RememberedControllerRecord.encrypt(profile, "BAD", key) }
        val encoded = RememberedControllerRecord.encrypt(profile, fixtureBearer, key)
        assertThrows(EOFException::class.java) { decode(encoded.copyOf(encoded.size - 1)) }
        assertThrows(IllegalArgumentException::class.java) { decode(encoded + byteArrayOf(0)) }
        assertThrows(IllegalArgumentException::class.java) { decode(byteArrayOf(-1, -1)) }
    }

    private fun decode(encoded: ByteArray) = RememberedControllerRecord.read(ByteArrayInputStream(encoded))
}
