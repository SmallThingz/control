package dev.aicore.app.phone

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.UserManager
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Actual store reads/writes, Apply sequencing and durable journal acknowledgement.
 * Uses only synthetic private records and framework preferences. No Activity state,
 * provider, listener, HTTP, or full persistPhoneSettings transaction is exercised.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class NamedSetupSettingsHostTest {
    private lateinit var context: Context
    private lateinit var preferences: SharedPreferences
    private lateinit var store: TunnelConfigStore
    private lateinit var journal: CloudflareSetupJournalStore
    private lateinit var prepared: CloudflarePreparedNamedSetup
    private val ownerKey = "synthetic-owner-key-" + "x".repeat(32)
    private val token = "synthetic-connector-token"
    private val origin = "https://settings.example.invalid"
    private val connectorRecord get() = File(deviceStorage(context).noBackupFilesDir, "control-cloudflare")
    private val oauthRecord get() = File(deviceStorage(context).noBackupFilesDir, "control-cloudflare-oauth")
    private val recoveryMarker get() = File(deviceStorage(context).noBackupFilesDir, "control-settings-recovery")
    private val journalDirectory get() = File(context.noBackupFilesDir, "cloudflare-setup")

    @Before fun prepare() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        preferences = deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)
        assertFalse(connectorRecord.exists())
        assertFalse(oauthRecord.exists())
        assertFalse(journalDirectory.exists())
        assertFalse(pendingSettingsImport(context).exists())
        assertFalse(recoveryMarker.exists())
        assertTrue(preferences.edit().clear().commit())
        store = TunnelConfigStore(context)
        val operation = "20000000-0000-0000-0000-000000000002"
        val account = "a".repeat(32)
        val zone = "b".repeat(32)
        val tunnel = "30000000-0000-0000-0000-000000000003"
        val dns = "c".repeat(32)
        val resources = listOf(
            CloudflareSetupResource(operation, account, tunnel, null, null,
                CloudflareSetupResource.Kind.TUNNEL, CloudflareSetupResource.Provenance.ADOPTED),
            CloudflareSetupResource(operation, account, tunnel, zone, dns,
                CloudflareSetupResource.Kind.DNS_RECORD, CloudflareSetupResource.Provenance.ADOPTED),
        )
        val binding = CloudflareNamedBinding(account, tunnel, zone, dns, origin, operation, "d".repeat(64), resources)
        prepared = CloudflarePreparedNamedSetup(binding, CloudflareSecret.of(token))
        journal = CloudflareSetupJournalStore.open(context, UUID.fromString("10000000-0000-0000-0000-000000000001"))
        journal.record(CloudflareSetupEvent.Started(operation, account, zone, "settings.example.invalid"))
        resources.forEach { journal.record(CloudflareSetupEvent.Resource(it)) }
        journal.record(CloudflareSetupEvent.Prepared(binding))
        persistMatching()
    }

    @After fun cleanup() {
        journal.close()
        shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        listOf(connectorRecord, oauthRecord, recoveryMarker, journalDirectory, pendingSettingsImport(context),
            File(connectorRecord.path + ".new"), File(connectorRecord.path + ".bak")).forEach {
            check(!it.exists() || it.deleteRecursively())
        }
        assertTrue(preferences.edit().clear().commit())
    }

    private fun persistMatching() {
        assertTrue(store.saveCloudflare(token))
        store.saveCloudflareOAuth(checkNotNull(CloudflareOAuthConfig.fromFields(origin, ownerKey)))
        assertTrue(preferences.edit().putString("provider", "CLOUDFLARE").putString("cloudflareMode", "NAMED").commit())
    }

    private fun acknowledge(readStore: TunnelConfigStore = store) {
        journal.acknowledgeCommitted(prepared.binding) { readStore.confirmsPreparedNamedSetup(prepared, ownerKey) }
    }

    private fun assertPending() {
        val durable = CloudflareSetupJournalStore.history(context).single()
        assertTrue(durable.pending)
        assertFalse(durable.committed)
    }

    @Test fun unchangedExistingConnectionAcknowledgesWithoutRewritingAndRepeatedApplyIsIdempotent() {
        val connector = connectorRecord.readBytes()
        val oauth = oauthRecord.readBytes()
        repeat(2) {
            assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
            assertTrue(CloudflareSetupJournalStore.history(context).single().committed)
            assertArrayEquals(connector, connectorRecord.readBytes())
            assertArrayEquals(oauth, oauthRecord.readBytes())
        }
    }

    @Test fun successfullyAbsentLegacyModeAcknowledgesWithoutMaterializingAPreference() {
        assertTrue(preferences.edit().remove("cloudflareMode").commit())
        assertTrue(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertTrue(journal.snapshot()!!.committed)
        assertFalse(preferences.contains("cloudflareMode"))
    }

    @Test fun unknownWrongTypeAndQuickModesCannotUsePresentationFallbackAsProof() {
        for (mode in listOf("unknown", "named", "QUICK")) {
            assertTrue(preferences.edit().putString("cloudflareMode", mode).commit())
            assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        }
        assertTrue(preferences.edit().putInt("cloudflareMode", 1).commit())
        assertEquals(CloudflareConnectionMode.NAMED, store.cloudflareMode())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertPending()
    }

    @Test fun providerMustBeExplicitlyStoredCloudflare() {
        for (provider in listOf(null, "CHATGPT", "unknown")) {
            assertTrue(preferences.edit().putString("provider", provider).commit())
            assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        }
        assertTrue(preferences.edit().putInt("provider", 1).commit())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
    }

    @Test fun eachCredentialMismatchLeavesReceiptPending() {
        assertTrue(store.saveCloudflare("different-synthetic-connector"))
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        persistMatching()
        store.saveCloudflareOAuth(checkNotNull(CloudflareOAuthConfig.fromFields("https://other.example.invalid", ownerKey)))
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        persistMatching()
        assertFalse(store.confirmsPreparedNamedSetup(prepared, "z".repeat(40)))
        store.saveCloudflareOAuth(checkNotNull(CloudflareOAuthConfig.fromFields(origin, "z".repeat(40))))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertPending()
    }

    @Test fun missingMalformedAndCoercedCredentialRecordsCannotAcknowledge() {
        val valid = oauthRecord.readBytes()
        assertTrue(oauthRecord.delete())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        oauthRecord.writeText("not a record")
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        for ((field, value) in listOf("schema" to "1", "schema" to 1.5, "ownerKey" to 123, "generation" to "invalid")) {
            oauthRecord.writeText(JSONObject(valid.toString(Charsets.UTF_8)).put(field, value).toString())
            assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        }
        oauthRecord.writeBytes(valid)
        assertTrue(connectorRecord.delete())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        connectorRecord.writeText("invalid token with spaces")
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertPending()
    }

    @Test fun lockedUnavailableAndThrowingPreferenceReadsCannotAcknowledge() {
        val manager = context.getSystemService(UserManager::class.java)
        shadowOf(manager).setUserUnlocked(false)
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        shadowOf(manager).setUserUnlocked(true)
        val unavailable = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = if (name == Context.USER_SERVICE) null else super.getSystemService(name)
        }
        assertFalse(TunnelConfigStore(unavailable).confirmsPreparedNamedSetup(prepared, ownerKey))
        val throwingDevice = object : ContextWrapper(deviceStorage(context)) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = throw IOException("synthetic read failure")
        }
        val throwing = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun createDeviceProtectedStorageContext(): Context = throwingDevice
        }
        val throwingStore = TunnelConfigStore(throwing)
        assertEquals(CloudflareConnectionMode.NAMED, throwingStore.cloudflareMode())
        assertFalse(throwingStore.confirmsPreparedNamedSetup(prepared, ownerKey))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge(throwingStore) }))
        assertPending()
    }

    @Test fun pendingImportOrRecoveryMarkerPreventsJoiningPartiallyAppliedRecords() {
        val pending = pendingSettingsImport(context)
        assertTrue(pending.mkdir())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        File(pending, "rollback").writeText("pending")
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertPending()
        assertTrue(pending.deleteRecursively())
        recoveryMarker.writeText("CLOUDFLARE")
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        assertTrue(recoveryMarker.delete())
        assertTrue(store.confirmsPreparedNamedSetup(prepared, ownerKey))
    }

    @Test fun failedActualCredentialWriteSkipsReadbackAndAcknowledgement() {
        val blocked = File(connectorRecord.path + ".new")
        assertTrue(blocked.mkdir())
        val original = connectorRecord.readBytes()
        var acknowledged = false
        assertFalse(applyPhoneSettingsAndAcknowledge(commit = {
            check(store.saveCloudflare("replacement-synthetic-token"))
        }, acknowledge = { acknowledged = true; acknowledge() }))
        assertFalse(acknowledged)
        assertArrayEquals(original, connectorRecord.readBytes())
        assertPending()
    }

    @Test fun successfulActualCredentialWriteIsReadBeforeAcknowledgement() {
        assertTrue(store.saveCloudflare("previous-synthetic-token"))
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {
            check(store.saveCloudflare(token))
        }, acknowledge = { acknowledge() }))
        assertEquals(token, store.cloudflareTokenForExport())
        assertTrue(journal.snapshot()!!.committed)
    }

    @Test fun failedJournalWriteDoesNotUndoSuccessfulSaveAndCanBeRetried() {
        val blocked = File(journalDirectory, "journal.new")
        assertTrue(blocked.mkdir())
        File(blocked, "keep-directory").writeText("synthetic write failure")
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = { persistMatching() }, acknowledge = { acknowledge() }))
        assertTrue(store.confirmsPreparedNamedSetup(prepared, ownerKey))
        assertPending()
        assertTrue(blocked.deleteRecursively())
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertTrue(journal.snapshot()!!.committed)
    }

    @Test fun ordinarySaveNeedsNoSetupReceipt() {
        var committed = false
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = { committed = true }))
        assertTrue(committed)
        assertFalse(applyPhoneSettingsAndAcknowledge(commit = { throw IOException("synthetic commit failure") }))
        assertPending()
    }
}
