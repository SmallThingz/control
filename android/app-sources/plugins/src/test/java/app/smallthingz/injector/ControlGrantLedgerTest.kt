package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

/** Uses the production ledger; the map substitutes only its durable storage boundary. */
class ControlGrantLedgerTest {
    private val installation = "v2:1000:12345:app.example.client:signer"
    private class Store {
        val disk = mutableMapOf<String, ControlGrantLedger.State>()
        var rejectWrite = false
        var throwWrite = false
        var memoryChangedDespiteFailure = false
        var writes = 0
        fun open() = ControlGrantLedger({ disk[it] }, { key, state ->
            writes++
            if (throwWrite) throw IllegalStateException("storage")
            if (!rejectWrite || memoryChangedDespiteFailure) disk[key] = state
            !rejectWrite
        })
    }
    private inline fun <reified T : Throwable> rejects(block: () -> Unit) {
        try { block(); fail("Expected ${T::class.java.simpleName}") }
        catch (failure: Throwable) { if (failure !is T) throw failure }
    }
    private fun approve(ledger: ControlGrantLedger, key: String, token: String): Long {
        val revision = ledger.begin(key, token)
        assertTrue(ledger.decide(key, token, revision, true))
        return revision
    }

    @Test fun oldCutoffRetiresOldGrantButPreservesNewerPendingAndApproval() {
        val ledger = Store().open()
        assertEquals(1L, approve(ledger, installation, "one"))
        assertEquals(2L, ledger.begin(installation, "two"))
        assertEquals(ControlGrantLedger.State(2, 0, 1), ledger.revoke(installation, 1))
        assertTrue(ledger.isPending(installation, "two", 2))
        assertTrue(ledger.decide(installation, "two", 2, true))
        assertEquals(ControlGrantLedger.State(2, 2, 1), ledger.revoke(installation, 1))
        assertTrue(ledger.state(installation).granted)
    }

    @Test fun pendingOnlyCutoffPreventsStaleAllow() {
        val ledger = Store().open()
        ledger.begin(installation, "one")
        ledger.begin(installation, "two")
        assertEquals(ControlGrantLedger.State(2, 0, 2), ledger.revoke(installation, 2))
        assertFalse(ledger.decide(installation, "two", 2, true))
        assertFalse(ledger.state(installation).granted)
    }

    @Test fun replayUnderFailingWritesPreservesNewerGrantAndPendingWithoutWriting() {
        val store = Store()
        val ledger = store.open()
        approve(ledger, installation, "one")
        ledger.begin(installation, "two")
        ledger.revoke(installation, 1)
        assertTrue(ledger.decide(installation, "two", 2, true))
        val writes = store.writes
        store.rejectWrite = true
        assertEquals(ControlGrantLedger.State(2, 2, 1), ledger.revoke(installation, 1))
        assertEquals(writes, store.writes)
        assertTrue(ledger.state(installation).granted)
        store.rejectWrite = false
        ledger.begin(installation, "three")
        val pendingWrites = store.writes
        store.rejectWrite = true
        assertEquals(ControlGrantLedger.State(3, 2, 1), ledger.revoke(installation, 1))
        assertEquals(pendingWrites, store.writes)
        assertTrue(ledger.isPending(installation, "three", 3))
    }

    @Test fun persistedTombstoneSurvivesRestartAndRevisionNeverResets() {
        val store = Store()
        val first = store.open()
        approve(first, installation, "one")
        first.begin(installation, "two")
        first.revokeCurrent(installation)
        val restarted = store.open()
        assertEquals(ControlGrantLedger.State(2, 0, 2), restarted.state(installation))
        assertFalse(restarted.decide(installation, "two", 2, true))
        assertEquals(3L, restarted.begin(installation, "three"))
    }

    @Test fun restartKeepsGrantButExpiresUnfinishedNonce() {
        val store = Store()
        val first = store.open()
        approve(first, installation, "one")
        first.begin(installation, "two")
        val restarted = store.open()
        assertEquals(ControlGrantLedger.State(2, 1, 0), restarted.state(installation))
        assertFalse(restarted.decide(installation, "two", 2, true))
    }

    @Test fun replacementAndConsumedNoncesCannotGrant() {
        val ledger = Store().open()
        ledger.begin(installation, "one")
        ledger.begin(installation, "two")
        assertFalse(ledger.decide(installation, "one", 1, true))
        assertFalse(ledger.decide(installation, "wrong", 2, true))
        assertFalse(ledger.decide(installation, "two", 1, true))
        assertTrue(ledger.decide(installation, "two", 2, true))
        assertFalse(ledger.decide(installation, "two", 2, true))
    }

    @Test fun denialConsumesNonceAndPreservesRevisionHistory() {
        val store = Store()
        val ledger = store.open()
        ledger.begin(installation, "one")
        assertTrue(ledger.decide(installation, "one", 1, false))
        assertFalse(ledger.decide(installation, "one", 1, true))
        assertEquals(ControlGrantLedger.State(1, 0, 0), store.open().state(installation))
    }

    @Test fun decliningReplacementDoesNotSilentlyRevokeEarlierApproval() {
        val ledger = Store().open()
        approve(ledger, installation, "one")
        ledger.begin(installation, "two")
        assertTrue(ledger.decide(installation, "two", 2, false))
        assertFalse(ledger.decide(installation, "two", 2, true))
        assertEquals(ControlGrantLedger.State(2, 1, 0), ledger.state(installation))
    }

