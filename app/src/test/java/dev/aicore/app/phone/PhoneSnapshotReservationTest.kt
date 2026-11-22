package dev.aicore.app.phone

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSnapshotReservationTest {
    @Test fun failedUnlinkRevokesAccessAndRetainsChargeUntilCleanupSucceeds() {
        var released = 0L
        val reservation = PhoneSnapshotReservation(4096) { released += it }

        assertFalse(reservation.retired)
        assertFalse(reservation.retire { throw IOException("Injected unlink failure") })
        assertTrue(reservation.retired)
        assertEquals(0L, released)

        assertTrue(reservation.retire {})
        assertTrue(reservation.retire { error("Already removed") })
        assertEquals(4096L, released)
    }

    @Test fun earlyRetirementReleasesTheChargeOnce() {
        var released = 0L
        var unlinks = 0
        val reservation = PhoneSnapshotReservation(8192) { released += it }

        assertTrue(reservation.retire { unlinks++ })
        assertTrue(reservation.retired)
        assertEquals(8192L, released)
        assertTrue(reservation.retire { unlinks++ })
        assertEquals(1, unlinks)
        assertEquals(8192L, released)
    }
}
