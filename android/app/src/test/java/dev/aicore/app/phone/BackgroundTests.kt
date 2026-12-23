package dev.aicore.app.phone

import java.io.EOFException
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

class BackgroundControllerAdmissionTest {
    private val id = "12345678-1234-1234-1234-123456789abc"
    private val other = "98765432-4321-4321-4321-987654321abc"
    private val request = BackgroundControllerAdmission(id)

    @Test fun admitsOnlyTheSelectedLocalController() {
        val profile = RememberedControllerProfile(id, "Phone", RememberedControllerKind.ON_DEVICE_MCP, null)
        assertTrue(request.accepts(profile))
        assertFalse(request.accepts(profile.copy(id = other)))
        assertFalse(request.accepts(profile.copy(kind = RememberedControllerKind.EXISTING_BRIDGE_PAIRING,
            origin = "https://bridge.example")))
    }

    @Test fun restartDisableAndProfileReplacementRevokeOldWork() {
        assertTrue(request.current(request, id))
        assertFalse(request.current(BackgroundControllerAdmission(id), id))
        assertFalse(request.current(null, id))
        assertFalse(request.current(request, null))
        assertFalse(request.current(request, other))
    }

    @Test fun expiryWaitsForListenerReleaseThenRestoresTheSameGrant() {
        val session = Any()
        val grant = grant()
        var released: (() -> Unit)? = null
        var restores = 0
        assertTrue(recoverExpiredBackgroundPairing(session, { session }, { grant },
            release = { released = it }, restore = { restores++ }))
        assertEquals(0, restores)
        requireNotNull(released).invoke()
        assertEquals(1, restores)
    }

    @Test fun stopOrReplacementWhileReleaseIsPendingPreventsRecovery() {
        val session = Any()
        val originalGrant = grant()
        for ((nextSession, nextGrant) in listOf(null to null, session to null, session to originalGrant.copy(), Any() to originalGrant)) {
            var ownedSession: Any? = session
            var activeGrant: BackgroundRunGrant? = originalGrant
            var released: (() -> Unit)? = null
            assertTrue(recoverExpiredBackgroundPairing(session, { ownedSession }, { activeGrant },
                release = { released = it }, restore = { throw AssertionError("stale pairing was restored") }))
            ownedSession = nextSession
            activeGrant = nextGrant
            requireNotNull(released).invoke()
        }
        assertFalse(recoverExpiredBackgroundPairing(session, { session }, { null },
            release = { throw AssertionError("no authorized background grant") }, restore = {}))
        assertFalse(recoverExpiredBackgroundPairing(session, { Any() }, { originalGrant },
            release = { throw AssertionError("another pairing owns the service") }, restore = {}))
    }

    @Test fun unavailableCredentialsRetryAndStartTheListenerExactlyOnce() {
        val recovery = CredentialRecovery(RememberedControllerRead.Unavailable, RememberedControllerRead.Ready("credential"))
        recovery.resume()
        recovery.resume()
        recovery.drainAttempt()
        assertEquals(1, recovery.reads)
        assertEquals(listOf(1_000L), recovery.delays)
        recovery.resume()
        recovery.runRetry()
        recovery.drainAttempt()
        recovery.resume()

        assertEquals(2, recovery.reads)
        assertEquals(listOf("credential"), recovery.listenerStarts)
        assertEquals(0, recovery.failures)
        assertTrue(recovery.idle())
    }

    @Test fun stopAndReplacementPreventDelayedAndQueuedReads() {
        for (next in listOf(null, BackgroundControllerAdmission(other), BackgroundControllerAdmission(id))) {
            for (workerAlreadyQueued in listOf(false, true)) {
                val recovery = CredentialRecovery(RememberedControllerRead.Unavailable, RememberedControllerRead.Ready("credential"))
                recovery.resume()
                recovery.drainAttempt()
                if (workerAlreadyQueued) recovery.runRetry()
                recovery.active = next
                if (workerAlreadyQueued) recovery.drainAttempt() else recovery.runRetry()

                assertEquals(1, recovery.reads)
                assertTrue(recovery.listenerStarts.isEmpty())
                assertEquals(0, recovery.failures)
                assertTrue(recovery.idle())
            }
        }
    }

