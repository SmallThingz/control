package dev.aicore.app.phone

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundRunGrantTest {
    private val run = BackgroundRunGrant(
        UUID.fromString("12345678-1234-1234-1234-123456789abc"),
        UUID.fromString("98765432-4321-4321-4321-987654321abc"),
        TunnelProvider.CHATGPT, setOf("android", "shizuku"), ANDROID_SHELL_UID, 123, 2000, 1000, 8,
    )

    @Test fun restoresOnlyTheExactRecordedScopeAndRejectsUnknownOrTrailingData() {
        val encoded = run.encode()
        assertEquals(run, BackgroundRunGrant.decode(encoded))
        assertNull(BackgroundRunGrant.decode(BackgroundRunGrant.stopped()))
        assertThrows(IllegalArgumentException::class.java) { BackgroundRunGrant.decode(encoded + byteArrayOf(1)) }
        val unknownVersion = encoded.copyOf().also { it[0] = 99 }
        assertThrows(IllegalArgumentException::class.java) { BackgroundRunGrant.decode(unknownVersion) }
    }

    @Test fun shizukuGrantRecordsExactBrokerUidAndRejectsAnUnpinnedRecord() {
        val rootMode = run.copy(shizukuUid = ROOT_UID)
        assertEquals(ROOT_UID, BackgroundRunGrant.decode(rootMode.encode())?.shizukuUid)
        assertEquals(ANDROID_SHELL_UID, BackgroundRunGrant.decode(run.encode())?.shizukuUid)
        assertNull(BackgroundRunGrant.decode(run.copy(targets = setOf("android"), shizukuUid = null).encode())?.shizukuUid)
        assertThrows(IllegalArgumentException::class.java) { run.copy(shizukuUid = null) }
        assertThrows(IllegalArgumentException::class.java) { run.copy(shizukuUid = 1000) }
        assertThrows(IllegalArgumentException::class.java) { run.copy(targets = setOf("android")) }
        val unpinnedVersion = run.encode().also { it[0] = 1 }
        assertThrows(IllegalArgumentException::class.java) { BackgroundRunGrant.decode(unpinnedVersion) }
    }

    @Test fun genuineBootAfterAbruptLossOrSeveralRebootsAdmitsThePreservedRun() {
        for (boot in listOf(run.boot + 1, run.boot + 3)) {
            assertTrue(run.admitsRecovery(BackgroundRecoveryOrigin.BOOT, boot, 1000, false, BackgroundPreviousExit.UNKNOWN))
        }
        assertFalse(run.admitsRecovery(BackgroundRecoveryOrigin.BOOT, run.boot, 1000, false, BackgroundPreviousExit.UNKNOWN))
    }

    @Test fun stickyRestartAndPackageReplacementRequireMatchingPlatformEvents() {
        assertTrue(run.admitsRecovery(BackgroundRecoveryOrigin.STICKY, run.boot, 1000, false, BackgroundPreviousExit.SYSTEM_INTERRUPTION))
        assertFalse(run.admitsRecovery(BackgroundRecoveryOrigin.STICKY, run.boot + 1, 1000, false, BackgroundPreviousExit.UNKNOWN))
        assertFalse(run.admitsRecovery(BackgroundRecoveryOrigin.STICKY, run.boot, 1001, false, BackgroundPreviousExit.UNKNOWN))
        assertTrue(run.admitsRecovery(BackgroundRecoveryOrigin.PACKAGE_REPLACED, run.boot, 1001, false, BackgroundPreviousExit.PACKAGE_UPDATED))
        assertTrue(run.admitsRecovery(BackgroundRecoveryOrigin.PACKAGE_REPLACED, run.boot, 1001, false, BackgroundPreviousExit.UNKNOWN))
        assertFalse(run.admitsRecovery(BackgroundRecoveryOrigin.PACKAGE_REPLACED, run.boot, 1000, false, BackgroundPreviousExit.UNKNOWN))
    }

    @Test fun forceStopTaskManagerAndAmbiguousLegacyExitVetoEveryRecoveryOrigin() {
        for (origin in BackgroundRecoveryOrigin.entries) {
            val boot = if (origin == BackgroundRecoveryOrigin.BOOT) run.boot + 1 else run.boot
            val update = if (origin == BackgroundRecoveryOrigin.PACKAGE_REPLACED) 1001L else 1000L
            assertFalse(run.admitsRecovery(origin, boot, update, true, BackgroundPreviousExit.UNKNOWN))
            assertFalse(run.admitsRecovery(origin, boot, update, false, BackgroundPreviousExit.USER_STOP))
            assertFalse(run.admitsRecovery(origin, boot, update, false, BackgroundPreviousExit.PERMISSION_CHANGE))
        }
    }

    @Test fun staleNotificationStopCannotRevokeAReplacementGrant() {
        val replacement = run.copy(id = UUID.fromString("a2345678-1234-1234-1234-123456789abc"))
        assertFalse(replacement.matchesStop(run.id))
        assertTrue(replacement.matchesStop(replacement.id))
    }

    @Test fun revocationUsesIndependentFallbackAndReportsWhenNothingWasSaved() {
        val calls = mutableListOf<String>()
        assertTrue(persistBackgroundRevocation(
            writeTombstone = { calls.add("tombstone"); error("Synthetic write failure") },
            removeGrant = { calls.add("remove"); error("Synthetic delete failure") },
            persistVeto = { calls.add("veto"); true },
        ))
        assertEquals(listOf("tombstone", "remove", "veto"), calls)
        assertFalse(persistBackgroundRevocation({ error("write") }, { error("remove") }, { false }))
    }
}