    @Test fun cancellationDoesNotUndoIssuedRevisionOrCancelReplacement() {
        val ledger = Store().open()
        ledger.begin(installation, "one")
        ledger.begin(installation, "two")
        ledger.cancel(installation, "one")
        assertTrue(ledger.isPending(installation, "two", 2))
        ledger.cancel(installation, "two")
        assertFalse(ledger.decide(installation, "two", 2, true))
        assertEquals(ControlGrantLedger.State(2, 0, 0), ledger.state(installation))
    }

    @Test fun differentInstallationAndCallerNeverShareGrantOrNonce() {
        val ledger = Store().open()
        approve(ledger, installation, "one")
        ledger.begin(installation, "two")
        for (other in listOf("v2:2000:12345:app.example.client:signer",
            "v2:1000:12346:app.example.other:signer", "v2:1000:12345:app.example.client:other")) {
            assertEquals(ControlGrantLedger.State(), ledger.state(other))
            assertFalse(ledger.decide(other, "two", 2, true))
            ledger.revokeCurrent(other)
        }
        assertTrue(ledger.state(installation).granted)
        assertTrue(ledger.isPending(installation, "two", 2))
    }

    @Test fun issuedIsDurableBeforeConsentCanBeReturned() {
        val store = Store()
        val ledger = store.open()
        val revision = ledger.begin(installation, "one")
        assertEquals(revision, store.disk.getValue(installation).revision)
        assertEquals(1, store.writes)
        assertFalse(store.disk.getValue(installation).granted)
    }

    @Test fun failedIssuanceCannotReturnARevisionOrAuthorizeEvenIfMemoryChanged() {
        val store = Store()
        val ledger = store.open()
        store.rejectWrite = true
        store.memoryChangedDespiteFailure = true
        rejects<ControlGrantLedger.Unavailable> { ledger.begin(installation, "one") }
        rejects<ControlGrantLedger.Unavailable> { ledger.state(installation) }
        assertFalse(ledger.decide(installation, "one", 1, true))
    }

    @Test fun failedApprovalNeverAuthorizesFromChangedPreferencesMemory() {
        val store = Store()
        val ledger = store.open()
        ledger.begin(installation, "one")
        store.rejectWrite = true
        store.memoryChangedDespiteFailure = true
        rejects<ControlGrantLedger.Unavailable> { ledger.decide(installation, "one", 1, true) }
        rejects<ControlGrantLedger.Unavailable> { ledger.state(installation) }
        assertFalse(ledger.decide(installation, "one", 1, true))
    }

    @Test fun failedRevokeHasNoSuccessAndDisablesCurrentProcessGrant() {
        val store = Store()
        val ledger = store.open()
        approve(ledger, installation, "one")
        store.rejectWrite = true
        rejects<ControlGrantLedger.Unavailable> { ledger.revoke(installation, 1) }
        rejects<ControlGrantLedger.Unavailable> { ledger.state(installation) }
        // No acknowledgement claimed disk changed: the old durable grant remains on failed I/O.
        assertTrue(store.open().state(installation).granted)
    }

    @Test fun thrownStorageFailureIsUnavailableNotSuccessfulRevocation() {
        val store = Store()
        val ledger = store.open()
        ledger.begin(installation, "one")
        store.throwWrite = true
        rejects<ControlGrantLedger.Unavailable> { ledger.revokeCurrent(installation) }
        rejects<ControlGrantLedger.Unavailable> { ledger.state(installation) }
    }

    @Test fun corruptStorageIsUnavailableAndCannotBeReissuedFromZero() {
        var writes = 0
        val ledger = ControlGrantLedger({ throw IllegalArgumentException("malformed") }, { _, _ -> writes++; true })
        rejects<ControlGrantLedger.Unavailable> { ledger.state(installation) }
        rejects<ControlGrantLedger.Unavailable> { ledger.begin(installation, "one") }
        assertEquals(0, writes)
    }

    @Test fun overflowCannotWrapOrInvalidateExistingGrant() {
        val store = Store()
        store.disk[installation] = ControlGrantLedger.State(Long.MAX_VALUE, Long.MAX_VALUE, 0)
        val ledger = store.open()
        rejects<ControlGrantLedger.Unavailable> { ledger.begin(installation, "overflow") }
        assertTrue(ledger.state(installation).granted)
        assertEquals(0, store.writes)
        assertFalse(ledger.revokeCurrent(installation).granted)
    }

    @Test fun invalidFutureCutoffsCannotChangeStateOrNonce() {
        val store = Store()
        val ledger = store.open()
        ledger.begin(installation, "one")
        rejects<IllegalArgumentException> { ledger.revoke(installation, 2) }
        rejects<IllegalArgumentException> { ledger.revoke(installation, -1) }
        assertEquals(1, store.writes)
        assertTrue(ledger.isPending(installation, "one", 1))
    }

    @Test fun cutoffGrammarIsCanonicalDecimalLongOnly() {
        for (invalid in listOf("", "00", "01", "-1", "+1", " 1", "1 ", "1.0", "1e0", "١", "9223372036854775808")) {
            rejects<IllegalArgumentException> { ControlGrantLedger.parseRevision(invalid) }
        }
        assertEquals(0L, ControlGrantLedger.parseRevision("0"))
        assertEquals(Long.MAX_VALUE, ControlGrantLedger.parseRevision(Long.MAX_VALUE.toString()))
    }

    @Test fun invalidRestoredStateCannotRepresentAnAuthorizedGrant() {
        for (construct in listOf<() -> Unit>(
            { ControlGrantLedger.State(-1, 0, 0) }, { ControlGrantLedger.State(1, 0, 2) },
            { ControlGrantLedger.State(1, 2, 0) }, { ControlGrantLedger.State(1, 1, 1) },
            { ControlGrantLedger.State(1, -1, 0) })) rejects<IllegalArgumentException>(construct)
    }
}
