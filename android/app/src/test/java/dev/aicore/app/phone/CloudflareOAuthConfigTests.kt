package dev.aicore.app.phone

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CloudflareOAuthConfigTest {
    private val key = "a".repeat(64)
    private val first = "00000000-0000-4000-8000-000000000001"
    private val next = "00000000-0000-4000-8000-000000000002"
    private fun config(origin: String = "https://control.example.com", owner: String = key) =
        requireNotNull(CloudflareOAuthConfig.fromFields(origin, owner))

    @Test fun publicConnectionUsesTheExactAppliedOriginAndCallback() {
        assertEquals("https://control.example.com/mcp", config().serverUrl)
        assertEquals("https://control.example.com:8443/mcp", config("https://control.example.com:8443").serverUrl)
        assertEquals("remote-control", CloudflareOAuthConfig.SCOPE)
        assertEquals("https://chatgpt.com/connector_platform_oauth_redirect", CloudflareOAuthConfig.REDIRECT_URI)
    }

    @Test fun rejectsOriginsThatCouldRedirectCredentialsOrChangeTheResource() {
        for (origin in listOf("http://control.example.com", "https://control.example.com/", "https://control.example.com/mcp",
            "https://user:secret@control.example.com", "https://control.example.com?x=1", "https://control.example.com#x",
            "https://control.example.com:0", "https://control.example.com:65536", "https://", "https://control.example.com\n",
            "https://control.example.com/%2f", "https://control.example.com\\other")) {
            assertFalse(origin, CloudflareOAuthConfig.validOrigin(origin))
        }
    }

    @Test fun ownerKeyMustBeIndependentPrintableBoundedMaterial() {
        assertTrue(CloudflareOAuthConfig.validOwnerKey("a".repeat(32)))
        assertTrue(CloudflareOAuthConfig.validOwnerKey("a".repeat(256)))
        for (value in listOf("a".repeat(31), "a".repeat(257), "a".repeat(32) + "\n",
            "a".repeat(32) + " ", "a".repeat(32) + "é")) assertFalse(CloudflareOAuthConfig.validOwnerKey(value))
        assertFalse(config().toString().contains(key))
        assertFalse(StoredCloudflareOAuth(config(), first).toString().contains(key))
    }

    @Test fun unchangedApplyKeepsTheLiveDurableTokenGeneration() {
        val saved = StoredCloudflareOAuth(config(), first)
        val unchanged = StoredCloudflareOAuth.forCommit(config(), saved, imported = false) { error("must not rotate") }
        assertEquals(first, unchanged.generation)
        assertEquals("control-4c6d9f34055f88a0f6201bb2921f5148410c9b88aa77b4eb54080bafe2eb9edf", saved.fallbackClientId)
        assertEquals(saved.fallbackClientId, unchanged.fallbackClientId)
    }

    @Test fun ownerAndOriginChangesNeverReuseAnOldTokenState() {
        val saved = StoredCloudflareOAuth(config(), first)
        assertEquals(next, StoredCloudflareOAuth.forCommit(config(owner = "b".repeat(64)), saved, false) { next }.generation)
        assertEquals(next, StoredCloudflareOAuth.forCommit(config(origin = "https://other.example.com"), saved, false) { next }.generation)
        assertEquals(first, saved.generation)
        assertNotEquals(saved.fallbackClientId, StoredCloudflareOAuth(config(), next).fallbackClientId)
    }

    @Test fun importingEvenAnIdenticalOwnerCannotRestoreOldRefreshCredentials() {
        val saved = StoredCloudflareOAuth(config(), first)
        assertEquals(next, StoredCloudflareOAuth.forCommit(config(), saved, imported = true) { next }.generation)
    }

    @Test fun removingSavedConfigurationPreventsIdenticalReconfigurationFromReusingGrants() {
        val retained = StoredCloudflareOAuth(config(), first)
        val afterRemoval = StoredCloudflareOAuth.forCommit(config(), previous = null, imported = false) { next }
        assertNotEquals(retained.generation, afterRemoval.generation)
        assertEquals(next, afterRemoval.generation)
    }

    @Test fun rejectsStatePathTraversal() {
        for (generation in listOf("../oauth", "/tmp/oauth", "", "$first/../other")) {
            assertThrows(IllegalArgumentException::class.java) { StoredCloudflareOAuth(config(), generation) }
        }
    }
}

