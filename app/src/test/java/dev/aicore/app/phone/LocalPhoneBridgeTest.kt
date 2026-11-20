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
    private var dead = false
    private var portBusy = false
    private val events = mutableListOf<String?>()
    private val bridge = LocalPhoneBridge({ token, pair ->
        check(running == null)
        if (!portBusy) {
            running = token to pair
            dead = false
            starts++
        }
        !portBusy
    }, {
        check(running != null)
        running = null
    }, { running != null && !dead }, { events += it })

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
        assertEquals(listOf<String?>("saved"), events)
        bridge.suspendAvailability(service)
        assertEquals(listOf<String?>("saved", null), events)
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
        assertEquals(listOf<String?>("saved", null, "oneTime", null, "saved"), events)

        assertNotNull(bridge.open(visit, "saved", "fresh"))
        bridge.suspendAvailability(service)
        bridge.close(visit, disconnected = true)
        assertNull(running)
        assertFalse(bridge.keepAvailable(service, "saved") { false })
        assertNull(running)
    }

    @Test fun retriesBlockedBindAndRestartsExitedIdleListener() {
        val service = Any()
        portBusy = true
        assertFalse(bridge.keepAvailable(service, "saved") { true })
        assertNull(running)
        portBusy = false
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        dead = true
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        assertEquals(2, starts)
        assertEquals("saved", running?.first)
    }

    @Test fun unusedStandbyWaitsForAnAttendedOwnerAndDoesNotReportReady() {
        val service = Any()
        val visit = Any()
        assertEquals("fresh", bridge.open(visit, "oneTime", "fresh"))
        assertFalse(bridge.keepAvailable(service, "saved") { true })
        assertEquals("oneTime", running?.first)
        bridge.close(visit, disconnected = true)
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        assertEquals("saved", running?.first)
    }

    @Test fun sameBearerBackgroundAdmissionUsesActiveListenerAndStopRevokesIt() {
        val service = Any()
        val visit = Any()
        val profile = "local-controller"
        val start = BackgroundControllerAdmission(profile)
        var activeProfile: String? = profile
        assertEquals("fresh", bridge.open(visit, "internal", "fresh"))
        assertTrue(bridge.keepAvailable(service, "internal") { start.current(start, activeProfile) })
        assertEquals(1, starts)
        assertEquals(listOf<String?>("internal"), events)

        activeProfile = null
        bridge.suspendAvailability(service)
        bridge.close(visit, disconnected = true)
        assertFalse(bridge.keepAvailable(service, "internal") { start.current(start, activeProfile) })
        assertNull(running)
        assertEquals(listOf<String?>("internal", null), events)
    }
}
