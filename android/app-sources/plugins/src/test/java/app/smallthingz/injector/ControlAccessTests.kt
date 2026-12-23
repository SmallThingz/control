package app.smallthingz.injector

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.database.sqlite.SQLiteException
import android.os.Looper
import app.smallthingz.injector.awake.ScreenAwakeCapability
import java.util.concurrent.ExecutionException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow

class ControlAccessClientsTest {
    @Test fun approvedRowsRequireTheSameCurrentUidPackageAndSigner() {
        val saved = ControlAccess.Caller(12345, "app.example.client", "old-signer")
        val grant = ControlAccess.Client(saved, "Saved name", ControlAccess.Scope.MANAGE)
        fun rows(current: ControlAccess.Caller?) = ControlAccess.activeClients(listOf(grant), { uid ->
            assertEquals(saved.uid, uid)
            current
        }) { caller ->
            assertEquals(saved, caller)
            "Current name"
        }

        assertEquals(listOf(grant.copy(label = "Current name")), rows(saved))
        assertEquals(emptyList<ControlAccess.Client>(), rows(saved.copy(signer = "new-signer")))
        assertEquals(emptyList<ControlAccess.Client>(), rows(saved.copy(packageName = "app.example.other")))
        assertEquals(emptyList<ControlAccess.Client>(), rows(saved.copy(uid = 12346)))
        assertEquals(emptyList<ControlAccess.Client>(), rows(saved.copy(firstInstallTime = 1000L)))
        assertEquals(emptyList<ControlAccess.Client>(), rows(null))
    }
}