/** Actual certificate/API/backend, synthetic intercepted GET responses only. Full-capacity
 * AtomicFile/controller qualification belongs to the independently owned journal fixture.
 */
class CloudflarePreparedResumeTest {
    private class Wire : AutoCloseable {
        val requests = ArrayList<Request>()
        val answers = ArrayDeque<(Request) -> Response>()
        val calls = CloudflareRequestScope()
        val session = CloudflareCertificateSession.parse(pem())
        private val http = CloudflareManagementHttp(OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            check(chain.request().method == "GET") { "Resume attempted a remote mutation" }
            check(answers.isNotEmpty()) { "Unexpected resume request" }
            answers.removeFirst()(chain.request())
        }.build())
        val setup = CloudflareNamedSetup(CloudflareManagementClient(session, http), SERVICE)
        fun answer(value: JSONObject, status: Int = 200, inspect: (Request) -> Unit = {}) {
            answers.add { request ->
                inspect(request)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("synthetic")
                    .body(value.toString().toResponseBody()).build()
            }
        }
        fun through(count: Int) { responses().take(count).forEach { answer(it) } }
        fun assertReadOnly() {
            assertTrue(requests.all { it.method == "GET" })
            assertTrue(requests.none { it.url.encodedPath == "/client/v4/accounts" || it.url.encodedPath == "/client/v4/zones" })
        }
        override fun close() { session.close() }
    }

    @Test fun resumesExactReceiptWithCurrentTokenAndOriginalProvenanceWithoutNewOperation() {
        for ((tunnelKind, dnsKind) in listOf(
            CloudflareSetupResource.Provenance.CREATED to CloudflareSetupResource.Provenance.CREATED,
            CloudflareSetupResource.Provenance.ADOPTED to CloudflareSetupResource.Provenance.ADOPTED,
            CloudflareSetupResource.Provenance.ADOPTED to CloudflareSetupResource.Provenance.CREATED,
        )) Wire().use { wire ->
            val original = binding(tunnelKind, dnsKind)
            wire.through(8)
            val result = wire.setup.resumePrepared(original, wire.calls)
            assertTrue(result is CloudflareNamedSetupResult.Ready)
            val prepared = (result as CloudflareNamedSetupResult.Ready).value
            assertSame("Resume must not mint a new epoch or rewrite provenance", original, prepared.binding)
            assertEquals(TOKEN, prepared.connectorToken.value())
            val previous = requireNotNull(CloudflareOAuthConfig.fromFields(original.publicOrigin, "o".repeat(32)))
            assertSame(previous, prepared.oauthForDraft(previous))
            assertEquals(listOf("/client/v4/zones/$ZONE", "/client/v4/zones/$ZONE",
                "/client/v4/accounts/$ACCOUNT/cfd_tunnel", "/client/v4/accounts/$ACCOUNT/cfd_tunnel",
                "/client/v4/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/configurations",
                "/client/v4/zones/$ZONE/dns_records", "/client/v4/zones/$ZONE/dns_records",
                "/client/v4/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/token"),
                wire.requests.map { it.url.encodedPath })
            assertEquals(HOST, wire.requests[5].url.queryParameter("name"))
            assertTrue(wire.answers.isEmpty()); wire.assertReadOnly()
        }
    }

    @Test fun wrongAccountOrZoneCannotReachTunnelReads() {
        for (original in listOf(binding().copy(accountId = OTHER), binding().copy(zoneId = OTHER))) Wire().use { wire ->
            wire.through(if (original.accountId == OTHER) 1 else 2)
            failed(wire.setup.resumePrepared(original, wire.calls), original, CloudflareFailure.Kind.PERMISSION)
            assertTrue(wire.requests.all { it.url.encodedPath == "/client/v4/zones/$ZONE" })
            assertTrue(wire.answers.isEmpty()); wire.assertReadOnly()
        }
    }

    @Test fun missingDifferentOrLocallyManagedTunnelIsNotAdopted() {
        val lists = listOf(JSONArray(), JSONArray().put(tunnel().put("id", OTHER_TUNNEL)),
            JSONArray().put(tunnel().put("config_src", "local")))
        for (list in lists) Wire().use { wire ->
            val original = binding(); wire.through(2); wire.answer(envelope(list))
            if (list.length() > 0) wire.answer(envelope(JSONArray()))
            failed(wire.setup.resumePrepared(original, wire.calls), original, CloudflareFailure.Kind.INCOMPATIBLE)
            assertEquals(if (list.length() == 0) 3 else 4, wire.requests.size); assertTrue(wire.answers.isEmpty()); wire.assertReadOnly()
        }
    }

    @Test fun incompatibleLoopbackOrChangedFingerprintCannotFetchToken() {
        for (changeService in listOf(false, true)) Wire().use { wire ->
            val original = if (changeService) binding() else binding().copy(configurationFingerprint = "0".repeat(64))
            val current = route()
            if (changeService) current.getJSONArray("ingress").getJSONObject(0).put("service", "http://127.0.0.1:19999")
            wire.through(4); wire.answer(configuration(current))
            failed(wire.setup.resumePrepared(original, wire.calls), original, CloudflareFailure.Kind.INCOMPATIBLE)
            assertEquals(5, wire.requests.size); assertTrue(wire.answers.isEmpty()); wire.assertReadOnly()
        }
    }

    @Test fun dnsMustRetainExactIdTargetProxyHostnameZoneAndSingleRecord() {
        val variants = listOf(JSONArray(), JSONArray().put(dns()).put(dns().put("id", OTHER)),
            JSONArray().put(dns().put("id", OTHER)), JSONArray().put(dns().put("content", "$OTHER_TUNNEL.cfargotunnel.com")),
            JSONArray().put(dns().put("proxied", false)), JSONArray().put(dns().put("type", "A")),
            JSONArray().put(dns().put("name", "other.example.invalid")), JSONArray().put(dns().put("zone_id", OTHER)))
        for (records in variants) Wire().use { wire ->
            val original = binding(); wire.through(5); wire.answer(envelope(records))
            val validRecords = (0 until records.length()).all {
                records.getJSONObject(it).getString("name") == HOST && records.getJSONObject(it).getString("zone_id") == ZONE
            }
            if (records.length() > 0 && validRecords) wire.answer(envelope(JSONArray()))
            failed(wire.setup.resumePrepared(original, wire.calls), original)
            assertEquals(if (records.length() > 0 && validRecords) 7 else 6, wire.requests.size); assertTrue(wire.answers.isEmpty()); wire.assertReadOnly()
        }
    }

    @Test fun cancellationBeforeOrDuringEveryReadNeverReturnsReadyOrChangesOldReceipt() {
        for (cancelAt in 0..8) Wire().use { wire ->
            val original = binding()
            if (cancelAt == 0) wire.calls.cancel()
            responses().take(cancelAt).forEachIndexed { index, value ->
                wire.answer(value) { if (index + 1 == cancelAt) wire.calls.cancel() }
            }
            failed(wire.setup.resumePrepared(original, wire.calls), original, CloudflareFailure.Kind.CANCELLED)
            assertEquals(cancelAt, wire.requests.size); assertTrue(wire.answers.isEmpty()); wire.assertReadOnly()
        }
    }

    @Test fun missingTokenPermissionRemainsSpecificAfterSuccessfulConfigurationAndDnsReads() = Wire().use { wire ->
        val original = binding(); wire.through(7); wire.answer(envelope(JSONObject()), 403)
        val result = failed(wire.setup.resumePrepared(original, wire.calls), original, CloudflareFailure.Kind.CAPABILITY_UNAVAILABLE)
        assertEquals(CloudflareCapability.TUNNEL_TOKEN, result.failure.capability)
        assertEquals(8, wire.requests.size); assertTrue(wire.answers.isEmpty()); wire.assertReadOnly()
    }

    @Test fun failedReadRetainsOriginalReceiptWithoutRetryOrMutationUncertainty() = Wire().use { wire ->
        val original = binding(); wire.through(4)
        wire.answers.add { throw IOException("synthetic read failure") }
        failed(wire.setup.resumePrepared(original, wire.calls), original, CloudflareFailure.Kind.TRANSPORT)
        assertEquals(5, wire.requests.size); assertTrue(wire.answers.isEmpty()); wire.assertReadOnly()
    }

    companion object {
        private const val ACCOUNT = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        private const val ZONE = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        private const val DNS = "cccccccccccccccccccccccccccccccc"
        private const val OTHER = "dddddddddddddddddddddddddddddddd"
        private const val TUNNEL = "11111111-2222-4333-8444-555555555555"
        private const val OTHER_TUNNEL = "22222222-2222-4333-8444-555555555555"
        private const val EPOCH = "33333333-2222-4333-8444-555555555555"
        private const val HOST = "control-resume.example.invalid"
        private const val SERVICE = "http://127.0.0.1:18888"
        private const val TOKEN = "synthetic-current-connector-token"
        private fun binding(tunnelKind: CloudflareSetupResource.Provenance = CloudflareSetupResource.Provenance.CREATED,
            dnsKind: CloudflareSetupResource.Provenance = CloudflareSetupResource.Provenance.CREATED): CloudflareNamedBinding =
            CloudflareNamedBinding(ACCOUNT, TUNNEL, ZONE, DNS, "https://$HOST", EPOCH,
                CloudflareTunnelConfiguration(route().toString()).fingerprint(), listOf(
                    CloudflareSetupResource(EPOCH, ACCOUNT, TUNNEL, null, null, CloudflareSetupResource.Kind.TUNNEL, tunnelKind),
                    CloudflareSetupResource(EPOCH, ACCOUNT, TUNNEL, ZONE, DNS, CloudflareSetupResource.Kind.DNS_RECORD, dnsKind)))
        private fun zone() = JSONObject().put("id", ZONE).put("name", "example.invalid").put("status", "active")
            .put("account", JSONObject().put("id", ACCOUNT).put("name", "Synthetic account"))
        private fun tunnel() = JSONObject().put("id", TUNNEL).put("name", "original-name").put("config_src", "cloudflare")
            .put("account_tag", ACCOUNT).put("deleted_at", JSONObject.NULL)
        private fun route() = JSONObject().put("ingress", JSONArray().put(JSONObject().put("hostname", HOST).put("service", SERVICE)
            .put("originRequest", JSONObject().put("httpHostHeader", "127.0.0.1:18888")))
            .put(JSONObject().put("service", "http_status:404")))
        private fun configuration(value: JSONObject) = envelope(JSONObject().put("account_id", ACCOUNT).put("tunnel_id", TUNNEL).put("config", value))
        private fun dns() = JSONObject().put("id", DNS).put("zone_id", ZONE).put("name", HOST).put("type", "CNAME")
            .put("content", "$TUNNEL.cfargotunnel.com").put("proxied", true)
        private fun envelope(value: Any) = JSONObject().put("success", true).put("result", value)
        private fun responses() = listOf(envelope(zone()), envelope(zone()), envelope(JSONArray().put(tunnel())), envelope(JSONArray()),
            configuration(route()), envelope(JSONArray().put(dns())), envelope(JSONArray()), envelope(TOKEN))
        private fun pem(): ByteArray {
            val body = JSONObject().put("accountID", ACCOUNT).put("zoneID", ZONE).put("apiToken", "synthetic-management-token")
            return ("-----BEGIN ARGO TUNNEL TOKEN-----\n" + Base64.getEncoder().encodeToString(body.toString().toByteArray())
                .chunked(64).joinToString("\n") + "\n-----END ARGO TUNNEL TOKEN-----\n").toByteArray(Charsets.US_ASCII)
        }
        private fun failed(result: CloudflareNamedSetupResult, original: CloudflareNamedBinding,
            kind: CloudflareFailure.Kind? = null): CloudflareNamedSetupResult.Failed {
            assertTrue("Read-only resume must fail", result is CloudflareNamedSetupResult.Failed)
            val failed = result as CloudflareNamedSetupResult.Failed
            kind?.let { assertEquals(it, failed.failure.kind) }
            assertEquals(original.setupEpoch, failed.operationId)
            assertSame("Original receipt resources remain unchanged", original.resources, failed.retainedResources)
            assertNull(failed.uncertainStep); assertFalse(failed.failure.outcomeUnknown)
            return failed
        }
    }
}

