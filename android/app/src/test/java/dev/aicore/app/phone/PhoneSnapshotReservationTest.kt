package dev.aicore.app.phone

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSnapshotReservationTest {
    @Test fun admissionRetiresImmediatelyAndOnlyOneWinnerCanQueueCleanup() {
        var released = 0L
        var unlinks = 0
        val reservation = PhoneSnapshotReservation(4096) { released += it }
        assertTrue(reservation.beginRetirement())
        assertTrue(reservation.retired)
        assertFalse(reservation.beginRetirement())
        assertEquals(0L, released)
        assertFalse(reservation.retire { throw IOException("Injected blocked/failed unlink") })
        assertTrue(reservation.retired)
        assertEquals(0L, released)
        assertTrue(reservation.retire { unlinks++ })
        assertTrue(reservation.retire { error("Already removed") })
        assertEquals(1, unlinks)
        assertEquals(4096L, released)
    }

    @Test fun publicationMovesStagingFileWithoutReplacingExistingSnapshot() {
        val directory = Files.createTempDirectory("phone-snapshot-publication")
        val staged = directory.resolve("staged")
        val snapshot = directory.resolve("snapshot")
        val incoming = byteArrayOf(3, 1, 4)
        val previous = byteArrayOf(9, 2)
        try {
            Files.write(staged, incoming)
            Files.write(snapshot, previous)

            assertThrows(FileAlreadyExistsException::class.java) {
                PhoneBinaryTransfer.publishSnapshot(staged, snapshot)
            }
            assertArrayEquals(previous, Files.readAllBytes(snapshot))
            assertArrayEquals(incoming, Files.readAllBytes(staged))

            Files.delete(snapshot)
            PhoneBinaryTransfer.publishSnapshot(staged, snapshot)
            assertFalse(Files.exists(staged))
            assertArrayEquals(incoming, Files.readAllBytes(snapshot))
        } finally {
            Files.deleteIfExists(staged)
            Files.deleteIfExists(snapshot)
            Files.delete(directory)
        }
    }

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