/** Legacy preferences remain evidence only: alpha cutover never imports them as SDK authority. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class ControlAccessPersistenceTest {
    private lateinit var app: Application
    private lateinit var preferences: SharedPreferences
    private lateinit var grantPreferences: SharedPreferences
    private lateinit var caller: ControlAccess.Caller

    @Before fun installExactCaller() {
        app = RuntimeEnvironment.getApplication()
        val packageName = "app.example.fullaccess"
        val uid = 12345
        val signer = Shadow.newInstanceOf(SigningInfo::class.java).also {
            shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2, 3, 4))))
        }
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            this.packageName = packageName
            firstInstallTime = 1000L
            applicationInfo = ApplicationInfo().apply {
                this.packageName = packageName
                this.uid = uid
                enabled = true
                nonLocalizedLabel = "Current client"
            }
            signingInfo = signer
        })
        shadowOf(app.packageManager).setPackagesForUid(uid, packageName)
        caller = requireNotNull(ControlAccess.caller(app, uid))
        preferences = app.getSharedPreferences("integration_clients", Context.MODE_PRIVATE)
        grantPreferences = app.getSharedPreferences(ControlGrantStore.unitName(caller.installationKey),
            Context.MODE_PRIVATE)
        assertTrue(preferences.edit().clear().commit())
        assertTrue(grantPreferences.edit().clear().commit())
    }

    @Test fun legacyV2ApprovalRevocationAndOutstandingIssueRemainStoredWithoutAuthority() {
        // issued > approved represents an outstanding old offer; legacy pending tickets were
        // process-local. An old token passed to the retired helpers must remain inert as well.
        for ((issued, approved, revokedThrough) in listOf(
            Triple("7", "7", "3"),
            Triple("7", "0", "7"),
            Triple("9", "7", "3"),
            Triple("9", "0", "7"),
        )) {
            val record = JSONObject().put("identity", caller.installationKey)
                .put("version", 2).put("scope", "MANAGE")
                .put("issued", issued).put("approved", approved).put("revoked_through", revokedThrough)
                .toString()
            assertTrue(grantPreferences.edit().putString("record", record).commit())
            // Opaque leftovers are preserved, not interpreted as a restorable pending format.
            assertTrue(preferences.edit()
                .putString(caller.key, """{ "label" : "Saved client", "scope" : "MANAGE" }""")
                .putString("pending", "old-consent-token")
                .putLong("pending_revision", issued.toLong())
                .commit())
            assertLegacyStateIsInertAndUnchanged()
            assertEquals(record, grantPreferences.getString("record", null))
        }
    }

    @Test fun legacyLabelsAndMalformedRecordsAreNeitherImportedNorRewritten() {
        for (value in listOf(
            """{ "label" : "Saved client", "scope" : "MANAGE", "retained" : 7 }""",
            """{"label":"Legacy client","scope":"READ"}""",
            """{"scope":"UNKNOWN"}""",
            """{"scope":"manage"}""",
            """{"scope":null}""",
            "not JSON",
        )) {
            assertTrue(preferences.edit().putString(caller.key, value).commit())
            assertTrue(grantPreferences.edit().putString("record", value).commit())
            assertLegacyStateIsInertAndUnchanged()
            assertEquals(value, preferences.getString(caller.key, null))
            assertEquals(value, grantPreferences.getString("record", null))
        }
    }

    private fun assertLegacyStateIsInertAndUnchanged() {
        val oldClients = preferences.all.toMap()
        val oldGrant = grantPreferences.all.toMap()
        assertNull(ControlAccess.checkedScope(app, caller))
        assertNull(ControlAccess.scope(app, caller))
        assertFalse(ControlAccess.hasGrant(app, caller))
        assertFalse(ControlAccess.deliverIfGranted(app, caller) { fail("Legacy approval authorized delivery") })
        assertNull(ControlAccess.dispatchManagement(app, caller) { fail("Legacy approval authorized an effect") })
        assertNull(ControlAccess.consent(app, caller))
        assertNull(ControlAccess.pendingCaller(app, "old-consent-token"))
        assertFalse(ControlAccess.finish(app, "old-consent-token", ControlAccess.Scope.MANAGE))
        assertFalse(ControlAccess.finish(app, "old-consent-token", null))
        assertFalse(ControlAccess.revoke(app, caller))
        assertFalse(ControlAccess.hasGrant(app, caller))
        assertEquals("Cutover must preserve old client and pending values", oldClients, preferences.all)
        assertEquals("Cutover must preserve old approval and revocation bytes", oldGrant, grantPreferences.all)
    }
}

/** Alpha cutover gates only. SDK issuance and revocation belong to the real Binder fixture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class ControlAccessV2Test {
    private lateinit var app: Application
    private lateinit var caller: ControlAccess.Caller

    @Before fun installCaller() {
        app = RuntimeEnvironment.getApplication()
        val installed = PackageInfo().apply {
            packageName = "app.example.v2client"
            firstInstallTime = 1000L
            applicationInfo = ApplicationInfo().apply {
                packageName = "app.example.v2client"
                uid = 12346
                enabled = true
                nonLocalizedLabel = "V2 client"
            }
            signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also {
                shadowOf(it).setSignatures(arrayOf(Signature(byteArrayOf(1, 2, 3, 4))))
            }
        }
        shadowOf(app.packageManager).installPackage(installed)
        shadowOf(app.packageManager).setPackagesForUid(12346, installed.packageName)
        caller = requireNotNull(ControlAccess.caller(app, 12346))
    }

    @Test fun retiredConsentHelpersCannotIssueOrFinishApproval() {
        assertNull(ControlAccess.consent(app, caller))
        for (token in listOf(null, "", "old-consent-token")) {
            assertNull(ControlAccess.pendingCaller(app, token))
            assertFalse(ControlAccess.finish(app, token, ControlAccess.Scope.MANAGE))
            assertFalse(ControlAccess.finish(app, token, null))
        }
        assertFalse(ControlAccess.hasGrant(app, caller))
        assertNull(ControlAccess.dispatchManagement(app, caller) { fail("Retired consent authorized an effect") })
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun resolvedIdentityAndApprovalPresentationRowCannotDispatch() {
        // An app presentation row carries an opaque revocation key, never executable authority.
        // This does not construct an SDK approval or pretend that consent was granted.
        val row = ControlAccess.Client(
            caller.copy(approvalKey = "opaque-row-key"), "V2 client", ControlAccess.Scope.MANAGE,
            scopeNames = listOf(PluginTool.SETTINGS.wireName, PluginTool.SET_THEME.wireName),
        )
        for (identity in listOf(caller, row.caller)) {
            assertNull(identity.authorization)
            assertNull(ControlAccess.checkedScope(app, identity))
            assertFalse(ControlAccess.hasGrant(app, identity))
            assertNull(ControlAccess.dispatchManagement(app, identity) { fail("Identity authorized an effect") })
            assertFalse(ControlAccess.deliverIfGranted(app, identity) { fail("Identity authorized delivery") })
        }
    }

    @Test fun explicitGateIsRecheckedAtEachDispatchInsteadOfCachingScope() {
        // Exercise the app's explicit gate seam, not a fabricated McpCall or SDK approval.
        var allowed = true
        val events = mutableListOf<String>()
        val admitted = caller.copy(authorization = ControlAuthorization {
            events += "check"
            if (!allowed) throw SecurityException("Authorization retired")
        })
        assertEquals(ControlAccess.Scope.MANAGE, ControlAccess.checkedScope(app, admitted))
        allowed = false
        assertNull(ControlAccess.dispatchManagement(app, admitted) { events += "stale effect" })
        allowed = true
        assertEquals("completed", ControlAccess.dispatchManagement(app, admitted) {
            events += "effect"
            "completed"
        })
        allowed = false
        assertFalse(ControlAccess.deliverIfGranted(app, admitted) { events += "stale delivery" })
        assertEquals(listOf("check", "check", "check", "effect", "check"), events)
    }

    @Test fun authorizationStorageFailureNeverExecutesAnEffectOrDeliversAResult() {
        val failure = SQLiteException("Authorization storage unavailable")
        var checks = 0
        var effects = 0
        val admitted = caller.copy(authorization = ControlAuthorization {
            checks++
            throw failure
        })
        assertNull(ControlAccess.scope(app, admitted))
        assertFalse(ControlAccess.hasGrant(app, admitted))
        assertSame(failure, assertThrows(SQLiteException::class.java) {
            ControlAccess.checkedScope(app, admitted)
        })
        assertSame(failure, assertThrows(SQLiteException::class.java) {
            ControlAccess.dispatchManagement(app, admitted) { effects++ }
        })
        assertSame(failure, assertThrows(SQLiteException::class.java) {
            ControlAccess.deliverIfGranted(app, admitted) { effects++ }
        })
        assertEquals(5, checks)
        assertEquals(0, effects)
    }
}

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

/** Production storage routing/codec with per-file memory/disk boundaries and commit failure. */
class ControlGrantStoreTest {
    private val a = "v2:1000:12345:app.example.a:signer"
    private val b = "v2:1000:12346:app.example.b:signer"