class CloudflareRemovalSnapshotTest {
    private fun records(connector: String = "synthetic-connector", oauth: String = "synthetic-generation-1") =
        mapOf("control-cloudflare" to connector.toByteArray(), "control-cloudflare-oauth" to oauth.toByteArray())

    @Test fun confirmationRejectsEitherRecordChangingAndCannotReplay() {
        for (changed in listOf(records(connector = "replacement"), records(oauth = "synthetic-generation-2"))) {
            val snapshot = CloudflareRemovalSnapshot(records())
            assertFalse(snapshot.consume(changed))
            assertFalse(snapshot.consume(records()))
        }
    }

    @Test fun cancellationAndSuccessfulConsumptionAreBothTerminal() {
        val cancelled = CloudflareRemovalSnapshot(records())
        cancelled.close()
        assertFalse(cancelled.consume(records()))
        val confirmed = CloudflareRemovalSnapshot(records())
        assertTrue(confirmed.consume(records()))
        assertFalse(confirmed.consume(records()))
    }

    @Test fun absentIsNotEmptyAndCallerCannotMutateCapturedIdentity() {
        val original: Map<String, ByteArray?> = mapOf("control-cloudflare" to null,
            "control-cloudflare-oauth" to "synthetic-generation".toByteArray())
        val snapshot = CloudflareRemovalSnapshot(original)
        original.getValue("control-cloudflare-oauth")!!.fill(0)
        assertTrue(snapshot.consume(mapOf("control-cloudflare" to null,
            "control-cloudflare-oauth" to "synthetic-generation".toByteArray())))
        assertFalse(CloudflareRemovalSnapshot(mapOf("record" to null))
            .consume(mapOf("record" to byteArrayOf())))
    }
}

