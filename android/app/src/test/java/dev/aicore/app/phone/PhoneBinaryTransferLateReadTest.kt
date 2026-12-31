package dev.aicore.app.phone

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class PhoneBinaryTransferLateReadTest {
    /** Real DataInputStream.readFully, clock/owner transition inside final
     * blocking read; no sleep or synthetic post-read success. */
    private class LastRead(private val data: ByteArray, private val after: () -> Unit) : InputStream() {
        private var offset = 0
        override fun read(): Int {
            if (offset == data.size) return -1
            val value = data[offset++].toInt() and 255
            if (offset == data.size) after()
            return value
        }
    }

    @Test fun lateHeaderCannotReservePayloadOrBeginDigest() {
        for (count in listOf(0, 4)) {
            var current = true
            val bytes = byteArrayOf(0, 0, 0, count.toByte())
            val input = DataInputStream(LastRead(bytes) { current = false })
            var reserved = 0
            var digestStarted = false
            val result = runCatching {
                val received = readPhoneTransferChecked({ input.readInt() }) {
                    if (!current) throw IOException("File transfer ended")
                }
                if (received == 0) digestStarted = true else reserved += received
            }
            assertEquals("File transfer ended", result.exceptionOrNull()?.message)
            assertEquals(0, reserved)
            assertFalse(digestStarted)
        }
    }

    @Test fun latePayloadNeverReachesFirstStorageWrite() {
        val bytes = byteArrayOf(0, 1, -1, 2)
        for (endedBy in listOf("deadline", "revocation", "cancel")) {
            var ended: String? = null
            val input = DataInputStream(LastRead(bytes) { ended = endedBy })
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(bytes.size)
            val result = runCatching {
                readPhoneTransferChecked({ input.readFully(buffer) }) {
                    ended?.let { throw IOException(it) }
                }
                output.write(buffer)
            }
            assertEquals(endedBy, result.exceptionOrNull()?.message)
            assertArrayEquals(bytes, buffer) // exact late read really completed
            assertEquals(0, output.size()) // no first storage effect
        }
    }

    @Test fun lateDigestCannotReachSyncAndLiveDigestKeepsExactBytes() {
        val digest = ByteArray(32) { (it * 7).toByte() }
        for (late in listOf(false, true)) {
            var current = true
            val input = DataInputStream(LastRead(digest) { if (late) current = false })
            val buffer = ByteArray(32)
            var syncs = 0
            val result = runCatching {
                val received = readPhoneTransferChecked({ buffer.also { input.readFully(it) } }) {
                    if (!current) throw IOException("File transfer ended")
                }
                assertArrayEquals(digest, received)
                if (!current) throw IOException("File transfer ended")
                syncs++
            }
            assertArrayEquals(digest, buffer)
            assertEquals(!late, result.isSuccess)
            assertEquals(if (late) 0 else 1, syncs)
        }
    }
}