    private class Files {
        val disk = mutableMapOf<String, Map<String, String>>()
        val memory = mutableMapOf<String, MutableMap<String, String>>()
        val writes = mutableMapOf<String, Int>()
        var failedName: String? = null
        fun store() = ControlGrantStore(open = { name ->
            object : ControlGrantStore.UnitStore {
                override fun readRecord(): String? = memory.getOrPut(name) {
                    disk[name]?.toMutableMap() ?: mutableMapOf()
                }["record"]
                override fun commitRecord(value: String): Boolean {
                    val map = memory.getOrPut(name) { disk[name]?.toMutableMap() ?: mutableMapOf() }
                    map["record"] = value // SharedPreferences changes memory even when commit fails.
                    writes[name] = (writes[name] ?: 0) + 1
                    if (name == failedName) return false
                    disk[name] = map.toMap() // Successful commit serializes this WHOLE unit.
                    return true
                }
            }
        }, names = { (disk.keys + memory.keys).toList() })
        fun cold(): Files = Files().also { next -> disk.forEach { (name, map) -> next.disk[name] = map.toMap() } }
    }

    @Test fun failedAllowThenOtherCallerCommitCannotFlushApprovalIntoColdState() {
        val files = Files()
        val store = files.store()
        val ledger = ControlGrantLedger(store::read, store::write)
        val aName = ControlGrantStore.unitName(a)
        val bName = ControlGrantStore.unitName(b)
        assertNotEquals(aName, bName)
        assertEquals(1L, ledger.begin(a, "allow-a"))
        files.failedName = aName
        try {
            ledger.decide(a, "allow-a", 1, true)
            fail("Failed Allow must not acknowledge")
        } catch (_: ControlGrantLedger.Unavailable) { }
        // Verify the fault really dirtied A's memory with a grant, but not A's disk file.
        assertEquals("1", JSONObject(files.memory.getValue(aName).getValue("record")).get("approved"))
        assertEquals("0", JSONObject(files.disk.getValue(aName).getValue("record")).get("approved"))
        ledger.begin(b, "allow-b")
        assertTrue(ledger.decide(b, "allow-b", 1, true))
        assertEquals(2, files.writes[aName])
        val coldStore = files.cold().store()
        val cold = ControlGrantLedger(coldStore::read, coldStore::write)
        assertEquals(ControlGrantLedger.State(1, 0, 0), cold.state(a))
        assertTrue(cold.state(b).granted)
        assertFalse(cold.decide(a, "allow-a", 1, true))
    }

