package dev.aicore.app.phone.mcp

import org.junit.Assert.*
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

    private fun finishDenied(record: AndroidMcpPendingRevocation, v2: Boolean) {
        record.complete(caller, provider, v2, access = { false }, revoke = {
            fail("Read-only recovery must not revoke")
            AndroidMcpProtocol.AccessState(0, 0, false)
        })
        store().finish(id, record)
    }

    @Test fun offIsDurableAndConsumesObservedGrantBeforeReturning() {
        store().observe(id, caller, provider, 17)
        val first = store().begin(id, caller, provider)
        assertEquals(17L, first.pending.throughRevision)
        assertEquals(first.pending, store().pending(id)) // A new owner reads the durable record.
        assertEquals(setOf(id), disk.keys)
        assertFalse(first.claimInitialCapture())
    }

    @Test fun originalLiveOffCanCaptureExistingV2GrantOnceBeforeRevoke() {
        val first = store().begin(id, caller, provider)
        assertNull(store().pending(id)!!.throughRevision)
        assertTrue(first.claimInitialCapture())
        val pinned = store().capture(id, first.pending, 23)
        assertFalse(first.claimInitialCapture())
        var revokes = 0
        pinned.complete(caller, provider, true, access = { false }, revoke = { cutoff ->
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
            restarted.pending.complete(caller, provider, true, access = { true }, revoke = {
                throw AssertionError("Unknown cutoff must never target a later grant")
            })
        }
        assertEquals(first.pending, store().pending(id))
    }

    @Test fun retryKeepsOriginalCutoffAndDoesNotRevokeNewerGrant() {
        store().observe(id, caller, provider, 7)
        val original = store().begin(id, caller, provider).pending
        val retried = store().begin(id, caller, provider)
        assertEquals(original, retried.pending)
        assertFalse(retried.claimInitialCapture())
        error("provider_disabled") { store().observe(id, caller, provider, 8) }
        error("provider_revoke_failed") {
            retried.pending.complete(caller, provider, true, access = {
                throw AssertionError("A newer grant cannot acknowledge the old OFF")
            }, revoke = { cutoff ->
                assertEquals(7L, cutoff)
                AndroidMcpProtocol.AccessState(8, 7, true)
            })
        }
        assertEquals(7L, store().pending(id)!!.throughRevision)
    }

    @Test fun failedInitialCommitDoesNotReturnAcceptedOff() {
        store().observe(id, caller, provider, 3)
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
        store().observe(id, caller, provider, 9)
        val original = store().begin(id, caller, provider).pending
        for ((nextCaller, nextProvider) in listOf(caller to "replacement", "new-caller" to provider)) {
            error("provider_changed") { store().begin(id, nextCaller, nextProvider) }
            error("provider_changed") {
                original.complete(nextCaller, nextProvider, true,
                    access = { throw AssertionError("Wrong installation") },
                    revoke = { throw AssertionError("Wrong installation") })
            }
            assertEquals(original, store().pending(id))
        }
    }

    @Test fun freshOffCanSupersedeInstallationWithoutReusingOldCutoffOrCompletion() {
        store().observe(id, caller, provider, 50)
        val old = store().begin(id, caller, provider).pending
        val replacement = store().begin(id, caller, "replacement", supersedeInstallation = true)
        assertEquals("replacement", replacement.pending.providerIdentity)
        assertNull(replacement.pending.throughRevision)
        assertTrue(replacement.claimInitialCapture())
        error("provider_disabled") { store().finish(id, old) }
        assertEquals(replacement.pending, store().pending(id))
    }

    @Test fun freshOnReplacementRecoveryNeedsCurrentDenialAndNeverTransfersTheOldRecord() {
        store().observe(id, caller, provider, 50)
        val old = store().begin(id, caller, provider).pending
        error("provider_changed") { old.confirmReplacementDenied(caller, "replacement") { true } }
        assertEquals(old, store().pending(id))
        error("provider_unavailable") {
            old.confirmReplacementDenied(caller, "replacement") { throw AndroidMcpException("provider_unavailable") }
        }
        assertEquals(old, store().pending(id))
        old.confirmReplacementDenied(caller, "replacement") { false }
        store().finish(id, old)
        assertNull(store().pending(id))
        // Recovery only removes an OFF record. It writes no opt-in or observed grant.
        assertTrue(disk.isEmpty())
    }

    @Test fun legacyUnknownIntentRecoversOnlyOnIndependentDenial() {
        disk[id] = provider // Previous draft's persisted format has no caller or cutoff.
        val pending = store().begin(id, caller, provider)
        assertNull(pending.pending.callerIdentity)
        assertNull(pending.pending.throughRevision)
        assertFalse(pending.claimInitialCapture())
        error("provider_revoke_unsupported") {
            pending.pending.complete(caller, provider, false, access = { true }, revoke = {
                throw AssertionError("Legacy provider cannot revoke")
            })
        }
        assertNotNull(store().pending(id))
        finishDenied(pending.pending, v2 = false)
        assertNull(store().pending(id))
    }

    @Test fun unknownV2CanRecoverOnDenialWithoutInventingACutoff() {
        val pending = store().begin(id, caller, provider).pending
        finishDenied(pending, v2 = true)
        assertNull(store().pending(id))
    }

    @Test fun unavailableAccessDoesNotCountAsIndependentDenial() {
        val pending = store().begin(id, caller, provider).pending
        error("provider_unavailable") {
            pending.complete(caller, provider, false,
                access = { throw AndroidMcpException("provider_unavailable") },
                revoke = { throw AssertionError("Unsupported") })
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
                "v1\n$caller\n$provider\n9223372036854775808", "v1\n$caller\n$provider\n-\nextra")) {
            error("provider_outcome_unknown") { AndroidMcpPendingRevocation.decode(encoded) }
        }
    }
}
