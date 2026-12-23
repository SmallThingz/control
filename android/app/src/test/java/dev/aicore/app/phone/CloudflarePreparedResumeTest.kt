package dev.aicore.app.phone

import java.io.IOException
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
