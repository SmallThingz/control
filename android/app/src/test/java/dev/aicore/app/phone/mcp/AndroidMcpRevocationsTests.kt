package dev.aicore.app.phone.mcp

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMcpRevocationsTest {
    private val id = "example.provider/example.provider.Service"
    private val caller = "control:10001:1:signer"
    private val provider = "10002:2:provider-signer"
    private val disk = mutableMapOf<String, String>()
    private var writesSucceed = true

    private fun store() = AndroidMcpRevocations(disk::get) { changes ->
        if (writesSucceed) changes.forEach { (key, value) ->
            if (value == null) disk.remove(key) else disk[key] = value
        }
        writesSucceed
    }

    private fun error(code: String, operation: () -> Unit) {
        assertEquals(code, assertThrows(AndroidMcpException::class.java) { operation() }.code)
    }

    private fun finishDenied(record: AndroidMcpPendingRevocation) {
        record.complete(caller, provider, access = { false }, revoke = {
            fail("Read-only recovery must not revoke")
            AndroidMcpProtocol.AccessState(0, 0, false)
        }, accessState = { AndroidMcpProtocol.AccessState(8, 8, false) })
        store().finish(id, record)
    }

    private fun captured(revision: Long): AndroidMcpPendingRevocation {
        val attempt = store().begin(id, caller, provider)
        assertTrue(attempt.claimInitialCapture())
        return store().capture(id, attempt.pending, revision)
    }

    @Test fun offIsDurableAndConsumesObservedGrantBeforeReturning() {
        disk["observed:$id"] = "v1\n$caller\n$provider\n17"
        val first = store().begin(id, caller, provider)
        assertNull(first.pending.throughRevision)
        assertEquals(first.pending, store().pending(id)) // A new owner reads the durable record.
        assertEquals(setOf(id), disk.keys)
        assertTrue(first.claimInitialCapture())
    }

    @Test fun originalLiveOffCanCaptureExistingV2GrantOnceBeforeRevoke() {
        val first = store().begin(id, caller, provider)
        assertNull(store().pending(id)!!.throughRevision)
        assertTrue(first.claimInitialCapture())
        val pinned = store().capture(id, first.pending, 23)
        assertFalse(first.claimInitialCapture())
        var revokes = 0
        pinned.complete(caller, provider, access = { false }, revoke = { cutoff ->
            // The independent persisted read already contains the exact cutoff at dispatch.
            assertEquals(23L, store().pending(id)!!.throughRevision)
            assertEquals(23L, cutoff)
            revokes++
            AndroidMcpProtocol.AccessState(23, 23, false)
        })
        store().finish(id, pinned)
        assertEquals(1, revokes)
        assertNull(store().pending(id))
    }

    @Test fun deathBeforeCaptureOrReadFailureDoesNotGiveRecoveryAnotherTicket() {
        val first = store().begin(id, caller, provider)
        assertTrue(first.claimInitialCapture()) // The subsequent state read can fail or die.
        val restarted = store().begin(id, caller, provider)
        assertEquals(first.pending, restarted.pending)
        assertFalse(restarted.claimInitialCapture())
        error("provider_outcome_unknown") {
            restarted.pending.complete(caller, provider, access = { true }, revoke = {
                throw AssertionError("Unknown cutoff must never target a later grant")
            })
        }
        assertEquals(first.pending, store().pending(id))
    }

    @Test fun retryKeepsOriginalCutoffAndDoesNotRevokeNewerGrant() {
        val original = captured(7)
        val retried = store().begin(id, caller, provider)
        assertEquals(original, retried.pending)
        assertFalse(retried.claimInitialCapture())
        error("provider_disabled") { store().capture(id, original, 8) }
        error("provider_revoke_failed") {
            retried.pending.complete(caller, provider, access = {
                throw AssertionError("A newer grant cannot acknowledge the old OFF")
            }, revoke = { cutoff ->
                assertEquals(7L, cutoff)
                AndroidMcpProtocol.AccessState(8, 7, true)
            })
        }
        assertEquals(7L, store().pending(id)!!.throughRevision)
    }

    @Test fun failedInitialCommitDoesNotReturnAcceptedOff() {
        writesSucceed = false
        error("provider_unavailable") { store().begin(id, caller, provider) }
        assertNull(store().pending(id))
    }

    @Test fun failedCutoffCommitCannotProceedToRevokeAndRestartStaysUnknown() {
        val first = store().begin(id, caller, provider)
        assertTrue(first.claimInitialCapture())
        writesSucceed = false
        error("provider_unavailable") { store().capture(id, first.pending, 4) }
        writesSucceed = true
        val recovery = store().begin(id, caller, provider)
        assertNull(recovery.pending.throughRevision)
        assertFalse(recovery.claimInitialCapture())
    }

    @Test fun identityAndCallerMismatchCannotRetargetAnOldRevocation() {
        val original = captured(9)
        for ((nextCaller, nextProvider) in listOf(caller to "replacement", "new-caller" to provider)) {
            error("provider_changed") { store().begin(id, nextCaller, nextProvider) }
            error("provider_changed") {
                original.complete(nextCaller, nextProvider,
                    access = { throw AssertionError("Wrong installation") },
                    revoke = { throw AssertionError("Wrong installation") })
            }
            assertEquals(original, store().pending(id))
        }
    }

    @Test fun freshOffCanSupersedeInstallationWithoutReusingOldCutoffOrCompletion() {
        val old = captured(50)
        val replacement = store().begin(id, caller, "replacement", supersedeInstallation = true)
        assertEquals("replacement", replacement.pending.providerIdentity)
        assertNull(replacement.pending.throughRevision)
        assertTrue(replacement.claimInitialCapture())
        error("provider_disabled") { store().finish(id, old) }
        assertEquals(replacement.pending, store().pending(id))
    }

    @Test fun freshOnReplacementRecoveryNeedsCurrentDenialAndNeverTransfersTheOldRecord() {
        val old = captured(50)
        error("provider_changed") { old.confirmReplacementDenied(caller, "replacement", { AndroidMcpProtocol.AccessState(0, 0, false) }) { true } }
        assertEquals(old, store().pending(id))
        error("provider_unavailable") {
            old.confirmReplacementDenied(caller, "replacement", { AndroidMcpProtocol.AccessState(0, 0, false) }) { throw AndroidMcpException("provider_unavailable") }
        }
        assertEquals(old, store().pending(id))
        old.confirmReplacementDenied(caller, "replacement", { AndroidMcpProtocol.AccessState(0, 0, false) }) { false }
        store().finish(id, old)
        assertNull(store().pending(id))
        // Recovery only removes an OFF record. It writes no opt-in or observed grant.
        assertTrue(disk.isEmpty())
    }

    @Test fun migratedIdentityOnlyIntentNeedsFullRevocationEvidence() {
        disk[id] = provider // Previous draft's persisted format has no caller or cutoff.
        val attempt = store().begin(id, caller, provider)
        val pending = attempt.pending
        assertNull(pending.callerIdentity)
        assertNull(pending.throughRevision)
        assertFalse(attempt.claimInitialCapture())
        error("provider_outcome_unknown") {
            pending.complete(caller, provider, access = { false },
                revoke = { throw AssertionError("Unknown cutoff") },
                accessState = { AndroidMcpProtocol.AccessState(9, 8, false) })
        }
        assertEquals(pending, store().pending(id))
        finishDenied(pending)
        assertNull(store().pending(id))
    }

    @Test fun unknownV2CanRecoverOnDenialWithoutInventingACutoff() {
        val pending = store().begin(id, caller, provider).pending
        finishDenied(pending)
        assertNull(store().pending(id))
    }

    @Test fun unavailableAccessDoesNotCountAsIndependentDenial() {
        val pending = store().begin(id, caller, provider).pending
        error("provider_unavailable") {
            pending.complete(caller, provider,
                access = { throw AndroidMcpException("provider_unavailable") },
                revoke = { throw AssertionError("Unknown cutoff") },
                accessState = { AndroidMcpProtocol.AccessState(8, 8, false) })
        }
        assertEquals(pending, store().pending(id))
    }

    @Test fun failedCompletionCommitRetainsPendingIntent() {
        val pending = store().begin(id, caller, provider).pending
        writesSucceed = false
        error("provider_unavailable") { store().finish(id, pending) }
        assertEquals(pending, store().pending(id))
    }

    @Test fun failedDiskCommitCannotUsePublishedMemoryEditToLosePendingOrGainCutoff() {
        val memory = mutableMapOf<String, String>()
        var success = true
        val records = AndroidMcpRevocations(memory::get) { changes ->
            changes.forEach { (key, value) -> if (value == null) memory.remove(key) else memory[key] = value }
            success
        }
        val unknown = records.begin(id, caller, provider).pending
        success = false
        error("provider_unavailable") { records.capture(id, unknown, 8) }
        assertNull(records.pending(id)!!.throughRevision)
        error("provider_unavailable") { records.finish(id, unknown) }
        assertTrue(records.hasPending(id))
        assertEquals(unknown, records.pending(id))
        success = true
        records.confirm(id, unknown)
        assertEquals(unknown, AndroidMcpPendingRevocation.decode(memory.getValue(id)))
    }

    @Test fun malformedRecordCannotCreateCutoffAuthority() {
        for (encoded in listOf("v1\n$caller\n$provider\n01", "v1\n-\n$provider\n2",
                "v1\n$caller\n$provider\n9223372036854775808", "v1\n$caller\n$provider\n-\nextra",
                "v2\n$caller\n$provider\n-\ncaptured", "v2\n$caller\n$provider\n8\nother")) {
            error("provider_outcome_unknown") { AndroidMcpPendingRevocation.decode(encoded) }
        }
    }

    @Test fun unknownV2DeniedAccessWithOutstandingConsentCannotAcknowledgeOff() {
        val pending = store().begin(id, caller, provider).pending
        var revoked = false
        error("provider_outcome_unknown") {
            pending.complete(caller, provider, access = { false },
                revoke = { revoked = true; AndroidMcpProtocol.AccessState(9, 9, false) },
                accessState = { AndroidMcpProtocol.AccessState(9, 8, false) })
        }
        assertFalse(revoked)
        assertEquals(pending, store().pending(id))
    }

    @Test fun unknownV2RequiresWatermarkAndIndependentAccessDenial() {
        val pending = store().begin(id, caller, provider).pending
        error("provider_outcome_unknown") {
            pending.complete(caller, provider, access = { true },
                revoke = { throw AssertionError("Unknown must not revoke") },
                accessState = { AndroidMcpProtocol.AccessState(8, 8, false) })
        }
        pending.complete(caller, provider, access = { false },
            revoke = { throw AssertionError("Unknown must not revoke") },
            accessState = { AndroidMcpProtocol.AccessState(8, 8, false) })
    }

    @Test fun knownCutoffEightCannotConsumePendingNineOrResampleAfterReopen() {
        val original = captured(8)
        val retry = store().begin(id, caller, provider)
        assertFalse(retry.claimInitialCapture())
        error("provider_revoke_failed") {
            retry.pending.complete(caller, provider, access = { false }, revoke = { cutoff ->
                assertEquals(8L, cutoff)
                AndroidMcpProtocol.AccessState(9, 8, false)
            }, accessState = { throw AssertionError("Known retry never captures revision nine") })
        }
        assertEquals(original, store().pending(id))
    }

    @Test fun v1CachedCutoffIsPreservedButNeverUpgradedOrSent() {
        disk[id] = "v1\n$caller\n$provider\n7"
        val retry = store().begin(id, caller, provider)
        assertEquals(7L, retry.pending.throughRevision)
        assertFalse(retry.pending.cutoffCaptured)
        assertFalse(retry.claimInitialCapture())
        assertEquals(retry.pending, store().pending(id)) // Persisted v2 retains unverified provenance.
        error("provider_outcome_unknown") {
            retry.pending.complete(caller, provider, access = { false },
                revoke = { throw AssertionError("v1 cached cutoff is not an OFF snapshot") },
                accessState = { AndroidMcpProtocol.AccessState(8, 7, false) })
        }
        retry.pending.complete(caller, provider, access = { false },
            revoke = { throw AssertionError("Read-only proof must not revoke") },
            accessState = { AndroidMcpProtocol.AccessState(8, 8, false) })
    }

    @Test fun unavailableV2StateRetainsTheRecordEvenWhenAccessWouldBeDenied() {
        val pending = store().begin(id, caller, provider).pending
        error("provider_unavailable") {
            pending.complete(caller, provider, access = { false },
                revoke = { throw AssertionError("Unknown cutoff") },
                accessState = { throw AndroidMcpException("provider_unavailable") })
        }
        assertEquals(pending, store().pending(id))
    }

    @Test fun replacementV2RecoveryCannotClearWhileItsConsentIsPending() {
        val pending = captured(7)
        error("provider_changed") {
            pending.confirmReplacementDenied(caller, "replacement",
                accessState = { AndroidMcpProtocol.AccessState(8, 7, false) }) { false }
        }
        assertEquals(pending, store().pending(id))
        pending.confirmReplacementDenied(caller, "replacement",
            accessState = { AndroidMcpProtocol.AccessState(8, 8, false) }) { false }
    }
}

