package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** App receipt policy only. SDK grant issuance/revision checks belong to the Binder fixtures. */
class ControlRuntimeJobReceiptsTest {
    private class Fixture {
        val records = mutableMapOf<String, JSONObject>()
        val checks = mutableListOf<Pair<String, String>>()
        val released = mutableListOf<Pair<String, String>>()
        var acceptedReference = "original-reference"
        var failWrite = false
        var failRemoval = false
        var failRelease = false
        fun ledger() = ControlRuntimeJobReceipts(Any(),
            read = { records[it]?.let { value -> JSONObject(value.toString()) } },
            write = { key, _, updated ->
                if (failWrite || failRemoval && !updated.has("sdk_job_reference")) false
                else { records[key] = JSONObject(updated.toString()); true }
            },
            check = { key, ref ->
                checks += key to ref
                if (ref != acceptedReference) throw SecurityException("Original revision revoked")
            },
            release = { key, ref ->
                if (failRelease) error("SDK storage unavailable")
                released += key to ref
            })
        fun reserve(key: String = "receipt-key") {
            records[key] = JSONObject().put("fingerprint", "unchanged-fingerprint").put("runtime", true)
                .put("reply", JSONObject().put("request_id", "original-request").put("status", "unknown"))
                .put("sdk_job_reference", "original-reference")
        }
    }

    @Test fun ordinaryAppKeysDoNotConsultSdkOrCreateProvenance() {
        val f = Fixture()
        val ledger = f.ledger()
        for (key in listOf("ui-request", "@job/generation/interval/1", "@recovery/owner", "@session/owner/end")) {
            ledger.claimRuntime(key)
            ledger.requireEffect(key)
            assertTrue(ledger.finish(key))
        }
        assertTrue(f.records.isEmpty())
        assertTrue(f.checks.isEmpty())
        assertTrue(f.released.isEmpty())
    }

    @Test fun oldReceiptWithoutReferenceCannotBeReauthorizedOrReplayed() {
        val f = Fixture()
        f.reserve()
        f.records.getValue("receipt-key").remove("sdk_job_reference")
        val original = f.records.getValue("receipt-key").toString()
        val ledger = f.ledger()
        assertThrows(SecurityException::class.java) { ledger.requireEffect("receipt-key") }
        assertThrows(SecurityException::class.java) { ledger.claimRuntime("receipt-key") }
        assertTrue(ledger.finish("receipt-key"))
        assertEquals(original, f.records.getValue("receipt-key").toString())
        assertTrue(f.checks.isEmpty())
    }

    @Test fun waitingSurvivesRestartWithOnlyItsOriginalReference() {
        val f = Fixture()
        f.reserve()
        f.ledger().claimRuntime("receipt-key")
        val restarted = f.ledger()
        assertTrue(restarted.reconcile("receipt-key", "waiting"))
        restarted.requireEffect("receipt-key")
        assertTrue(f.released.isEmpty())
        f.acceptedReference = "later-consent-reference"
        assertThrows(SecurityException::class.java) { restarted.requireEffect("receipt-key") }
        assertTrue(f.checks.all { it == ("receipt-key" to "original-reference") })
        assertEquals("original-reference", f.records.getValue("receipt-key").getString("sdk_job_reference"))
    }

    @Test fun providerCleanupCannotRetireRuntimeOwnedCommands() {
        val f = Fixture()
        f.reserve()
        val ledger = f.ledger()
        ledger.claimRuntime("receipt-key")
        assertTrue(ledger.finish("receipt-key", appOnly = true))
        assertTrue(ledger.reconcile("receipt-key", "running"))
        assertTrue(ledger.reconcile("receipt-key", "waiting"))
        assertTrue(f.released.isEmpty())
        ledger.requireEffect("receipt-key")
    }

    @Test fun interruptedUnknownIsRetiredWithoutChangingItsReceiptOrCheckingNewConsent() {
        val f = Fixture()
        f.reserve()
        val ledger = f.ledger()
        ledger.claimRuntime("receipt-key")
        val before = f.records.getValue("receipt-key")
        val reply = before.getJSONObject("reply").toString()
        f.acceptedReference = "revoked"
        val checks = f.checks.size
        assertTrue(f.ledger().reconcile("receipt-key", "unknown"))
        val after = f.records.getValue("receipt-key")
        assertEquals(reply, after.getJSONObject("reply").toString())
        assertEquals(before.getString("fingerprint"), after.getString("fingerprint"))
        assertEquals(checks, f.checks.size)
        assertTrue(after.getBoolean("sdk_job_finished"))
        assertFalse(after.has("sdk_job_reference"))
        assertThrows(SecurityException::class.java) { f.ledger().requireEffect("receipt-key") }
    }

    @Test fun failedOwnershipWriteNeverHandsWorkToRuntime() {
        val f = Fixture()
        f.reserve()
        f.failWrite = true
        assertThrows(IllegalStateException::class.java) { f.ledger().claimRuntime("receipt-key") }
        assertFalse(f.records.getValue("receipt-key").optBoolean("sdk_runtime_owned"))
        assertTrue(f.released.isEmpty())
    }

    @Test fun failedTerminalWriteRetainsTheExactReferenceWithoutReleasing() {
        val f = Fixture()
        f.reserve()
        f.failWrite = true
        assertFalse(f.ledger().finish("receipt-key"))
        assertEquals("original-reference", f.records.getValue("receipt-key").getString("sdk_job_reference"))
        assertTrue(f.released.isEmpty())
    }

    @Test fun failedReleaseAndFailedRemovalRemainIdempotentlyCleanable() {
        val f = Fixture()
        f.reserve()
        f.failRelease = true
        assertThrows(IllegalStateException::class.java) { f.ledger().finish("receipt-key") }
        assertTrue(f.records.getValue("receipt-key").getBoolean("sdk_job_finished"))
        assertThrows(SecurityException::class.java) { f.ledger().requireEffect("receipt-key") }
        f.failRelease = false
        f.failRemoval = true
        assertFalse(f.ledger().finish("receipt-key"))
        assertEquals("original-reference", f.records.getValue("receipt-key").getString("sdk_job_reference"))
        f.failRemoval = false
        assertTrue(f.ledger().finish("receipt-key"))
        assertEquals(listOf("receipt-key" to "original-reference", "receipt-key" to "original-reference"), f.released)
        assertTrue(f.ledger().finish("receipt-key"))
        assertEquals(2, f.released.size)
    }

    @Test fun knownAppliedInputsPublishAfterRevocationButNewLocalEditsDoNot() {
        var writes = 0
        var checks = 0
        val denied = { checks++; throw SecurityException("Revoked") }
        publishControlCommandInputs(true, denied) { writes++ }
        assertEquals(1, writes)
        assertEquals(0, checks)
        assertThrows(SecurityException::class.java) { publishControlCommandInputs(false, denied) { writes++ } }
        assertEquals(1, writes)
        assertEquals(1, checks)
    }
}