class CloudflareSettingsCommitTest {
    @Test fun failedApplyRestoresConnectorAndOwnerWithoutRestoringTokenSnapshots() = fixture { root ->
        val pending = File(root, "pending").apply { mkdir() }
        val connector = File(root, "connector").apply { writeText("old-connector") }
        val owner = File(root, "owner-config").apply { writeText("old-owner-generation") }
        val tokens = File(root, "oauth-tokens").apply { writeText("latest-rotated-snapshot") }
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, File(root, "cache"), {
                (connector.readText() + "\n" + owner.readText()).toByteArray()
            }, {
                connector.writeText("new-connector")
                owner.writeText("new-owner-generation")
                throw IOException("injected settings failure")
            }, { original ->
                val fields = original.toString(Charsets.UTF_8).split('\n')
                connector.writeText(fields[0]); owner.writeText(fields[1])
            })
        }
        assertEquals("old-connector", connector.readText())
        assertEquals("old-owner-generation", owner.readText())
        assertEquals("latest-rotated-snapshot", tokens.readText())
        assertFalse(pending.exists())
    }

    @Test fun committedApplyRetiresJournalAndKeepsTheNewConfiguration() = fixture { root ->
        val pending = File(root, "pending").apply { mkdir() }
        var value = "old"
        transactControlSettings(pending, File(root, "cache"), { value.toByteArray() },
            { value = "new" }, { value = it.toString(Charsets.UTF_8) })
        assertEquals("new", value)
        assertFalse(pending.exists())
    }

    // These controls cover the existing record journal only, not the Android confirmation route or a durable erasure promise.
    @Test fun partialForgetRollsBackBothRecordsAndPreservesOtherData() = fixture { root ->
        val pending = File(root, "pending").apply { mkdir() }
        val connector = File(root, "connector").apply { writeText("synthetic-connector") }
        val owner = File(root, "owner-config").apply { writeText("synthetic-owner-generation") }
        val unrelated = listOf("chatgpt", "provider", "theme", "controller", "topics").associateWith {
            File(root, it).apply { writeText("unchanged-$it") }
        }
        val oauth = File(root, "oauth-tokens").apply { writeText("synthetic-grant-snapshot") }
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, File(root, "cache"), {
                (connector.readText() + "\n" + owner.readText()).toByteArray()
            }, {
                Files.delete(connector.toPath())
                throw IOException("injected second-record removal failure")
            }, { original ->
                val fields = original.decodeToString().split('\n')
                connector.writeText(fields[0]); owner.writeText(fields[1])
            })
        }
        assertEquals("synthetic-connector", connector.readText())
        assertEquals("synthetic-owner-generation", owner.readText())
        unrelated.forEach { (name, file) -> assertEquals("unchanged-$name", file.readText()) }
        assertEquals("synthetic-grant-snapshot", oauth.readText())
        assertFalse(pending.exists())
    }

    @Test fun interruptedForgetRestoresRecordsBeforeAnyNewApply() = fixture { root ->
        class ProcessDeath : Error()
        val pending = File(root, "pending").apply { mkdir() }
        val cache = File(root, "cache")
        val connector = File(root, "connector").apply { writeText("synthetic-connector") }
        val owner = File(root, "owner-config").apply { writeText("synthetic-owner-generation") }
        val oauth = File(root, "oauth-tokens").apply { writeText("synthetic-grant-snapshot") }
        assertThrows(ProcessDeath::class.java) {
            transactControlSettings(pending, cache, {
                (connector.readText() + "\n" + owner.readText()).toByteArray()
            }, {
                Files.delete(connector.toPath())
                Files.delete(owner.toPath())
                throw ProcessDeath()
            }, { throw AssertionError("Process is gone") })
        }
        assertTrue(File(pending, "rollback").isFile)
        assertFalse(connector.exists())
        assertFalse(owner.exists())
        assertThrows(IOException::class.java) {
            transactControlSettings(pending, cache,
                { throw AssertionError("Must not recapture missing records") },
                { throw AssertionError("Must not apply a second forget") }, { original ->
                    val fields = original.decodeToString().split('\n')
                    connector.writeText(fields[0]); owner.writeText(fields[1])
                })
        }
        assertEquals("synthetic-connector", connector.readText())
        assertEquals("synthetic-owner-generation", owner.readText())
        assertEquals("synthetic-grant-snapshot", oauth.readText())
        assertFalse(pending.exists())
    }

    @Test fun successfulRecordRemovalAloneDoesNotEraseOAuthState() = fixture { root ->
        val pending = File(root, "pending").apply { mkdir() }
        val connector = File(root, "connector").apply { writeText("synthetic-connector") }
        val owner = File(root, "owner-config").apply { writeText("synthetic-owner-generation") }
        val oauth = File(root, "oauth-tokens").apply { writeText("synthetic-grant-snapshot") }
        val chatGpt = File(root, "chatgpt").apply { writeText("unchanged-chatgpt") }
        transactControlSettings(pending, File(root, "cache"), {
            (connector.readText() + "\n" + owner.readText()).toByteArray()
        }, {
            Files.delete(connector.toPath())
            Files.delete(owner.toPath())
        }, { original ->
            val fields = original.decodeToString().split('\n')
            connector.writeText(fields[0]); owner.writeText(fields[1])
        })
        assertFalse(connector.exists())
        assertFalse(owner.exists())
        assertFalse(pending.exists())
        assertEquals("synthetic-grant-snapshot", oauth.readText())
        assertEquals("unchanged-chatgpt", chatGpt.readText())
    }

    private fun fixture(run: (File) -> Unit) {
        val root = Files.createTempDirectory("control-oauth-settings-test-").toFile()
        try { run(root) } finally { root.deleteRecursively() }
    }
}
