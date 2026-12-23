package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class PendingOAuthOwnershipTest {
    private fun lease(generation: Long) = PendingOAuthLease("a".repeat(64), generation, 18766, 18765)

    @Test fun busyPendingAdmissionNeverInvokesFactoryOrStopsNamedOwner() {
        var stopped = 0
        val bridge = LocalPhoneBridge({ _, _ -> true }, { stopped++ }, { true }, currentOAuthLease = { null })
        assertNull(bridge.reservePendingOAuth(Any(), "bearer", "pair") { error("busy must not prepare or bind") })
        assertEquals(0, stopped)
    }

    @Test fun pendingBorrowsOnlyExactSessionOwnerAndRetainsReservationUntilActualSessionClose() {
        val owner = Any()
        val stranger = Any()
        val first = lease(1)
        val replacement = lease(2)
        var running = false
        val stopped = mutableListOf<PendingOAuthLease>()
        val events = mutableListOf<String?>()
        val bridge = LocalPhoneBridge({ _, _ -> error("no static startup") }, { error("no global stop") }, { running },
            { events += it }, closePending = { it.closed.set(true); true },
            stopPending = { stopped += it; running = false; true }, currentOAuthLease = { first })
        assertSame(first, bridge.reservePendingOAuth(owner, "bearer", "private-pair") { running = true; first })
        assertNull(bridge.open(stranger, "bearer", "foreign-pair"))
        assertNull(bridge.open(owner, "foreign-bearer", "foreign-pair"))
        assertEquals("private-pair", bridge.open(owner, "bearer", "unused-pair"))
        assertTrue(bridge.ownsOAuthLease(owner, first))
        assertFalse(bridge.ownsOAuthLease(stranger, first))
        assertFalse(bridge.keepAvailable(stranger, "named") { true })
        assertFalse(bridge.stopOwnedListener(stranger, first))
        assertFalse(bridge.stopOwnedListener(owner, replacement))
        assertTrue(bridge.stopOwnedListener(owner, first))
        assertTrue(first.closed.get())
        assertFalse(bridge.ownsOAuthLease(owner, first))
        assertNull(bridge.reservePendingOAuth(owner, "bearer", "pair") { error("real PhoneSession still owns reservation") })
        bridge.close(owner, disconnected = false)
        assertSame(replacement, bridge.reservePendingOAuth(owner, "bearer", "pair") { running = true; replacement })
        assertFalse(bridge.stopOwnedListener(owner, first))
        assertTrue(running)
        assertEquals(listOf(first), stopped)
        assertTrue(events.isEmpty())
    }

    @Test fun closedLeaseCannotBeBorrowedAndNamedConsentUsesCurrentSessionIdentity() {
        val owner = Any()
        val named = lease(3)
        var running = false
        val bridge = LocalPhoneBridge({ _, _ -> running = true; true }, { running = false }, { running }, currentOAuthLease = { named })
        assertEquals("pair", bridge.open(owner, "bearer", "pair"))
        assertTrue(bridge.ownsOAuthLease(owner, named))
        assertFalse(bridge.ownsOAuthLease(Any(), named))
        named.closed.set(true)
        assertFalse(bridge.ownsOAuthLease(owner, named))
        bridge.close(owner, disconnected = false)
        assertFalse(running)
        val pending = lease(4)
        assertSame(pending, bridge.reservePendingOAuth(owner, "bearer", "pair") { running = true; pending })
        pending.closed.set(true)
        assertNull(bridge.open(owner, "bearer", "pair"))
    }
}
