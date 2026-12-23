package dev.aicore.app.phone

import java.util.UUID
import java.util.Base64
import java.io.EOFException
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

    @Test fun onlyAnExplicitQuickRecordCanReopenAnOwnedQuickLifecycle() {
        val legacy = run.copy(provider = TunnelProvider.CLOUDFLARE)
        val original = legacy.copy(quick = true, appControlRevoked = true)
        val grant = requireNotNull(BackgroundRunGrant.decode(original.encode()))
        assertEquals(original, grant)
        assertFalse(requireNotNull(BackgroundRunGrant.decode(legacy.encode())).quick)
        fun admitted(origin: BackgroundRecoveryOrigin, boot: Int, updated: Long, exit: BackgroundPreviousExit) =
            grant.admitsRecovery(origin, boot, updated, false, exit) {}
        assertTrue(admitted(BackgroundRecoveryOrigin.PACKAGE_REPLACED, 8, 1001, BackgroundPreviousExit.PACKAGE_UPDATED))
        assertFalse(admitted(BackgroundRecoveryOrigin.PACKAGE_REPLACED, 8, 1000, BackgroundPreviousExit.PACKAGE_UPDATED))
        assertTrue(admitted(BackgroundRecoveryOrigin.BOOT, 9, 1000, BackgroundPreviousExit.UNKNOWN))
        assertFalse(admitted(BackgroundRecoveryOrigin.STICKY, 8, 1000, BackgroundPreviousExit.UNKNOWN))
        assertTrue(admitted(BackgroundRecoveryOrigin.STICKY, 8, 1000, BackgroundPreviousExit.SYSTEM_INTERRUPTION))
        assertFalse(admitted(BackgroundRecoveryOrigin.BOOT, 9, 1000, BackgroundPreviousExit.USER_STOP))
    }

    @Test fun legacyFormatTwoNeverInventsAppControlAdmission() {
        // Retained format-2 record, independent of the current encoder.
        val encoded = Base64.getDecoder().decode(
            "AgESNFZ4EjQSNBI0EjRWeJq8mHZUMkMhQyFDIZh2VDIavAAHQ0hBVEdQVAUAAAfQAAAAewAAAAAAAAfQAAAAAAAAA+gAAAAI")
        val restored = requireNotNull(BackgroundRunGrant.decode(encoded))
        assertEquals(run, restored)
        assertFalse(restored.appControlAdmitted)
        assertNull(BackgroundRunGrant.decode(byteArrayOf(2, 0)))
        assertThrows(IllegalArgumentException::class.java) { BackgroundRunGrant.decode(encoded + byteArrayOf(1)) }
    }

    @Test fun legacyFormatThreeKeepsItsExistingAdmission() {
        val versionThree = Base64.getDecoder().decode(
            "AwESNFZ4EjQSNBI0EjRWeJq8mHZUMkMhQyFDIZh2VDIavAAHQ0hBVEdQVAUAAAfQAAAAewAAAAAAAAfQAAAAAAAAA+gAAAAI")
        assertEquals(run, BackgroundRunGrant.decode(versionThree + byteArrayOf(0)))
        assertEquals(run.copy(appControlAdmitted = true), BackgroundRunGrant.decode(versionThree + byteArrayOf(1)))
        assertThrows(IllegalArgumentException::class.java) { BackgroundRunGrant.decode(versionThree + byteArrayOf(2)) }
    }

    @Test fun currentFormatPreservesNeverAdmittedAdmittedAndRevokedStates() {
        val states = listOf(run, run.copy(appControlAdmitted = true), run.copy(appControlRevoked = true))
        for ((state, grant) in states.withIndex()) {
            val encoded = grant.encode()
            assertEquals(4, encoded.first().toInt())
            assertEquals(state, encoded.last().toInt())
            assertEquals(grant, BackgroundRunGrant.decode(encoded))
            assertThrows(EOFException::class.java) { BackgroundRunGrant.decode(encoded.copyOf(encoded.size - 1)) }
            for (invalid in listOf(3, 127, 255)) {
                val malformed = encoded.copyOf().also { it[it.lastIndex] = invalid.toByte() }
                assertThrows(IllegalArgumentException::class.java) { BackgroundRunGrant.decode(malformed) }
            }
        }
    }

    @Test fun knownRevocationStaysRevokedAcrossRecoveryAndCannotBeReadmitted() {
        val admitted = requireNotNull(run.withAppControlAdmission(true))
        assertTrue(admitted.appControlAdmitted)
        val revoked = requireNotNull(admitted.withAppControlAdmission(false))
        val restored = requireNotNull(BackgroundRunGrant.decode(revoked.encode()))
        assertFalse(restored.appControlAdmitted)
        assertTrue(restored.appControlRevoked)
        assertNull(restored.withAppControlAdmission(true))
        assertEquals(restored, restored.withAppControlAdmission(false))
    }

    @Test fun appControlAdmissionCannotBeAttachedToANonAndroidTargetGrant() {
        for (targets in listOf(setOf("termux"), setOf("root"), setOf("termux", "root"))) {
            val grant = run.copy(targets = targets, shizukuUid = null)
            assertEquals(grant, BackgroundRunGrant.decode(grant.encode()))
            assertThrows(IllegalArgumentException::class.java) { grant.copy(appControlAdmitted = true) }
            assertThrows(IllegalArgumentException::class.java) { grant.copy(appControlRevoked = true) }
            for (state in listOf(1, 2)) {
                val forged = grant.encode().also { it[it.lastIndex] = state.toByte() }
                assertThrows(IllegalArgumentException::class.java) { BackgroundRunGrant.decode(forged) }
            }
        }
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
            assertTrue(admitsRecovery(BackgroundRecoveryOrigin.BOOT, boot, 1000, false, BackgroundPreviousExit.UNKNOWN))
        }
        assertFalse(admitsRecovery(BackgroundRecoveryOrigin.BOOT, run.boot, 1000, false, BackgroundPreviousExit.UNKNOWN))
    }

    @Test fun stickyRestartAndPackageReplacementRequireMatchingPlatformEvents() {
        assertTrue(admitsRecovery(BackgroundRecoveryOrigin.STICKY, run.boot, 1000, false, BackgroundPreviousExit.SYSTEM_INTERRUPTION))
        assertFalse(admitsRecovery(BackgroundRecoveryOrigin.STICKY, run.boot + 1, 1000, false, BackgroundPreviousExit.UNKNOWN))
        assertFalse(admitsRecovery(BackgroundRecoveryOrigin.STICKY, run.boot, 1001, false, BackgroundPreviousExit.UNKNOWN))
        assertTrue(admitsRecovery(BackgroundRecoveryOrigin.PACKAGE_REPLACED, run.boot, 1001, false, BackgroundPreviousExit.PACKAGE_UPDATED))
        assertTrue(admitsRecovery(BackgroundRecoveryOrigin.PACKAGE_REPLACED, run.boot, 1001, false, BackgroundPreviousExit.UNKNOWN))
        assertFalse(admitsRecovery(BackgroundRecoveryOrigin.PACKAGE_REPLACED, run.boot, 1000, false, BackgroundPreviousExit.UNKNOWN))
    }

    @Test fun foregroundCanFinishAMissedUpdateOnlyWithTheRecordedPackageExit() {
        val origin = BackgroundRecoveryOrigin.FOREGROUND_VERIFIED_UPDATE
        for (exit in listOf(BackgroundPreviousExit.PACKAGE_UPDATED, BackgroundPreviousExit.LEGACY_PACKAGE_UPDATED)) {
            assertTrue(admitsRecovery(origin, run.boot, run.packageUpdatedAt + 1, false, exit))
            assertFalse(admitsRecovery(origin, run.boot, run.packageUpdatedAt, false, exit))
            assertFalse(admitsRecovery(origin, run.boot + 1, run.packageUpdatedAt + 1, false, exit))
            assertFalse(admitsRecovery(origin, run.boot, run.packageUpdatedAt + 1, true, exit))
        }
        for (exit in listOf(BackgroundPreviousExit.UNKNOWN, BackgroundPreviousExit.SYSTEM_INTERRUPTION,
            BackgroundPreviousExit.USER_STOP, BackgroundPreviousExit.PERMISSION_CHANGE)) {
            assertFalse(admitsRecovery(origin, run.boot, run.packageUpdatedAt + 1, false, exit))
        }
    }

    @Test fun legacyInstallExitRequiresMatchingDescriptionAndKnownAndroidVersion() {
        val packageName = "app.smallthingz.control"
        val exact = "stop $packageName due to installPackageLI"
        for (sdk in 30..33) {
            assertEquals(BackgroundPreviousExit.LEGACY_PACKAGE_UPDATED, backgroundUserRequestedExit(sdk, packageName, exact))
        }
        for (sdk in listOf(29, 34, 35)) {
            assertEquals(BackgroundPreviousExit.USER_STOP, backgroundUserRequestedExit(sdk, packageName, exact))
        }
        for (uncertain in listOf(null, "stop $packageName due to from pid 123", "stop another.package due to installPackageLI",
            "unrecognized OEM description", "$exact extra")) {
            assertEquals(BackgroundPreviousExit.USER_STOP, backgroundUserRequestedExit(33, packageName, uncertain))
        }
    }

    @Test fun legacyInstallExitWaitsForProtectedReplacementAndNewPackageTime() {
        val legacy = BackgroundPreviousExit.LEGACY_PACKAGE_UPDATED
        val origin = BackgroundRecoveryOrigin.PACKAGE_REPLACED
        val revocations = mutableListOf<UUID>()
        val revoke: (UUID) -> Unit = { revocations.add(it) }
        assertFalse(run.admitsRecovery(BackgroundRecoveryOrigin.STICKY, run.boot, 1000, false, legacy, revoke))
        assertFalse(run.admitsRecovery(BackgroundRecoveryOrigin.BOOT, run.boot + 1, 1001, false, legacy, revoke))
        assertFalse(run.admitsRecovery(origin, run.boot, 1000, false, legacy, revoke))
        assertFalse(run.admitsRecovery(origin, run.boot + 1, 1001, false, legacy, revoke))
        assertTrue(run.admitsRecovery(origin, run.boot, 1001, false, legacy, revoke))
        assertTrue(revocations.isEmpty())

        assertFalse(run.admitsRecovery(origin, run.boot, 1001, true, legacy, revoke))
        assertEquals(listOf(run.id), revocations)
        assertFalse(admitsRecovery(origin, run.boot, 1001, false, BackgroundPreviousExit.USER_STOP))
        assertFalse(admitsRecovery(origin, run.boot, 1001, false, BackgroundPreviousExit.PERMISSION_CHANGE))
    }

    @Test fun forceStopTaskManagerAndAmbiguousLegacyExitVetoEveryRecoveryOrigin() {
        for (origin in BackgroundRecoveryOrigin.entries) {
            val boot = if (origin == BackgroundRecoveryOrigin.BOOT) run.boot + 1 else run.boot
            val update = if (origin == BackgroundRecoveryOrigin.PACKAGE_REPLACED) 1001L else 1000L
            assertFalse(admitsRecovery(origin, boot, update, true, BackgroundPreviousExit.UNKNOWN))
            assertFalse(admitsRecovery(origin, boot, update, false, BackgroundPreviousExit.USER_STOP))
            assertFalse(admitsRecovery(origin, boot, update, false, BackgroundPreviousExit.PERMISSION_CHANGE))
        }
    }

    @Test fun aKnownStopRemainsRevokedWhenAndroidDropsTheExitEvidence() {
        val stopObservations = listOf(
            false to BackgroundPreviousExit.USER_STOP,
            false to BackgroundPreviousExit.PERMISSION_CHANGE,
            true to BackgroundPreviousExit.UNKNOWN,
        )
        for ((stopped, exit) in stopObservations) {
            var stored = run.encode()
            fun recover(origin: BackgroundRecoveryOrigin, boot: Int, packageStopped: Boolean,
                lastExit: BackgroundPreviousExit): BackgroundRunGrant? {
                val saved = BackgroundRunGrant.decode(stored) ?: return null
                return saved.takeIf {
                    it.admitsRecovery(origin, boot, saved.packageUpdatedAt, packageStopped, lastExit) { revoked ->
                        assertEquals(saved.id, revoked)
                        stored = BackgroundRunGrant.stopped()
                    }
                }
            }

            assertEquals(run, recover(BackgroundRecoveryOrigin.STICKY, run.boot, false, BackgroundPreviousExit.UNKNOWN))
            assertNull(recover(BackgroundRecoveryOrigin.STICKY, run.boot, stopped, exit))
            assertNull(BackgroundRunGrant.decode(stored))
            assertNull(recover(BackgroundRecoveryOrigin.BOOT, run.boot + 1, false, BackgroundPreviousExit.UNKNOWN))

            val newlyStarted = run.copy(id = UUID.fromString("a2345678-1234-1234-1234-123456789abc"))
            stored = newlyStarted.encode()
            assertEquals(newlyStarted, recover(BackgroundRecoveryOrigin.BOOT, run.boot + 1, false, BackgroundPreviousExit.UNKNOWN))
        }
    }

    @Test fun staleNotificationStopCannotRevokeAReplacementGrant() {
        val replacement = run.copy(id = UUID.fromString("a2345678-1234-1234-1234-123456789abc"))
        assertFalse(replacement.matchesStop(run.id))
        assertTrue(replacement.matchesStop(replacement.id))
    }

    @Test fun delayedAppControlStopUsesItsOriginalBackgroundGrantAfterScreenOff() {
        val replacement = run.copy(id = UUID.randomUUID())
        val stored = { id: UUID -> id == run.id }
        assertTrue(matchesBackgroundStop(run.id, null, run, stored))
        assertTrue(matchesBackgroundStop(run.id, null, null, stored))
        assertFalse(matchesBackgroundStop(run.id, replacement.id, run, stored))
        assertFalse(matchesBackgroundStop(run.id, null, replacement, stored))
        assertFalse(matchesBackgroundStop(run.id, null, null) { false })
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

    private fun admitsRecovery(origin: BackgroundRecoveryOrigin, boot: Int, update: Long, stopped: Boolean,
        exit: BackgroundPreviousExit) = run.admitsRecovery(origin, boot, update, stopped, exit) {}
}
