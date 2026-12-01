package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

/** Actual service policy and listener ownership implementation; native operations are inert callbacks. */
class BackgroundBridgePolicyTest {
    private class Fixture {
        val owner = Any()
        val service = Any()
        val lease = PendingOAuthLease("a".repeat(64), 1, 18766, 18765)
        var running = false
        var paired = false
        var namedCalls = 0
        var starts = 0
        val bridge = LocalPhoneBridge(
            startNative = { _, _ -> starts++; running = true; true },
            stopNative = { running = false },
            nativeRunning = { running },
            closePending = { it.closed.set(true); true },
            stopPending = { running = false; true },
        )

        fun check(quick: Boolean = true, observedOwner: Any = owner): Boolean =
            BackgroundBridgePolicy.checkListener(quick, observeQuick = {
                paired && running && bridge.ownsOAuthLease(observedOwner, lease)
            }, maintainNamed = {
                namedCalls++
                bridge.keepAvailable(service, "bearer") { true }
            })

        fun reserve() = bridge.reservePendingOAuth(owner, "bearer", "private-pair") {
            running = true
            lease
        }

        fun pair() {
            assertEquals("private-pair", bridge.open(owner, "bearer", "unused"))
            paired = true
        }
    }

    @Test fun serviceFirstDoesNotInstallStandbyAndSessionCanReserveThenPair() {
        val f = Fixture()
        assertTrue(BackgroundBridgePolicy.allowsServiceStart(true, true))
        assertFalse(f.check())
        assertEquals(0, f.namedCalls)
        assertSame(f.lease, f.reserve())
        assertFalse(f.check())
        f.pair()
        assertTrue(f.check())
        assertEquals(0, f.starts)
        assertEquals(0, f.namedCalls)
    }

    @Test fun pendingFirstBecomesReadyAfterPairingWithoutStandbyRetry() {
        val f = Fixture()
        assertSame(f.lease, f.reserve())
        assertFalse(f.check())
        f.pair()
        assertTrue(f.check())
        assertFalse(f.check(observedOwner = Any()))
        assertEquals(0, f.namedCalls)
        assertEquals(0, f.starts)
    }

    @Test fun closedLeaseCannotReportReadyOrReleaseItsSessionReservationEarly() {
        val f = Fixture()
        assertSame(f.lease, f.reserve())
        f.pair()
        assertTrue(f.check())
        f.lease.closed.set(true)
        assertFalse(f.check())
        assertFalse(f.bridge.stopOwnedListener(Any(), f.lease))
        assertTrue(f.running)
        assertTrue(f.bridge.stopOwnedListener(f.owner, f.lease))
        assertNull(f.bridge.reservePendingOAuth(f.owner, "bearer", "pair") {
            error("actual session reservation must survive listener retirement")
        })
        f.bridge.close(f.owner, false)
        assertFalse(f.check())
        assertEquals(0, f.namedCalls)
        assertFalse(BackgroundBridgePolicy.allowsServiceStart(true, false))
        assertFalse(BackgroundBridgePolicy.allowsNewSession(true))
    }

    @Test fun recoveredQuickSessionReservesPairsAndRetiresOnlyItsOwnLease() {
        val f = Fixture()
        assertTrue(BackgroundBridgePolicy.allowsNewSession(true, matchingQuickRecovery = true))
        assertSame(f.lease, f.reserve())
        f.pair()
        assertNull(f.bridge.reservePendingOAuth(Any(), "other", "other") { error("busy") })
        assertTrue(f.check())
        assertFalse(f.bridge.stopOwnedListener(Any(), f.lease))
        assertTrue(f.bridge.stopOwnedListener(f.owner, f.lease))
        f.bridge.close(f.owner, false)
        assertFalse(f.check())
        assertFalse(BackgroundBridgePolicy.allowsNewSession(true))
        assertEquals(0, f.namedCalls)
    }

    @Test fun namedAndStaticStillMaintainBorrowAndRestoreStandby() {
        val f = Fixture()
        assertTrue(BackgroundBridgePolicy.allowsServiceStart(false, false))
        assertTrue(BackgroundBridgePolicy.allowsNewSession(false))
        assertTrue(f.check(quick = false))
        assertEquals(1, f.starts)
        assertNotNull(f.bridge.open(f.owner, "bearer", "unused"))
        f.bridge.close(f.owner, disconnected = false)
        assertEquals(2, f.starts)
        assertTrue(f.check(quick = false))
        assertEquals(2, f.namedCalls)
        assertNull(f.bridge.reservePendingOAuth(Any(), "quick", "pair") {
            error("Quick admission must not preempt the standby owner")
        })
        f.bridge.suspendAvailability(f.service)
        assertFalse(f.running)
    }
}
