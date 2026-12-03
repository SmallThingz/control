package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class PluginSessionProtocolTest {
    private val id = UUID.randomUUID().toString()
    @Test fun firstHeartbeatPrecedesReadyAndOnlyOneCanBeOutstanding() {
        val p = PluginSessionProtocol(id)
        assertEquals("HEARTBEAT $id 1\n", p.heartbeat())
        assertThrows(IllegalStateException::class.java) { p.heartbeat() }
        p.receive("READY $id"); p.receive("ACK $id 1")
        assertEquals("HEARTBEAT $id 2\n", p.heartbeat())
        assertThrows(IllegalArgumentException::class.java) { p.receive("ACK $id 1") }
        p.receive("ACK $id 2")
        assertEquals(2, p.acknowledged)
    }
    @Test fun wrongNonceAndMalformedSequenceDoNotAcknowledge() {
        val p = PluginSessionProtocol(id)
        p.heartbeat(); p.receive("READY $id")
        for (frame in listOf("ACK " + UUID.randomUUID() + " 1", "ACK $id 01", "ACK $id 2", "ACK $id 1 extra")) {
            assertThrows(IllegalArgumentException::class.java) { p.receive(frame) }
            assertEquals(0, p.acknowledged)
        }
        assertFalse(p.receive("a diagnostic"))
    }
    @Test fun stopCanPrecedeInitialHeartbeatButRestorationMustMatch() {
        val p = PluginSessionProtocol(id)
        assertEquals("STOP $id\n", p.stop())
        assertThrows(IllegalArgumentException::class.java) { p.receive("RESTORED " + UUID.randomUUID()) }
        p.receive("RESTORED $id")
        assertTrue(p.restored)
        assertThrows(IllegalStateException::class.java) { p.heartbeat() }
    }
    @Test fun canonicalNonceAndBoundedFrames() {
        assertThrows(IllegalArgumentException::class.java) { PluginSessionProtocol(id.uppercase()) }
        val p = PluginSessionProtocol(id)
        assertThrows(IllegalArgumentException::class.java) { p.receive("READY $id " + "x".repeat(300)) }
        assertThrows(IllegalArgumentException::class.java) { p.receive("ACK $id 1") }
    }

    @Test fun configurationEncodesEveryFieldAndUsesAnIndependentSequence() {
        val p = PluginSessionProtocol(id)
        p.heartbeat()
        val values = linkedMapOf("text" to "a b=+%\n\u00e9", "enabled" to true, "count" to 12, "empty" to "")
        assertEquals("CONFIG $id 2 text=a+b%3D%2B%25%0A%C3%A9 enabled=true count=12 empty=\n",
            p.configure(2, values))
        p.receive("READY $id")
        p.receive("ACK $id 1")
        assertEquals("HEARTBEAT $id 2\n", p.heartbeat())
    }

    @Test fun configurationRepliesMatchExactlyAndFramesAreBounded() {
        val p = PluginSessionProtocol(id)
        assertEquals(true, p.configurationReply("CONFIGURED $id 2", 2))
        assertEquals(false, p.configurationReply("REJECTED $id 2", 2))
        for (frame in listOf("CONFIGURED $id 1", "REJECTED $id 02", "CONFIGURED $id 2 extra",
            "CONFIGURED ${UUID.randomUUID()} 2")) {
            assertNull(p.configurationReply(frame, 2))
        }
        val space = 128 * 1024 - "CONFIG $id 1 text=\n".length
        assertEquals(128 * 1024, p.configure(1, mapOf("text" to "x".repeat(space))).length)
        assertThrows(IllegalArgumentException::class.java) {
            p.configure(1, mapOf("text" to "%".repeat(space)))
        }
        assertThrows(IllegalArgumentException::class.java) { p.configure(1, mapOf("a b" to true)) }
    }
}