    @Test fun coldRecordsPreserveWatermarkAndNewerGrantIndependently() {
        val files = Files()
        val store = files.store()
        val ledger = ControlGrantLedger(store::read, store::write)
        ledger.begin(a, "one")
        ledger.begin(a, "two")
        ledger.revoke(a, 1)
        assertTrue(ledger.decide(a, "two", 2, true))
        ledger.begin(b, "other")
        ledger.revoke(b, 1)
        val coldStore = files.cold().store()
        val cold = ControlGrantLedger(coldStore::read, coldStore::write)
        assertEquals(ControlGrantLedger.State(2, 2, 1), cold.state(a))
        assertEquals(ControlGrantLedger.State(1, 0, 1), cold.state(b))
        assertEquals(setOf(a, b), coldStore.identities().toSet())
    }

    @Test fun transplantedRecordCannotAuthorizeAnotherInstallation() {
        val files = Files()
        val store = files.store()
        assertTrue(store.write(a, ControlGrantLedger.State(1, 1, 0)))
        files.disk[ControlGrantStore.unitName(b)] = files.disk.getValue(ControlGrantStore.unitName(a))
        val coldStore = files.cold().store()
        val cold = ControlGrantLedger(coldStore::read, coldStore::write)
        try { cold.state(b); fail("Wrong installation") }
        catch (_: ControlGrantLedger.Unavailable) { }
        assertEquals(listOf(a), coldStore.identities())
    }

    @Test fun legacySharedFileIsNeitherListedNorImported() {
        val files = Files()
        files.disk["integration_clients"] = mapOf(a to """{"label":"old","scope":"MANAGE"}""")
        val store = files.store()
        val cold = ControlGrantLedger(store::read, store::write)
        assertEquals(ControlGrantLedger.State(), cold.state(a))
        assertTrue(store.identities().isEmpty())
        cold.revoke(a, 0)
        assertTrue(files.writes.isEmpty())
        assertEquals("""{"label":"old","scope":"MANAGE"}""", files.disk["integration_clients"]?.get(a))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ControlNativeCommandAuthorizationTest {
    @Test fun postedSettingsChecksAtMainDispatchAndReportsRevocationThroughFuture() {
        var allowed = true
        var checks = 0
        val future = ScreenAwakeCapability.updateSettings("installation", "session", "indefinite", "pause") {
            checks++
            if (!allowed) throw SecurityException("Original grant revoked")
        }
        assertEquals(0, checks)
        allowed = false
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, checks)
        assertTrue(assertThrows(ExecutionException::class.java) { future.get() }.cause is SecurityException)
    }

    @Test fun explicitReleaseCanBeDeniedWithoutDisablingOrdinaryCleanup() {
        val denied = ScreenAwakeCapability.release("installation") { error("SDK unavailable") }
        assertFalse(denied.isDone)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(assertThrows(ExecutionException::class.java) { denied.get() }.cause is IllegalStateException)
        val cleanup = ScreenAwakeCapability.release("installation")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(cleanup.get().active)
    }
}