/** Exercises production route retirement and cutoff persistence with scripted provider replies. */
class AndroidMcpCachedCutoffRegressionTest {
    @Test fun cachedGrantSevenCannotLeaveConsentEightGrantableAfterOffSuccess() {
        val id = "example.provider/example.provider.Service"
        val identity = "10002:2:provider-signer"
        val caller = "control:10001:1:signer"
        val optIns = mutableMapOf<String, String>()
        val disk = mutableMapOf("observed:$id" to "v1\n$caller\n$identity\n7")
        val records = AndroidMcpRevocations(disk::get) { changes ->
            changes.forEach { (key, value) -> if (value == null) disk.remove(key) else disk[key] = value }
            true
        }
        val registry = AndroidMcpState(optIns::get, { key, value ->
            if (value == null) optIns.remove(key) else optIns[key] = value
            true
        }, { "reference" })
        assertTrue(registry.completeEnable(registry.beginEnable(id, identity)))
        val pendingOn = registry.beginEnable(id, identity)
        // Provider independently revoked grant seven, then requestConsent issued eight.
        val issued = 8L
        var revokedThrough = 7L
        var granted = false
        val off = registry.beginDisable(id, identity)
        var original: AndroidMcpRevocationAttempt? = null
        registry.dispatchDisable(off) {
            original = records.begin(id, caller, identity)
            assertTrue(registry.persistDisable(off))
        }
        assertThrows(AndroidMcpException::class.java) { registry.completeEnable(pendingOn) }
        val attempt = requireNotNull(original)
        var record = requireNotNull(records.pending(id))
        if (record.throughRevision == null && attempt.claimInitialCapture()) {
            registry.dispatchDisable(off) { record = records.capture(id, record, issued) }
        }
        val cutoffs = mutableListOf<Long>()
        record.complete(caller, identity, access = { granted }, revoke = { cutoff ->
            registry.dispatchDisable(off) {
                cutoffs += cutoff
                revokedThrough = maxOf(revokedThrough, cutoff)
            }
            AndroidMcpProtocol.AccessState(issued, revokedThrough, granted)
        })
        registry.dispatchDisable(off) { records.finish(id, record) }
        registry.finishDisable(off)
        assertFalse(registry.isEnabled(id, identity))
        // An Allow on the already issued provider consent is rejected only by its watermark.
        if (issued > revokedThrough) granted = true
        assertFalse("OFF acknowledged, but the already-issued consent eight still grants", granted)
        assertEquals(listOf(8L), cutoffs)
        assertNull(records.pending(id))
    }
}

