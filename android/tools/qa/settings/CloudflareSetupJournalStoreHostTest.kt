package dev.aicore.app.phone

import android.app.Application
import android.content.Context
import android.os.UserManager
import android.util.AtomicFile
import java.io.File
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.Base64
import java.util.UUID
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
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

/** Actual framework AtomicFile/private files, not an invented persistence implementation.
 * The original thirteen cases use synthetic commit attestations. The full-ledger resume
 * case additionally uses intercepted synthetic GETs and the actual settings transaction
 * and credential readback. No live account, provider, Activity, or listener is initialized.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [StoppedPhoneBridge::class])
@LooperMode(LooperMode.Mode.PAUSED)
class CloudflareSetupJournalStoreHostTest {
    private lateinit var context: Context
    private lateinit var directory: File
    private val owner = UUID.fromString("10000000-0000-0000-0000-000000000001")
    private val operation = "20000000-0000-0000-0000-000000000002"
    private val account = "a".repeat(32)
    private val zone = "b".repeat(32)
    private val tunnel = "30000000-0000-0000-0000-000000000003"
    private val dns = "c".repeat(32)
    private val hostname = "journal.example.invalid"
    private val fingerprint = "d".repeat(64)
    private val record get() = File(directory, "journal")

    @Before fun prepare() {
        context = RuntimeEnvironment.getApplication()
        directory = File(context.noBackupFilesDir, "cloudflare-setup")
        check(!directory.exists() || directory.deleteRecursively())
    }

    @After fun cleanup() { check(!directory.exists() || directory.deleteRecursively()) }

    private fun started(id: String = operation) = CloudflareSetupEvent.Started(id, account, zone, hostname)
    private fun intent(step: CloudflareSetupEvent.Step, id: String = operation) = CloudflareSetupEvent.BeforeMutation(
        id, step, account, if (step == CloudflareSetupEvent.Step.CREATE_TUNNEL) null else tunnel, zone)
    private fun resource(kind: CloudflareSetupResource.Kind, id: String = operation,
        provenance: CloudflareSetupResource.Provenance = CloudflareSetupResource.Provenance.CREATED) =
        CloudflareSetupResource(id, account, tunnel, if (kind == CloudflareSetupResource.Kind.TUNNEL) null else zone,
            if (kind == CloudflareSetupResource.Kind.TUNNEL) null else dns, kind, provenance)

    private fun prepareCreated(store: CloudflareSetupJournalStore, id: String = operation): CloudflareNamedBinding {
        store.record(started(id))
        store.record(intent(CloudflareSetupEvent.Step.CREATE_TUNNEL, id))
        val tunnelResource = resource(CloudflareSetupResource.Kind.TUNNEL, id)
        store.record(CloudflareSetupEvent.Resource(tunnelResource))
        store.record(intent(CloudflareSetupEvent.Step.CONFIGURE_TUNNEL, id))
        store.record(intent(CloudflareSetupEvent.Step.CREATE_DNS, id))
        val dnsResource = resource(CloudflareSetupResource.Kind.DNS_RECORD, id)
        store.record(CloudflareSetupEvent.Resource(dnsResource))
        val binding = CloudflareNamedBinding(account, tunnel, zone, dns, "https://$hostname", id,
            fingerprint, listOf(tunnelResource, dnsResource))
        store.record(CloudflareSetupEvent.Prepared(binding))
        return binding
    }

    @Test fun preparedReopensWithExactReceiptsButIsNotALocalCommit() {
        val store = CloudflareSetupJournalStore.open(context, owner)
        assertNull(store.snapshot())
        val binding = prepareCreated(store)
        val snapshot = CloudflareSetupJournalStore.open(context, owner).snapshot()!!
        assertEquals(binding, snapshot.prepared)
        assertEquals(binding.resources, snapshot.resources)
        assertEquals(3, snapshot.mutationIntents.size)
        assertFalse(snapshot.committed)
        assertEquals(listOf(snapshot), CloudflareSetupJournalStore.pending(context))
        assertNotNull(CloudflareSetupJournalStore.open(context, UUID.randomUUID()))
        assertEquals(listOf(snapshot), CloudflareSetupJournalStore.pending(context))
        // The wire format stores only the named hostname, never an entire URL/binding object.
        val bytes = AtomicFile(record).openRead().use { it.readBytes() }
        val wire = bytes.toString(Charsets.ISO_8859_1)
        assertTrue(wire.contains(hostname))
        assertFalse(wire.contains("https://"))
        assertFalse(wire.contains("publicOrigin"))
        assertTrue(record.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator))
    }

    @Test fun acknowledgmentRequiresCredentialAttestationAndExactPreparedMetadata() {
        val store = CloudflareSetupJournalStore.open(context, owner)
        val binding = prepareCreated(store)
        val before = record.readBytes()
        assertThrows(java.io.IOException::class.java) { store.acknowledgeCommitted(binding) { false } }
        for (wrong in listOf(binding.copy(setupEpoch = UUID.randomUUID().toString()),
            binding.copy(configurationFingerprint = "e".repeat(64)), binding.copy(dnsRecordId = "f".repeat(32)),
            binding.copy(resources = binding.resources.map { it.copy(provenance = CloudflareSetupResource.Provenance.ADOPTED) }))) {
            assertThrows(IllegalStateException::class.java) { store.acknowledgeCommitted(wrong) { true } }
        }
        assertArrayEquals(before, record.readBytes())
        store.acknowledgeCommitted(binding) { true }
        assertTrue(CloudflareSetupJournalStore.open(context, owner).snapshot()!!.committed)
        assertTrue(CloudflareSetupJournalStore.pending(context).isEmpty())
        store.acknowledgeCommitted(binding) { true } // Exact acknowledgment is idempotent.
        assertNotNull(CloudflareSetupJournalStore.open(context, UUID.randomUUID()))
    }

    @Test fun failedOrCancelledMutationRetainsIntentReturnedIdAndUncertainty() {
        val store = CloudflareSetupJournalStore.open(context, owner)
        store.record(started())
        store.record(intent(CloudflareSetupEvent.Step.CREATE_TUNNEL))
        assertThrows(IllegalStateException::class.java) { store.abandonUnmutated() }
        store.record(CloudflareSetupEvent.Resource(resource(CloudflareSetupResource.Kind.TUNNEL)))
        store.record(intent(CloudflareSetupEvent.Step.CONFIGURE_TUNNEL))
        store.record(CloudflareSetupEvent.MutationUncertain(operation, CloudflareSetupEvent.Step.CONFIGURE_TUNNEL))
        val pending = CloudflareSetupJournalStore.pending(context).single()
        assertNull(pending.prepared)
        assertFalse(pending.committed)
        assertEquals(listOf(tunnel), pending.resources.map { it.tunnelId })
        assertEquals(listOf(CloudflareSetupEvent.Step.CONFIGURE_TUNNEL), pending.uncertainSteps)
        val before = record.readBytes()
        assertThrows(IllegalStateException::class.java) { store.record(intent(CloudflareSetupEvent.Step.CREATE_DNS)) }
        assertArrayEquals(before, record.readBytes())
    }

    @Test fun recoveryCommitResolvesExactPreparedAncestorWithoutChangingOldProvenance() {
        val original = CloudflareSetupJournalStore.open(context, owner)
        val oldBinding = prepareCreated(original)
        val recoveryOwner = UUID.randomUUID()
        val recoveryOperation = UUID.randomUUID().toString()
        val recovery = CloudflareSetupJournalStore.open(context, recoveryOwner, UUID.fromString(operation))
        recovery.record(started(recoveryOperation))
        val adopted = oldBinding.resources.map { it.copy(operationId = recoveryOperation,
            provenance = CloudflareSetupResource.Provenance.ADOPTED) }
        adopted.forEach { recovery.record(CloudflareSetupEvent.Resource(it)) }
        val binding = oldBinding.copy(setupEpoch = recoveryOperation, resources = adopted)
        assertThrows(IllegalStateException::class.java) {
            recovery.record(CloudflareSetupEvent.Prepared(binding.copy(configurationFingerprint = "e".repeat(64))))
        }
        recovery.record(CloudflareSetupEvent.Prepared(binding))
        recovery.acknowledgeCommitted(binding) { true }
        val history = CloudflareSetupJournalStore.history(context)
        assertEquals(2, history.size)
        assertEquals(oldBinding, history.first().prepared)
        assertFalse(history.first().committed)
        assertFalse(history.first().pending)
        assertEquals(UUID.fromString(recoveryOperation), history.first().resolvedBy)
        assertTrue(history.last().committed)
        assertTrue(CloudflareSetupJournalStore.pending(context).isEmpty())
        assertThrows(IllegalStateException::class.java) { original.record(CloudflareSetupEvent.Prepared(oldBinding)) }
        assertThrows(IllegalStateException::class.java) { CloudflareSetupJournalStore.pruneResolved(context, setOf(owner)) }
        CloudflareSetupJournalStore.pruneResolved(context, setOf(owner, recoveryOwner))
        assertTrue(CloudflareSetupJournalStore.history(context).isEmpty())
    }

    @Test fun startedOnlyFailureCanBeAbandonedWithoutCommitAndOldOwnerStaysRevoked() {
        val old = CloudflareSetupJournalStore.open(context, owner)
        old.record(started()) // DNS conflict or cancellation before any mutation intent.
        old.abandonUnmutated()
        old.abandonUnmutated()
        val abandoned = old.snapshot()!!
        val reopened = CloudflareSetupJournalStore.open(context, owner)
        assertTrue(abandoned.abandoned)
        assertFalse(abandoned.committed)
        assertFalse(abandoned.pending)
        assertEquals(listOf(started()), abandoned.events)
        var remoteMutations = 0
        assertThrows(IllegalStateException::class.java) {
            old.record(intent(CloudflareSetupEvent.Step.CREATE_TUNNEL)); remoteMutations++
        }
        assertThrows(IllegalStateException::class.java) {
            CloudflareSetupJournalStore.open(context, owner).record(started(UUID.randomUUID().toString()))
        }
        assertEquals(0, remoteMutations)
        val fresh = CloudflareSetupJournalStore.open(context, UUID.randomUUID())
        fresh.record(started(UUID.randomUUID().toString()))
        assertEquals(abandoned, CloudflareSetupJournalStore.history(context).first())
        assertEquals(2, CloudflareSetupJournalStore.history(context).size)
        CloudflareSetupJournalStore.pruneResolved(context, setOf(owner))
        for (retired in listOf(old, reopened)) {
            assertThrows(IllegalStateException::class.java) { retired.record(started(UUID.randomUUID().toString())) }
        }
    }

    @Test fun closeRevokesUnstartedOwnerWithoutCreatingAPendingOperation() {
        val store = CloudflareSetupJournalStore.open(context, owner)
        store.close()
        assertThrows(IllegalStateException::class.java) { store.record(started()) }
        assertTrue(CloudflareSetupJournalStore.history(context).isEmpty())
        assertNotNull(CloudflareSetupJournalStore.open(context, UUID.randomUUID()))
    }

    @Test fun independentNewOwnerAndRecoveryCommitNeverEraseUnknownRemoteEffects() {
        val old = CloudflareSetupJournalStore.open(context, owner)
        old.record(started())
        old.record(intent(CloudflareSetupEvent.Step.CREATE_TUNNEL))
        old.record(CloudflareSetupEvent.Resource(resource(CloudflareSetupResource.Kind.TUNNEL)))
        old.record(intent(CloudflareSetupEvent.Step.CONFIGURE_TUNNEL))
        old.record(CloudflareSetupEvent.MutationUncertain(operation, CloudflareSetupEvent.Step.CONFIGURE_TUNNEL))
        val before = old.snapshot()!!
        assertThrows(IllegalStateException::class.java) { old.abandonUnmutated() }
        val fresh = CloudflareSetupJournalStore.open(context, UUID.randomUUID())
        fresh.record(started(UUID.randomUUID().toString()).copy(hostname = "new.example.invalid"))
        assertEquals(before, old.snapshot())
        val recovery = CloudflareSetupJournalStore.open(context, UUID.randomUUID(), UUID.fromString(operation))
        val id = UUID.randomUUID().toString()
        recovery.record(started(id))
        val resources = CloudflareSetupResource.Kind.entries.map { resource(it, id, CloudflareSetupResource.Provenance.ADOPTED) }
        resources.forEach { recovery.record(CloudflareSetupEvent.Resource(it)) }
        val binding = CloudflareNamedBinding(account, tunnel, zone, dns, "https://$hostname", id, fingerprint, resources)
        recovery.record(CloudflareSetupEvent.Prepared(binding))
        recovery.acknowledgeCommitted(binding) { true }
        assertEquals(before, old.snapshot())
        assertTrue(old.snapshot()!!.pending)
        assertThrows(IllegalStateException::class.java) { CloudflareSetupJournalStore.pruneResolved(context, setOf(owner)) }
        assertNotNull(CloudflareSetupJournalStore.open(context, UUID.randomUUID()))
    }

    @Test fun recoveryCannotChangeSelectionAdoptAnotherTunnelOrCreateMissingDns() {
        val original = CloudflareSetupJournalStore.open(context, owner)
        prepareCreated(original)
        val recovery = CloudflareSetupJournalStore.open(context, UUID.randomUUID(), UUID.fromString(operation))
        val id = UUID.randomUUID().toString()
        val before = record.readBytes()
        assertThrows(IllegalStateException::class.java) { recovery.record(started(id).copy(hostname = "other.example.invalid")) }
        assertArrayEquals(before, record.readBytes())
        recovery.record(started(id))
        val adopted = resource(CloudflareSetupResource.Kind.TUNNEL, id, CloudflareSetupResource.Provenance.ADOPTED)
        assertThrows(IllegalStateException::class.java) {
            recovery.record(CloudflareSetupEvent.Resource(adopted.copy(tunnelId = UUID.randomUUID().toString())))
        }
        recovery.record(CloudflareSetupEvent.Resource(adopted))
        var remoteMutations = 0
        for (step in CloudflareSetupEvent.Step.entries) {
            assertThrows(IllegalStateException::class.java) {
                recovery.record(intent(step, id))
                remoteMutations++
            }
        }
        assertEquals(0, remoteMutations)
        assertEquals(2, recovery.snapshot()!!.events.size)
    }

    @Test fun interleavedOwnersAppendWithoutOverwritingEachOtherAndCannotChangeOperation() {
        val first = CloudflareSetupJournalStore.open(context, owner)
        val stale = CloudflareSetupJournalStore.open(context, UUID.randomUUID())
        first.record(started())
        val second = started(UUID.randomUUID().toString())
        stale.record(second)
        val reopened = CloudflareSetupJournalStore.open(context, owner)
        reopened.record(intent(CloudflareSetupEvent.Step.CREATE_TUNNEL))
        assertEquals(2, first.snapshot()!!.events.size)
        assertEquals(listOf(second), stale.snapshot()!!.events)
        assertEquals(2, CloudflareSetupJournalStore.history(context).size)
        assertThrows(IllegalStateException::class.java) { first.record(started(UUID.randomUUID().toString())) }
    }

    @Test fun actualAtomicReplacementFailureStopsBeforeRemoteWorkAndKeepsLastReceipt() {
        val store = CloudflareSetupJournalStore.open(context, owner)
        store.record(started())
        val before = record.readBytes()
        // Actual AtomicFile staging path cannot be opened as a file. No mock persistence.
        val obstruction = File(record.path + ".new").apply { check(mkdir()) }
        File(obstruction, "occupied").writeText("synthetic obstruction")
        var remoteMutations = 0
        try {
            assertThrows(java.io.IOException::class.java) {
                store.record(intent(CloudflareSetupEvent.Step.CREATE_TUNNEL))
                remoteMutations++
            }
        } finally { check(obstruction.deleteRecursively()) }
        assertEquals(0, remoteMutations)
        assertArrayEquals(before, record.readBytes())
        assertEquals(listOf(started()), CloudflareSetupJournalStore.open(context, owner).snapshot()!!.events)
    }

    @Test fun actualAtomicBackupRecoveryAndCorruptionFailClosed() {
        val store = CloudflareSetupJournalStore.open(context, owner)
        store.record(started())
        val before = record.readBytes()
        Files.move(record.toPath(), File(record.path + ".bak").toPath())
        record.writeText("interrupted replacement")
        assertEquals(started(), store.snapshot()!!.started)
        assertArrayEquals(before, record.readBytes())
        val corrupt = before.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        record.writeBytes(corrupt)
        assertThrows(IllegalStateException::class.java) { CloudflareSetupJournalStore.open(context, owner) }
        assertArrayEquals(corrupt, record.readBytes())
        record.writeBytes(ByteArray(64 * 1024 + 1))
        assertThrows(IllegalArgumentException::class.java) { CloudflareSetupJournalStore.history(context) }
        assertEquals(64 * 1024 + 1L, record.length())
    }

    @Test fun orphanWriteAndLedgerCapacityNeverEraseUnreconciledEvidence() {
        check(directory.mkdirs())
        val orphan = File(record.path + ".new").apply { writeText("partial first write") }
        assertThrows(IllegalStateException::class.java) { CloudflareSetupJournalStore.open(context, owner) }
        assertEquals("partial first write", orphan.readText())
        check(orphan.delete())
        repeat(8) {
            val store = CloudflareSetupJournalStore.open(context, UUID.randomUUID())
            val binding = prepareCreated(store, UUID.randomUUID().toString())
            store.acknowledgeCommitted(binding) { true }
        }
        val before = record.readBytes()
        assertThrows(CloudflareSetupJournalCapacityException::class.java) { CloudflareSetupJournalStore.open(context, UUID.randomUUID()) }
        assertArrayEquals(before, record.readBytes())
        val history = CloudflareSetupJournalStore.history(context)
        assertEquals(8, history.size)
        CloudflareSetupJournalStore.pruneResolved(context, setOf(history.first().owner))
        assertEquals(history.drop(1), CloudflareSetupJournalStore.history(context))
        assertNotNull(CloudflareSetupJournalStore.open(context, UUID.randomUUID()))
        CloudflareSetupJournalStore.pruneResolved(context, history.drop(1).map { it.owner }.toSet())
        assertTrue(CloudflareSetupJournalStore.history(context).isEmpty())
    }

    @Test fun lazyControllerReopensDurablePreparedOwnerAndCommitsOnlyAfterApply() {
        shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        val receipts = (1..8).map { index ->
            if (index == 8) PhoneCloudflareSetupTest.preparedReceipt(index)
            else PhoneCloudflareSetupTest.preparedReceipt(index, "0".repeat(64))
        }
        receipts.forEach { receipt ->
            CloudflareSetupJournalStore.open(context, receipt.owner).use { store ->
                receipt.events.forEach(store::record)
                assertEquals(receipt, store.snapshot()) // Store validates real intent/provenance ordering.
            }
        }
        val journals = PhoneCloudflareSetup.durableJournals(context)
        val original = journals.history()
        val selected = receipts.last()
        val before = record.readBytes()
        assertEquals(8, original.size)
        val privateRecords = listOf("control-cloudflare", "control-cloudflare-oauth", "control-native-controller").map {
            File(deviceStorage(context).noBackupFilesDir, it)
        }
        val preferences = deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)
        try {
            PhoneCloudflareSetupTest.Fixture(journalsOverride = journals).use { f ->
                f.choices(); f.existing(); f.inspect()
                assertEquals(original, journals.history()); assertArrayEquals(before, record.readBytes())
                f.setup.back(); f.inspect()
                assertEquals(original, journals.history()); assertArrayEquals(before, record.readBytes())
                assertTrue(f.requests.none { it.second.endsWith("/token") })
                assertTrue(privateRecords.none { it.exists() }); assertTrue(preferences.all.isEmpty())
                f.setup.confirm(); f.worker.runNext(); f.until { f.host.delivered == 1 }
                val prepared = checkNotNull(f.host.result)
                val resumed = f.host.resultJournal as CloudflareSetupJournalStore
                assertEquals(selected, resumed.snapshot())
                assertEquals(selected.prepared, prepared.binding) // Same epoch, IDs and mixed provenance.
                assertEquals(original, journals.history()); assertArrayEquals(before, record.readBytes())
                assertEquals(8, journals.history().sumOf { it.events.filterIsInstance<CloudflareSetupEvent.Started>().size })
                assertTrue(f.requests.all { it.first == "GET" })
                val fallback = prepared.fallbackForDraft(null, null)
                val oauth = checkNotNull(CloudflareOAuthConfig.fromFields(prepared.binding.publicOrigin, fallback.ownerKey))
                val committed = TunnelConfigStore(context)
                assertThrows(java.io.IOException::class.java) {
                    resumed.acknowledgeCommitted(prepared.binding) { committed.confirmsPreparedNamedSetup(prepared, oauth.ownerKey, fallback.clientBearer) }
                }
                assertArrayEquals(before, record.readBytes())
                persistPhoneSettings(context, theme = null, provider = TunnelProvider.CLOUDFLARE,
                    chatGpt = null, cloudflare = prepared.connectorToken.value(), integrations = emptyMap(),
                    clientTokenRotation = ClientTokenRotation(fallback.clientBearer, null), cloudflareOAuth = oauth, cloudflareMode = CloudflareConnectionMode.NAMED)
                assertTrue(committed.confirmsPreparedNamedSetup(prepared, oauth.ownerKey, fallback.clientBearer))
                assertEquals(selected, resumed.snapshot())
                resumed.acknowledgeCommitted(prepared.binding) { committed.confirmsPreparedNamedSetup(prepared, oauth.ownerKey, fallback.clientBearer) }
                assertEquals(selected.copy(committed = true), resumed.snapshot())
                assertEquals(8, journals.history().size)
                resumed.close()
            }
        } finally {
            privateRecords.forEach { AtomicFile(it).delete() }
            check(preferences.edit().clear().commit())
            check(!pendingSettingsImport(context).exists() || pendingSettingsImport(context).deleteRecursively())
        }
    }

    @Test fun fullPendingLedgerResumesOriginalReceiptAndCommitsWithoutNewSlot() {
        shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        val service = "http://127.0.0.1:18888"
        val route = JSONObject().put("ingress", JSONArray()
            .put(JSONObject().put("hostname", hostname).put("service", service)
                .put("originRequest", JSONObject().put("httpHostHeader", "127.0.0.1:18888")))
            .put(JSONObject().put("service", "http_status:404")))
        val exactFingerprint = CloudflareTunnelConfiguration(route.toString()).fingerprint()
        val retiredOwners = ArrayList<CloudflareSetupJournalStore>()
        repeat(8) { index ->
            val id = UUID.randomUUID().toString()
            val store = CloudflareSetupJournalStore.open(context, if (index == 0) owner else UUID.randomUUID())
            store.record(started(id))
            val resources = CloudflareSetupResource.Kind.entries.map {
                resource(it, id, CloudflareSetupResource.Provenance.ADOPTED)
            }
            resources.forEach { store.record(CloudflareSetupEvent.Resource(it)) }
            store.record(CloudflareSetupEvent.Prepared(CloudflareNamedBinding(account, tunnel, zone, dns,
                "https://$hostname", id, exactFingerprint, resources)))
            store.close()
            retiredOwners += store
        }
        val journals = PhoneCloudflareSetup.durableJournals(context)
        val pending = journals.history()
        assertEquals(8, pending.size)
        assertTrue(pending.all { it.pending && it.prepared != null })
        val selected = pending.single { it.owner == owner }
        val binding = checkNotNull(selected.prepared)
        val before = record.readBytes()
        assertEquals(0, CloudflareSetupJournalStore.pruneResolvedHistory(context))
        assertThrows(CloudflareSetupJournalCapacityException::class.java) { journals.open(null) }
        val resumedJournal = journals.open(selected) as CloudflareSetupJournalStore
        assertEquals(selected, resumedJournal.snapshot())
        assertThrows(IllegalStateException::class.java) {
            retiredOwners.first().record(CloudflareSetupEvent.Prepared(binding))
        }
        assertArrayEquals(before, record.readBytes())

        fun envelope(value: Any) = JSONObject().put("success", true).put("result", value)
        val zoneResponse = JSONObject().put("id", zone).put("name", "example.invalid").put("status", "active")
            .put("account", JSONObject().put("id", account).put("name", "Synthetic account"))
        val token = "synthetic-current-connector-token"
        val answers = ArrayDeque(listOf(envelope(zoneResponse), envelope(zoneResponse),
            envelope(JSONArray().put(JSONObject().put("id", tunnel).put("name", "original-name")
                .put("config_src", "cloudflare").put("account_tag", account).put("deleted_at", JSONObject.NULL))),
            envelope(JSONArray()),
            envelope(JSONObject().put("account_id", account).put("tunnel_id", tunnel).put("config", route)),
            envelope(JSONArray().put(JSONObject().put("id", dns).put("zone_id", zone).put("name", hostname)
                .put("type", "CNAME").put("content", "$tunnel.cfargotunnel.com").put("proxied", true))),
            envelope(JSONArray()), envelope(token)))
        val paths = ArrayList<String>()
        val http = CloudflareManagementHttp(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Resume must remain read-only", "GET", request.method)
            assertTrue("Unexpected extra request", answers.isNotEmpty())
            if (paths.size == 2) assertEquals("false", request.url.queryParameter("is_deleted"))
            if (paths.size == 5) assertEquals(hostname, request.url.queryParameter("name"))
            paths += request.url.encodedPath
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("synthetic")
                .body(answers.removeFirst().toString().toResponseBody()).build()
        }.build())
        val certificate = JSONObject().put("accountID", account).put("zoneID", zone)
            .put("apiToken", "synthetic-management-token")
        val pem = ("-----BEGIN ARGO TUNNEL TOKEN-----\n" + Base64.getEncoder()
            .encodeToString(certificate.toString().toByteArray(Charsets.UTF_8)).chunked(64).joinToString("\n") +
            "\n-----END ARGO TUNNEL TOKEN-----\n").toByteArray(Charsets.US_ASCII)
        val privateRecords = listOf("control-cloudflare", "control-cloudflare-oauth", "control-native-controller").map {
            File(deviceStorage(context).noBackupFilesDir, it)
        }
        val preferences = deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)
        assertTrue("Fresh host must have no connector credentials", privateRecords.none { it.exists() })
        assertTrue(preferences.all.isEmpty())
        assertFalse(pendingSettingsImport(context).exists())
        try {
            CloudflareCertificateSession.parse(pem).use { session ->
                val setup = CloudflareNamedSetup(CloudflareManagementClient(session, http), service)
                val result = setup.resumePrepared(binding, CloudflareRequestScope())
                assertTrue("Exact pending receipt must resume", result is CloudflareNamedSetupResult.Ready)
                val prepared = (result as CloudflareNamedSetupResult.Ready).value
                assertSame("Resume must preserve original epoch and provenance", binding, prepared.binding)
                assertTrue("Current synthetic token must be returned", prepared.connectorToken.value() == token)
                assertTrue(answers.isEmpty())
                assertEquals(listOf("/client/v4/zones/$zone", "/client/v4/zones/$zone",
                    "/client/v4/accounts/$account/cfd_tunnel", "/client/v4/accounts/$account/cfd_tunnel",
                    "/client/v4/accounts/$account/cfd_tunnel/$tunnel/configurations",
                    "/client/v4/zones/$zone/dns_records", "/client/v4/zones/$zone/dns_records",
                    "/client/v4/accounts/$account/cfd_tunnel/$tunnel/token"), paths)
                assertEquals(pending, journals.history())
                assertArrayEquals(before, record.readBytes())
                val fallback = prepared.fallbackForDraft(null, null)
                val oauth = checkNotNull(CloudflareOAuthConfig.fromFields(prepared.binding.publicOrigin, fallback.ownerKey))
                val committed = TunnelConfigStore(context)
                assertFalse(committed.confirmsPreparedNamedSetup(prepared, oauth.ownerKey, fallback.clientBearer))
                assertThrows(java.io.IOException::class.java) {
                    resumedJournal.acknowledgeCommitted(binding) {
                        committed.confirmsPreparedNamedSetup(prepared, oauth.ownerKey, fallback.clientBearer)
                    }
                }
                assertArrayEquals(before, record.readBytes())
                // Real transaction; fresh Application never initializes a listener or tunnel bearer.
                persistPhoneSettings(context, theme = null, provider = TunnelProvider.CLOUDFLARE,
                    chatGpt = null, cloudflare = prepared.connectorToken.value(), integrations = emptyMap(),
                    clientTokenRotation = ClientTokenRotation(fallback.clientBearer, null), cloudflareOAuth = oauth, cloudflareMode = CloudflareConnectionMode.NAMED)
                assertTrue(committed.confirmsPreparedNamedSetup(prepared, oauth.ownerKey, fallback.clientBearer))
                assertEquals(selected, resumedJournal.snapshot()) // Persistence alone is not acknowledgment.
                resumedJournal.acknowledgeCommitted(binding) {
                    committed.confirmsPreparedNamedSetup(prepared, oauth.ownerKey, fallback.clientBearer)
                }
                assertEquals(selected.copy(committed = true), resumedJournal.snapshot())
                assertEquals(pending.filter { it.owner != owner }, CloudflareSetupJournalStore.pending(context))
                assertEquals(1, CloudflareSetupJournalStore.pruneResolvedHistory(context))
                assertEquals(pending.filter { it.owner != owner }, journals.history())
                val fresh = journals.open(null) as CloudflareSetupJournalStore
                try { fresh.record(started(UUID.randomUUID().toString())) } finally { fresh.close() }
                assertEquals(8, journals.history().size)
                assertEquals(pending.filter { it.owner != owner }, journals.history().filter { it.prepared != null })
            }
        } finally {
            pem.fill(0)
            resumedJournal.close()
            privateRecords.forEach { AtomicFile(it).delete() }
            check(preferences.edit().clear().commit())
            check(!pendingSettingsImport(context).exists() || pendingSettingsImport(context).deleteRecursively())
        }
    }

    @Test fun preOpenPruneRecoversCapacityWithoutBreakingPendingAncestry() {
        val original = CloudflareSetupJournalStore.open(context, owner)
        val binding = prepareCreated(original)
        val recovery = CloudflareSetupJournalStore.open(context, UUID.randomUUID(), UUID.fromString(operation))
        val id = UUID.randomUUID().toString()
        recovery.record(started(id))
        val resources = binding.resources.map { it.copy(operationId = id, provenance = CloudflareSetupResource.Provenance.ADOPTED) }
        resources.forEach { recovery.record(CloudflareSetupEvent.Resource(it)) }
        val adopted = binding.copy(setupEpoch = id, resources = resources)
        recovery.record(CloudflareSetupEvent.Prepared(adopted))
        // A second unresolved recovery points to the original before the first finishes.
        val pending = CloudflareSetupJournalStore.open(context, UUID.randomUUID(), UUID.fromString(operation))
        pending.record(started(UUID.randomUUID().toString()))
        recovery.acknowledgeCommitted(adopted) { true }
        repeat(5) {
            val independent = CloudflareSetupJournalStore.open(context, UUID.randomUUID())
            val prepared = prepareCreated(independent, UUID.randomUUID().toString())
            independent.acknowledgeCommitted(prepared) { true }
        }
        val protected = CloudflareSetupJournalStore.history(context).take(3)
        assertEquals(8, CloudflareSetupJournalStore.history(context).size)
        assertThrows(CloudflareSetupJournalCapacityException::class.java) { CloudflareSetupJournalStore.open(context, UUID.randomUUID()) }
        assertEquals(5, CloudflareSetupJournalStore.pruneResolvedHistory(context))
        assertEquals(protected, CloudflareSetupJournalStore.history(context))
        assertEquals(0, CloudflareSetupJournalStore.pruneResolvedHistory(context))
        assertNotNull(CloudflareSetupJournalStore.open(context, UUID.randomUUID()))
        pending.abandonUnmutated()
        assertEquals(3, CloudflareSetupJournalStore.pruneResolvedHistory(context))
        assertTrue(CloudflareSetupJournalStore.history(context).isEmpty())
    }
}