    @Test fun stopAfterAReadRejectsTheReadyResultBeforeStartingTheListener() {
        val recovery = CredentialRecovery(RememberedControllerRead.Unavailable, RememberedControllerRead.Ready("credential"))
        recovery.resume()
        recovery.drainAttempt()
        recovery.runRetry()
        recovery.runWorker()
        recovery.active = null
        recovery.runResult()

        assertEquals(2, recovery.reads)
        assertTrue(recovery.listenerStarts.isEmpty())
        assertTrue(recovery.idle())
    }

    @Test fun aLongStoreOutageContinuesAtTheCappedRateAndRecovers() {
        val unavailable = List(9) { RememberedControllerRead.Unavailable }
        val recovery = CredentialRecovery(*(unavailable + RememberedControllerRead.Ready("credential")).toTypedArray())
        recovery.resume()
        repeat(unavailable.size) {
            recovery.drainAttempt()
            recovery.resume()
            recovery.runRetry()
        }
        recovery.drainAttempt()

        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L), recovery.delays)
        assertEquals(10, recovery.reads)
        assertEquals(0, recovery.failures)
        assertEquals(listOf("credential"), recovery.listenerStarts)
        assertTrue(recovery.idle())
    }

    @Test fun changedAndCancelledCredentialsDoNotScheduleRetries() {
        for (result in listOf(RememberedControllerRead.Changed, RememberedControllerRead.Cancelled)) {
            val recovery = CredentialRecovery(result)
            recovery.resume()
            recovery.drainAttempt()

            assertEquals(1, recovery.reads)
            assertEquals(if (result == RememberedControllerRead.Changed) 1 else 0, recovery.failures)
            assertTrue(recovery.listenerStarts.isEmpty())
            assertTrue(recovery.idle())
        }
    }

    private inner class CredentialRecovery(vararg results: RememberedControllerRead<String>) {
        private val responses = ArrayDeque(results.toList())
        private val worker = ArrayDeque<() -> Unit>()
        private val main = ArrayDeque<() -> Unit>()
        private val delayed = ArrayDeque<() -> Unit>()
        val delays = mutableListOf<Long>()
        val listenerStarts = mutableListOf<String>()
        var active: BackgroundControllerAdmission? = request
        var reads = 0
        var failures = 0
        private val recovery = BackgroundControllerCredentialRecovery(
            current = { request.current(active, id) },
            execute = { worker.addLast(it) },
            schedule = { delay, work ->
                if (delay == 0L) main.addLast(work) else {
                    delays += delay
                    delayed.addLast(work)
                }
            },
            load = {
                reads++
                responses.removeFirst()
            },
            ready = { listenerStarts += it },
            retrying = {},
            failed = { failures++ },
        )

        fun resume() = recovery.resume()
        fun runWorker() = worker.removeFirst()()
        fun runResult() = main.removeFirst()()
        fun runRetry() = delayed.removeFirst()()
        fun drainAttempt() {
            runWorker()
            runResult()
        }
        fun idle() = worker.isEmpty() && main.isEmpty() && delayed.isEmpty()
    }

    private fun grant() = BackgroundRunGrant(UUID.randomUUID(), UUID.fromString(id), TunnelProvider.CHATGPT,
        setOf("android"), null, 1, 1, 1, 0)

    @Test fun recoverableFailureReleasesAndAllowsTheNextCheck() {
        var released = false
        assertFalse(checkBackgroundListener({ throw IllegalStateException() }, { released = true }))
        assertTrue(released)
        assertTrue(checkBackgroundListener({ true }, { throw AssertionError("unexpected release") }))
    }

    @Test fun notificationFailureRollsBackNativeStartAndFreshAdmissionCanRetry() {
        var running = false
        var failNotification = true
        val notifications = mutableListOf<String?>()
        val bridge = LocalPhoneBridge({ _, _ ->
            check(!running)
            running = true
            true
        }, {
            check(running)
            running = false
        }, { running }, { bearer ->
            if (bearer != null && failNotification) throw IllegalStateException()
            notifications += bearer
        })
        val owner = Any()
        assertFalse(checkBackgroundListener(
            attempt = { bridge.keepAvailable(owner, "synthetic") { request.current(request, id) } },
            release = { bridge.suspendAvailability(owner) },
        ))
        assertFalse(running)
        assertEquals(listOf<String?>(null), notifications)
        failNotification = false
        val restarted = BackgroundControllerAdmission(id)
        assertFalse(bridge.keepAvailable(owner, "old") { request.current(restarted, id) })
        assertTrue(bridge.keepAvailable(owner, "synthetic") { restarted.current(restarted, id) })
        assertTrue(running)
        assertEquals(listOf<String?>(null, "synthetic"), notifications)
    }
}

