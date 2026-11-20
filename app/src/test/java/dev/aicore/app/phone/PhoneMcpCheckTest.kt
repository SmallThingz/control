package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.InputStream

class PhoneMcpCheckTest {
    @Test fun ignoresPrimingEventsAndUnrelatedReplies() {
        val stream = ": heartbeat\r\n\r\ndata:\r\n\r\ndata: other\r\n\r\ndata: wanted\r\n\r\n"
        assertEquals("wanted", readMcpCheckReply(stream.byteInputStream(), true, { it == "wanted" }))
    }

    @Test fun acceptsMultilineDataAndStopsWithoutWaitingForEof() {
        val bytes = "data: first\ndata: second\n\n".toByteArray()
        val stream = object : InputStream() {
            var position = 0
            override fun read(): Int {
                check(position < bytes.size) { "Must not read beyond the completed event." }
                return bytes[position++].toInt()
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                buffer[offset] = read().toByte()
                return 1
            }
        }
        assertEquals("first\nsecond", readMcpCheckReply(stream, true, { it == "first\nsecond" }))
    }

    @Test fun validatesJsonResponseAndRejectsIncompleteEvents() {
        assertEquals("reply", readMcpCheckReply("reply".byteInputStream(), false, { it == "reply" }))
        assertThrows(IllegalStateException::class.java) {
            readMcpCheckReply("wrong".byteInputStream(), false, { it == "reply" })
        }
        assertThrows(IllegalStateException::class.java) {
            readMcpCheckReply("data: wanted\n".byteInputStream(), true, { true })
        }
    }

    @Test fun boundsResponseAndDeadline() {
        assertThrows(IllegalStateException::class.java) {
            readMcpCheckReply("x".repeat(32769).byteInputStream(), false, { true })
        }
        assertThrows(IllegalStateException::class.java) {
            readMcpCheckReply("reply".byteInputStream(), false, { true }, expired = { true })
        }
    }
}