class AndroidMcpRouteLifecycleTest {
    private val provider = "example.provider/example.provider.McpService"
    private val identity = "uid:installation:signer"
    private val saved = mutableMapOf<String, String>()
    private var writes = 0
    private var nextReference = 0
    private val state = AndroidMcpState(
        load = saved::get,
        save = { id, value ->
            writes++
            if (value == null) saved.remove(id) else saved[id] = value
            true
        },
        newReference = { "route-${++nextReference}" },
    )

    private fun enable(): AndroidMcpRoute {
        assertTrue(state.completeEnable(state.beginEnable(provider, identity)))
        return requireNotNull(state.capture(provider))
    }

    @Test fun lostGrantRetiresAnEarlierActiveResultWithoutClearingTheLocalOptIn() {
        val route = enable()
        val authorized = listOf(AndroidMcpAuthorizedProvider(provider, "Provider", route))
        val installed = listOf(AndroidMcpProvider(provider, "example.provider", "Provider", true))
        assertTrue(state.observeAccess(route) { true })
        assertEquals(route, state.capture(provider))

        // A later access check observes revocation before the earlier result is published.
        assertFalse(state.observeAccess(route) { false })

        assertTrue(currentAndroidMcpAuthorizedProviders(
            authorized, mapOf(provider to identity), state::isCurrent, { true },
        ).isEmpty())
        assertEquals(installed, inactiveAndroidMcpProviders(installed, authorized, state::isCurrent, { true }))
        assertTrue(state.isEnabled(provider, identity))
        assertEquals(1, writes)
        assertNull(state.lookup(provider, route.reference))
        val failure = assertThrows(AndroidMcpException::class.java) {
            state.dispatch(route) { error("Retired route dispatched") }
        }
        assertEquals("provider_disabled", failure.code)
        val recovered = requireNotNull(state.capture(provider))
        assertTrue(state.observeAccess(recovered) { true })
        assertNotEquals(route.reference, recovered.reference)
        assertNull(state.lookup(provider, route.reference))
    }

