package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPhoneBridgeTest {
    private var running: Pair<String, String>? = null
    private var starts = 0
    private val bridge = LocalPhoneBridge({ token, pair ->
        check(running == null)
        running = token to pair
        starts++
        true
    }, {
        check(running != null)
        running = null
    })

    @Test fun foregroundBorrowsListenerAndRevokesPairingWithoutUnbinding() {
        val service = Any()
        val visit = Any()
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        val standby = running
        assertEquals(standby?.second, bridge.open(visit, "saved", "fresh"))
        assertNull(bridge.open(Any(), "saved", "other"))
        bridge.close(Any(), disconnected = false)
        bridge.close(visit, disconnected = true)
        assertEquals(standby, running)
        assertEquals(1, starts)
    }

    @Test fun lostDisconnectRestartsListenerAndRevokesOldSession() {
        val service = Any()
        val visit = Any()
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        assertNotNull(bridge.open(visit, "saved", "fresh"))
        bridge.close(visit, disconnected = false)
        assertEquals("saved", running?.first)
        assertEquals(2, starts)
    }

    @Test fun oneTimeControllerRestoresStandbyButDisabledStandbyDoesNotReturn() {
        val service = Any()
        val visit = Any()
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        assertEquals("differentPair", bridge.open(visit, "oneTime", "differentPair"))
        assertEquals("oneTime", running?.first)
        bridge.close(visit, disconnected = true)
        assertEquals("saved", running?.first)

        assertNotNull(bridge.open(visit, "saved", "fresh"))
        bridge.suspendAvailability(service)
        bridge.close(visit, disconnected = true)
        assertNull(running)
        assertFalse(bridge.keepAvailable(service, "saved") { false })
        assertNull(running)
    }
}