class BackgroundDozeRenewalTest {
    @Test fun onlyAcceptsRecognizedEffectiveLimitsWithinThePlatformDefault() {
        assertEquals(300_000L, backgroundDozeLimit(" max_temp_app_allowlist_duration_ms=+5m0s0ms\n\ncontrol-doze-read-complete"))
        assertEquals(60_001L, backgroundDozeLimit(" max_temp_app_whitelist_duration=+1m0s1ms\n\ncontrol-doze-read-complete"))
        assertNull(backgroundDozeLimit(" max_temp_app_allowlist_duration_ms=+5m0s1ms\ncontrol-doze-read-complete"))
        assertNull(backgroundDozeLimit(" max_temp_app_allowlist_duration_ms=-1m0s0ms\ncontrol-doze-read-complete"))
        assertNull(backgroundDozeLimit(" max_temp_app_allowlist_duration_ms=300000\ncontrol-doze-read-complete"))
        assertNull(backgroundDozeLimit("max_temp_app_allowlist_duration_ms=+5m0s0ms\nmax_temp_app_whitelist_duration=+5m0s0ms\ncontrol-doze-read-complete"))
    }

    @Test fun preservesAStillLongerTemporaryEntryAndRejectsAnIncompleteRead() {
        val limit = "max_temp_app_allowlist_duration_ms=+1m0s0ms"
        val complete = "control-doze-read-complete"
        assertNull(backgroundDozeLimit(limit))
        assertNull(backgroundDozeLimit("$limit\nUID=10533: +2m0s0ms - previous\n$complete"))
        assertEquals(60_000L, backgroundDozeLimit("$limit\nUID=10533: +45s0ms - previous\n$complete"))
        assertNull(backgroundDozeLimit("$limit\nUID=10533: unreadable\n$complete"))
    }

    @Test fun stopsBeforeDelayedLookupCanApplyALease() {
        val fixture = Fixture()
        fixture.renewal.renew()
        fixture.running = false
        assertFalse(requireNotNull(fixture.lookupApproved)())
        requireNotNull(fixture.queried)(300_000)
        assertNull(fixture.applied)
        assertNull(fixture.next)
    }

    @Test fun revocationOrReplacementBetweenTheStepsRequiresAFreshGrant() {
        val fixture = Fixture()
        fixture.renewal.renew()
        fixture.epoch++
        assertFalse(requireNotNull(fixture.lookupApproved)())
        requireNotNull(fixture.queried)(300_000)
        assertNull(fixture.applied)
        assertEquals(60_000L, fixture.delay)

        requireNotNull(fixture.next)()
        assertTrue(requireNotNull(fixture.lookupApproved)())
        requireNotNull(fixture.queried)(300_000)
        assertEquals(300_000L, fixture.applied)
    }

    @Test fun queuedRenewalIsInertAfterStopAndLateApplyCompletion() {
        val fixture = Fixture()
        fixture.renewal.renew()
        requireNotNull(fixture.queried)(300_000)
        requireNotNull(fixture.completed)(true)
        assertEquals(200_000L, fixture.delay)
        val scheduled = requireNotNull(fixture.next)
        fixture.running = false
        fixture.next = null
        assertFalse(requireNotNull(fixture.applyApproved)())
        requireNotNull(fixture.completed)(true)
        scheduled()
        assertNull(fixture.next)
        assertEquals(1, fixture.queries)
    }

    private class Fixture {
        var running = true
        var epoch = 0
        var queries = 0
        var lookupApproved: (() -> Boolean)? = null
        var queried: ((Long?) -> Unit)? = null
        var applyApproved: (() -> Boolean)? = null
        var applied: Long? = null
        var completed: ((Boolean) -> Unit)? = null
        var delay = 0L
        var next: (() -> Unit)? = null
        val renewal = BackgroundDozeRenewal(
            active = { running },
            authorization = { val original = epoch; { original == epoch } },
            readLimit = { approved, done ->
                queries++
                lookupApproved = approved
                queried = done
            },
            applyLease = { limit, approved, done ->
                applied = limit
                applyApproved = approved
                completed = done
            },
            schedule = { millis, task ->
                delay = millis
                next = task
            },
        )
    }
}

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