    @Test fun failedProviderWorkRetiresOnlyTheRouteAndPreservesTheExactFailure() {
        for (code in listOf("provider_denied", "provider_unavailable", "provider_changed", "provider_outcome_unknown")) {
            val route = enable()
            val original = AndroidMcpException(code)
            val failure = assertThrows(AndroidMcpException::class.java) {
                state.observeRoute(route) { throw original }
            }
            assertSame(original, failure)
            assertFalse(state.isCurrent(route))
            assertTrue(state.isEnabled(provider, identity))
        }
    }

    @Test fun lateFailureCannotRetireAReplacementRouteOrBlockRegistryWork() {
        val route = enable()
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val original = AndroidMcpException("provider_unavailable")
        try {
            val failed = worker.submit<AndroidMcpException> {
                assertThrows(AndroidMcpException::class.java) {
                    state.observeRoute(route) {
                        assertFalse(Thread.holdsLock(state))
                        entered.countDown()
                        assertTrue(finish.await(5, TimeUnit.SECONDS))
                        throw original
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFalse(state.observeAccess(route) { false })
            val current = requireNotNull(state.capture(provider))
            assertTrue(state.observeAccess(current) { true })
            finish.countDown()
            assertSame(original, failed.get(5, TimeUnit.SECONDS))
            assertTrue(state.isCurrent(current))
            assertNull(state.lookup(provider, route.reference))
            assertEquals(1, writes)
        } finally {
            finish.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun lostGrantDoesNotCancelAnExplicitConnectionRequestInTheSameGeneration() {
        enable()
        val selection = state.beginEnable(provider, identity)
        val route = requireNotNull(state.capture(provider))
        assertFalse(state.observeAccess(route) { false })

        assertTrue(state.isCurrent(selection))
        assertTrue(state.completeEnable(selection))
        val current = requireNotNull(state.capture(provider))
        assertNotEquals(route.reference, current.reference)
        assertFalse(state.observeAccess(route) { false })
        assertTrue(state.isCurrent(current))
    }

    @Test fun callerAdmissionLossDoesNotChangeProviderAuthorization() {
        val route = enable()
        val original = AndroidMcpException("provider_forbidden")
        val failure = assertThrows(AndroidMcpException::class.java) {
            state.observeAccess(route) { throw original }
        }
        assertSame(original, failure)
        assertTrue(state.isCurrent(route))
        assertTrue(state.isEnabled(provider, identity))
        assertEquals(1, writes)
    }
}
