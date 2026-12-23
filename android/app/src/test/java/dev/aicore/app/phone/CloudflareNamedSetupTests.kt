package dev.aicore.app.phone

import java.io.IOException
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** All HTTP is answered by an application interceptor that never calls proceed().
 * Synthetic publisher values are test data, not claimed registered clients/scopes.
 * No sockets, account calls, credential files, Android framework, or new framework.
 */
class CloudflareNamedSetupTest {
    private class Wire {
        val requests = ArrayList<Request>()
        val answers = ArrayDeque<(Request) -> Response>()
        val time = AtomicLong()
        val publisher = CloudflarePublisherOAuth("synthetic-publisher-client", "https://publisher.invalid/control-return",
            setOf("synthetic-scope-for-tests"), refreshEnabled = true)
        val http = CloudflareManagementHttp(OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            check(answers.isNotEmpty()) { "Unexpected synthetic HTTP operation" }
            answers.removeFirst()(chain.request())
        }.build())
        val oauth = CloudflareAccountOAuth(publisher, http, time::get)
        fun answer(value: Any, status: Int = 200, inspect: (Request) -> Unit = {}) {
            answers.add { request ->
                inspect(request)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("synthetic")
                    .body(value.toString().toResponseBody("application/json".toMediaType())).build()
            }
        }
        fun callback(auth: String, extra: (okhttp3.HttpUrl.Builder) -> Unit = {}): String =
            publisher.redirect.newBuilder().addQueryParameter("state", auth.toHttpUrl().queryParameter("state"))
                .addQueryParameter("code", "synthetic-code").also(extra).build().toString()
        fun session(): CloudflareAccountSession {
            answer(tokens())
            return oauth.completeCallback(callback(oauth.begin()))
        }
        fun client(session: CloudflareAccountSession = session()) = CloudflareManagementClient(session, http)
        fun drained() { assertTrue("All expected synthetic HTTP operations consumed", answers.isEmpty()) }
    }

    @Test fun pkceExchangeUsesActualVerifierAndNoClientSecret() {
        val wire = Wire()
        val auth = wire.oauth.begin().toHttpUrl()
        assertEquals("S256", auth.queryParameter("code_challenge_method"))
        wire.answer(tokens()) { request ->
            assertEquals("https://dash.cloudflare.com/oauth2/token", request.url.toString())
            val fields = form(request)
            assertEquals(setOf("grant_type", "client_id", "redirect_uri", "code", "code_verifier"), fields.keys)
            assertEquals("authorization_code", fields["grant_type"])
            assertEquals(wire.publisher.redirect.toString(), fields["redirect_uri"])
            val verifier = fields.getValue("code_verifier")
            assertTrue(verifier.length in 43..128)
            val challenge = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
            assertEquals(auth.queryParameter("code_challenge"), challenge)
        }
        wire.oauth.completeCallback(wire.callback(auth.toString())).close()
        assertEquals(1, wire.requests.size); wire.drained()
    }

    @Test fun wrongCallbackOrStateNeverReachesExchangeAndValidAttemptSurvives() {
        val wire = Wire(); val auth = wire.oauth.begin()
        val good = wire.callback(auth)
        failure(CloudflareFailure.Kind.CALLBACK) { wire.oauth.completeCallback(good.replace("publisher.invalid", "other.invalid")) }
        failure(CloudflareFailure.Kind.CALLBACK) { wire.oauth.completeCallback(good.toHttpUrl().newBuilder().setQueryParameter("state", "wrong").build().toString()) }
        assertTrue(wire.requests.isEmpty())
        wire.answer(tokens()); wire.oauth.completeCallback(good).close(); wire.drained()
        failure(CloudflareFailure.Kind.CALLBACK) { wire.oauth.completeCallback(good) }
        assertEquals(1, wire.requests.size)
    }

    @Test fun duplicateStateAndDenialConsumeMatchingAttemptWithoutHttp() {
        val wire = Wire(); val auth = wire.oauth.begin()
        failure(CloudflareFailure.Kind.CALLBACK) {
            wire.oauth.completeCallback(wire.callback(auth) { it.addQueryParameter("state", "duplicate") })
        }
        // Duplicate state has no unique match, so it cannot consume the real pending request.
        val denied = wire.publisher.redirect.newBuilder().addQueryParameter("state", auth.toHttpUrl().queryParameter("state"))
            .addQueryParameter("error", "access_denied").addQueryParameter("error_description", "synthetic-private-detail").build()
        val error = failure(CloudflareFailure.Kind.DENIED) { wire.oauth.completeCallback(denied.toString()) }
        assertFalse(error.toString().contains("synthetic-private-detail"))
        failure(CloudflareFailure.Kind.CALLBACK) { wire.oauth.completeCallback(wire.callback(auth)) }
        assertTrue(wire.requests.isEmpty())
    }

    @Test fun expiredAndReplacedLoginCannotPublishASession() {
        val wire = Wire(); val old = wire.oauth.begin(); val current = wire.oauth.begin()
        assertNotEquals(old.toHttpUrl().queryParameter("state"), current.toHttpUrl().queryParameter("state"))
        failure(CloudflareFailure.Kind.CALLBACK) { wire.oauth.completeCallback(wire.callback(old)) }
        wire.time.set(601_000_000_000)
        failure(CloudflareFailure.Kind.EXPIRED_LOGIN) { wire.oauth.completeCallback(wire.callback(current)) }
        assertTrue(wire.requests.isEmpty())
    }

    @Test fun cancellationDuringTokenReplyRejectsLateSession() {
        val wire = Wire(); val auth = wire.oauth.begin()
        wire.answer(tokens()) { wire.oauth.cancel() }
        failure(CloudflareFailure.Kind.CANCELLED) { wire.oauth.completeCallback(wire.callback(auth)) }
        wire.drained()
    }

    @Test fun refreshRotationUsesReplacementAndNeverReturnsCredentialsInToString() {
        val wire = Wire(); val session = wire.session(); val calls = CloudflareRequestScope()
        wire.time.set(2_000_000_000)
        wire.answer(tokens("synthetic-access-2", "synthetic-refresh-2")) {
            assertEquals("synthetic-refresh-1", form(it)["refresh_token"])
            assertEquals("refresh_token", form(it)["grant_type"])
            assertFalse(form(it).containsKey("client_secret"))
        }
        assertTrue("Replacement access token",session.access(calls).value() == "synthetic-access-2")
        wire.time.set(4_000_000_000)
        wire.answer(tokens("synthetic-access-3", "synthetic-refresh-3")) {
            assertEquals("synthetic-refresh-2", form(it)["refresh_token"])
        }
        assertTrue("Second replacement access token", session.access(calls).value() == "synthetic-access-3")
        assertFalse(session.toString().contains("synthetic-refresh")); session.close(); wire.drained()
    }

    @Test fun lostRefreshResponseRequiresNewLoginAndIsNotReplayed() {
        val wire = Wire(); val session = wire.session(); wire.time.set(2_000_000_000)
        wire.answers.add { throw IOException("synthetic-refresh-private-text") }
        val failed = failure(CloudflareFailure.Kind.TRANSPORT) { session.access(CloudflareRequestScope()) }
        assertFalse(failed.toString().contains("synthetic-refresh-private-text"))
        failure(CloudflareFailure.Kind.LOGIN_REQUIRED) { session.access(CloudflareRequestScope()) }
        assertEquals(2, wire.requests.size); wire.drained()
    }

    @Test fun requiredPublisherScopeCannotBeSilentlyDropped() {
        val wire = Wire(); val auth = wire.oauth.begin()
        wire.answer(tokens().put("scope", "different-synthetic-scope"))
        failure(CloudflareFailure.Kind.PERMISSION) { wire.oauth.completeCallback(wire.callback(auth)) }
        wire.drained()
    }

    @Test fun accountsPaginateWithoutDroppingSecondPage() {
        val wire = Wire(); val api = wire.client()
        wire.answer(envelope(JSONArray().put(accountJson())).put("result_info", JSONObject().put("page", 1).put("per_page", 50).put("total_pages", 2))) {
            assertEquals("1", it.url.queryParameter("page"))
        }
        wire.answer(envelope(JSONArray().put(accountJson(OTHER_ACCOUNT))).putPage(2, 2)) {
            assertEquals("2", it.url.queryParameter("page"))
        }
        wire.answer(envelope(JSONArray())) { assertEquals("3", it.url.queryParameter("page")) }
        assertEquals(listOf(ACCOUNT, OTHER_ACCOUNT), api.accounts(CloudflareRequestScope()).map { it.id }); wire.drained()
    }

    @Test fun zoneFromDifferentAccountIsRejected() {
        val wire = Wire(); val api = wire.client()
        wire.answer(envelope(JSONArray().put(zoneJson().put("account", accountJson(OTHER_ACCOUNT)))))
        failure(CloudflareFailure.Kind.INVALID_RESPONSE) { api.zones(account(), CloudflareRequestScope()) }
        wire.drained()
    }

    @Test fun redirectAndOversizedResponsesAreBoundedWithoutFollowup() {
        val wire = Wire(); val api = wire.client()
        wire.answer("synthetic redirect", 302)
        failure(CloudflareFailure.Kind.HTTP) { api.accounts(CloudflareRequestScope()) }
        wire.answer("x".repeat(1024 * 1024 + 1))
        failure(CloudflareFailure.Kind.RESPONSE_TOO_LARGE) { api.accounts(CloudflareRequestScope()) }
        assertEquals(3, wire.requests.size); wire.drained()
    }

    private fun reviewed() = CloudflareInspectedChoice(
        CloudflareAccountSelection(account(), zone()),
        CloudflareExistingChoice(CloudflareTunnel(ACCOUNT, TUNNEL, tunnelJson().getString("name"), true), HOST),
        CloudflareTunnelConfiguration(routeConfig().toString()).fingerprint(), DNS,
    )

    @Test fun missingReviewedDnsDoesNotTriggerCreationOrTokenFetch() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        wire.answer(envelope(JSONArray().put(tunnelJson()))); wire.answer(envelope(JSONArray()))
        wire.answer(envelope(JSONArray()))
        assertFailed(setup(api).adopt(reviewed(), CloudflareSetupJournal {}, CloudflareRequestScope()),
            CloudflareFailure.Kind.INCOMPATIBLE)
        val last = wire.requests.last()
        assertEquals("/client/v4/zones/$ZONE/dns_records", last.url.encodedPath)
        assertEquals(HOST, last.url.queryParameter("name"))
        assertEquals("1", last.url.queryParameter("page"))
        assertTrue(wire.requests.drop(1).all { it.method == "GET" && !it.url.encodedPath.endsWith("/token") })
        wire.drained()
    }

    @Test fun selectedMultirouteTunnelIsRejectedBeforeTokenOrMutation() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        wire.answer(envelope(JSONArray().put(tunnelJson()))); wire.answer(envelope(JSONArray()))
        val config = routeConfig().apply { getJSONArray("ingress").put(0,
            JSONObject().put("hostname", "unrelated.example.invalid").put("service", "http://127.0.0.1:9000")) }
        wire.answer(envelope(JSONArray().put(dnsJson()))); wire.answer(envelope(JSONArray()))
        wire.answer(configuration(config))
        val result = setup(api).adopt(reviewed(), CloudflareSetupJournal {}, CloudflareRequestScope())
        assertFailed(result, CloudflareFailure.Kind.INCOMPATIBLE)
        assertTrue(wire.requests.drop(1).all { it.method == "GET" && !it.url.encodedPath.endsWith("/token") })
        wire.drained()
    }

    @Test fun selectedLocallyManagedTunnelCannotBeJoined() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        wire.answer(envelope(JSONArray().put(tunnelJson().put("config_src", "local")))); wire.answer(envelope(JSONArray()))
        assertFailed(setup(api).adopt(reviewed(), CloudflareSetupJournal {}, CloudflareRequestScope()),
            CloudflareFailure.Kind.INCOMPATIBLE)
        wire.drained()
    }

    @Test fun compatibleExistingTunnelAndDnsAreAdoptedWithoutWrites() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        wire.answer(envelope(JSONArray().put(tunnelJson()))); wire.answer(envelope(JSONArray()))
        wire.answer(envelope(JSONArray().put(dnsJson()))); wire.answer(envelope(JSONArray()))
        wire.answer(configuration(routeConfig())); wire.answer(envelope("synthetic-connector"))
        val result = setup(api).adopt(reviewed(), CloudflareSetupJournal {}, CloudflareRequestScope())
        assertTrue(result is CloudflareNamedSetupResult.Ready)
        val prepared = (result as CloudflareNamedSetupResult.Ready).value
        assertEquals(2, prepared.binding.resources.size)
        assertTrue(prepared.binding.resources.all { it.provenance == CloudflareSetupResource.Provenance.ADOPTED })
        assertTrue(wire.requests.drop(1).all { it.method == "GET" })
        val previous = StoredCloudflareOAuth.forCommit(checkNotNull(CloudflareOAuthConfig.fromFields("https://$HOST", "a".repeat(48))), null, false)
        assertSame("Same origin preserves durable owner identity", previous.config, prepared.oauthForCommit(previous))
        assertFalse(prepared.toString().contains("synthetic-connector")); wire.drained()
    }

    @Test fun cancellationFromPreparedJournalReturnsFailureAndRetainsBothAdoptedIds() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        wire.answer(envelope(JSONArray().put(tunnelJson()))); wire.answer(envelope(JSONArray()))
        wire.answer(envelope(JSONArray().put(dnsJson()))); wire.answer(envelope(JSONArray()))
        wire.answer(configuration(routeConfig())); wire.answer(envelope("synthetic-connector"))
        val calls = CloudflareRequestScope()
        val events = ArrayList<CloudflareSetupEvent>()
        val result = setup(api).adopt(reviewed(), CloudflareSetupJournal {
            events += it
            if (it is CloudflareSetupEvent.Prepared) calls.cancel()
        }, calls)
        val failed = assertFailed(result, CloudflareFailure.Kind.CANCELLED)
        assertNull(failed.uncertainStep)
        assertEquals(1, events.filterIsInstance<CloudflareSetupEvent.Prepared>().size)
        assertEquals(2, failed.retainedResources.size)
        assertTrue(failed.retainedResources.all { it.provenance == CloudflareSetupResource.Provenance.ADOPTED && it.tunnelId == TUNNEL })
        assertEquals(DNS, failed.retainedResources.single { it.kind == CloudflareSetupResource.Kind.DNS_RECORD }.dnsRecordId)
        assertTrue(wire.requests.drop(1).all { it.method == "GET" })
        assertEquals(11, wire.requests.size); wire.drained()
    }

    @Test fun successfulPutThenFailedVerificationRetainsConfigureUncertainty() {
        for (kind in listOf(CloudflareFailure.Kind.TRANSPORT, CloudflareFailure.Kind.LOGIN_REQUIRED, CloudflareFailure.Kind.CANCELLED)) {
            val wire = Wire(); val api = wire.client(); selection(wire)
            val calls = CloudflareRequestScope()
            wire.answer(envelope(JSONArray())); wire.answer(envelope(tunnelJson()))
            wire.answer(configuration(JSONObject()))
            wire.answer(envelope(JSONObject())) { assertEquals("PUT", it.method) }
            when (kind) {
                CloudflareFailure.Kind.TRANSPORT -> wire.answers.add { throw IOException("synthetic verification failure") }
                CloudflareFailure.Kind.LOGIN_REQUIRED -> wire.answer(envelope(JSONObject()), 401)
                CloudflareFailure.Kind.CANCELLED -> wire.answer(configuration(routeConfig())) { calls.cancel() }
                else -> error("Unexpected test arm")
            }
            val events = ArrayList<CloudflareSetupEvent>()
            val failed = assertFailed(setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal(events::add), calls), kind)
            assertTrue(failed.failure.outcomeUnknown)
            assertEquals(CloudflareSetupEvent.Step.CONFIGURE_TUNNEL, failed.uncertainStep)
            assertEquals(TUNNEL, failed.retainedResources.single().tunnelId)
            assertEquals(CloudflareSetupResource.Kind.TUNNEL, failed.retainedResources.single().kind)
            assertEquals(CloudflareSetupResource.Provenance.CREATED, failed.retainedResources.single().provenance)
            assertEquals(listOf(CloudflareSetupEvent.Step.CONFIGURE_TUNNEL), events.filterIsInstance<CloudflareSetupEvent.MutationUncertain>().map { it.step })
            assertEquals(1, wire.requests.count { it.method == "PUT" })
            assertTrue(wire.requests.none { it.method == "DELETE" || (it.method == "POST" && it.url.encodedPath.endsWith("/dns_records")) })
            assertEquals(10, wire.requests.size); wire.drained()
        }
    }

    @Test fun failedPrePutReadDoesNotClaimConfigureMutationWasExecuted() {
        for (kind in listOf(CloudflareFailure.Kind.TRANSPORT, CloudflareFailure.Kind.INVALID_RESPONSE,
            CloudflareFailure.Kind.LOGIN_REQUIRED, CloudflareFailure.Kind.CANCELLED)) {
            val wire = Wire(); val api = wire.client(); selection(wire)
            val calls = CloudflareRequestScope()
            wire.answer(envelope(JSONArray())); wire.answer(envelope(tunnelJson()))
            when (kind) {
                CloudflareFailure.Kind.TRANSPORT -> wire.answers.add { throw IOException("synthetic preflight read failure") }
                CloudflareFailure.Kind.INVALID_RESPONSE -> wire.answer(envelope(JSONObject().put("config", "malformed")))
                CloudflareFailure.Kind.LOGIN_REQUIRED -> wire.answer(envelope(JSONObject()), 401)
                CloudflareFailure.Kind.CANCELLED -> wire.answer(configuration(JSONObject())) { calls.cancel() }
                else -> error("Unexpected test arm")
            }
            val events = ArrayList<CloudflareSetupEvent>()
            val failed = assertFailed(setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal(events::add), calls), kind)
            assertFalse(failed.failure.outcomeUnknown); assertNull(failed.uncertainStep)
            assertEquals(TUNNEL, failed.retainedResources.single().tunnelId)
            assertTrue(events.filterIsInstance<CloudflareSetupEvent.MutationUncertain>().isEmpty())
            assertTrue(wire.requests.none { it.method == "PUT" || it.method == "DELETE" })
            assertEquals(8, wire.requests.size); wire.drained()
        }
    }

    @Test fun malformedSuccessfulCreateStillRetainsCreationUncertainty() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        wire.answer(envelope(JSONArray()))
        wire.answer(envelope(tunnelJson().put("account_tag", OTHER_ACCOUNT)))
        val failed = assertFailed(setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal {}, CloudflareRequestScope()),
            CloudflareFailure.Kind.INVALID_RESPONSE)
        assertTrue(failed.failure.outcomeUnknown)
        assertEquals(CloudflareSetupEvent.Step.CREATE_TUNNEL, failed.uncertainStep)
        assertTrue("No authority over a returned foreign account", failed.retainedResources.isEmpty())
        assertEquals(7, wire.requests.size); wire.drained()
    }

    @Test fun createSuppliesRemoteConfigDnsAndReturnedIdsWithoutPastedCredentials() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        val returnedConfig = routeConfig().put("warp-routing", JSONObject().put("enabled", false))
        wire.answer(envelope(JSONArray())) // Hostname unoccupied before tunnel creation.
        wire.answer(envelope(tunnelJson())) {
            assertEquals("POST", it.method); assertEquals("/client/v4/accounts/$ACCOUNT/cfd_tunnel", it.url.encodedPath)
            val body = jsonBody(it); assertEquals("cloudflare", body.getString("config_src"))
            assertEquals("control-test", body.getString("name")); assertFalse(body.has("tunnel_secret"))
        }
        wire.answer(configuration(JSONObject()))
        wire.answer(envelope(JSONObject())) {
            assertEquals("PUT", it.method)
            val sentConfig = jsonBody(it).getJSONObject("config")
            assertFalse(sentConfig.has("warp-routing"))
            val rules = sentConfig.getJSONArray("ingress")
            assertEquals(2, rules.length()); assertEquals(HOST, rules.getJSONObject(0).getString("hostname"))
            assertEquals(SERVICE, rules.getJSONObject(0).getString("service")); assertFalse(rules.getJSONObject(0).has("path"))
            assertEquals("127.0.0.1:18888", rules.getJSONObject(0).getJSONObject("originRequest").getString("httpHostHeader"))
        }
        wire.answer(configuration(returnedConfig)); wire.answer(envelope(JSONArray()))
        wire.answer(envelope(dnsJson())) {
            assertEquals("POST", it.method); assertEquals("/client/v4/zones/$ZONE/dns_records", it.url.encodedPath)
            assertEquals("$TUNNEL.cfargotunnel.com", jsonBody(it).getString("content"))
            assertTrue(jsonBody(it).getBoolean("proxied"))
        }
        wire.answer(configuration(returnedConfig)); wire.answer(envelope("synthetic-connector"))
        val events = ArrayList<CloudflareSetupEvent>()
        val result = setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal(events::add), CloudflareRequestScope())
        assertTrue(result is CloudflareNamedSetupResult.Ready)
        val binding = (result as CloudflareNamedSetupResult.Ready).value.binding
        assertEquals(TUNNEL, binding.tunnelId); assertEquals(DNS, binding.dnsRecordId)
        assertEquals(CloudflareTunnelConfiguration(returnedConfig.toString()).fingerprint(), binding.configurationFingerprint)
        assertEquals(setOf(CloudflareSetupResource.Kind.TUNNEL, CloudflareSetupResource.Kind.DNS_RECORD), binding.resources.map { it.kind }.toSet())
        assertTrue(binding.resources.all { it.accountId == ACCOUNT && it.provenance == CloudflareSetupResource.Provenance.CREATED })
        assertEquals(listOf(CloudflareSetupEvent.Step.CREATE_TUNNEL, CloudflareSetupEvent.Step.CONFIGURE_TUNNEL, CloudflareSetupEvent.Step.CREATE_DNS),
            events.filterIsInstance<CloudflareSetupEvent.BeforeMutation>().map { it.step })
        assertEquals(CloudflareSetupEvent.Prepared(binding), events.last())
        wire.drained()
    }

    @Test fun newTunnelWithUnexpectedConfigurationIsNotOverwrittenAndIdIsRetained() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        wire.answer(envelope(JSONArray())); wire.answer(envelope(tunnelJson())); wire.answer(configuration(routeConfig()))
        val result = setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal {}, CloudflareRequestScope())
        val failed = assertFailed(result, CloudflareFailure.Kind.CONFLICT)
        assertEquals(TUNNEL, failed.retainedResources.single().tunnelId)
        assertTrue(wire.requests.none { it.method == "PUT" || it.method == "DELETE" }); wire.drained()
    }

    @Test fun lostCreateResponseRecordsUncertaintyWithoutRetryOrDelete() {
        val wire = Wire(); val api = wire.client(); selection(wire); wire.answer(envelope(JSONArray()))
        wire.answers.add { throw IOException("lost response after possible creation") }
        val events = ArrayList<CloudflareSetupEvent>()
        val failed = assertFailed(setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal(events::add), CloudflareRequestScope()),
            CloudflareFailure.Kind.TRANSPORT)
        assertEquals(CloudflareSetupEvent.Step.CREATE_TUNNEL, failed.uncertainStep)
        assertEquals(1, events.filterIsInstance<CloudflareSetupEvent.MutationUncertain>().size)
        assertEquals(1, wire.requests.count { it.url.host == "api.cloudflare.com" && it.method == "POST" })
        assertTrue(failed.retainedResources.isEmpty()); wire.drained()
    }

    @Test fun journalFailureBeforeMutationPreventsPost() {
        val wire = Wire(); val api = wire.client(); selection(wire); wire.answer(envelope(JSONArray()))
        val result = setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal {
            if (it is CloudflareSetupEvent.BeforeMutation) throw IOException("synthetic local failure")
        }, CloudflareRequestScope())
        assertFailed(result, CloudflareFailure.Kind.LOCAL_PERSISTENCE)
        assertTrue(wire.requests.drop(1).all { it.method == "GET" }); wire.drained()
    }

    @Test fun journalFailureAfterCreationStillReturnsExactOwnedId() {
        val wire = Wire(); val api = wire.client(); selection(wire)
        wire.answer(envelope(JSONArray())); wire.answer(envelope(tunnelJson()))
        val result = setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal {
            if (it is CloudflareSetupEvent.Resource) throw IOException("synthetic local failure")
        }, CloudflareRequestScope())
        val failed = assertFailed(result, CloudflareFailure.Kind.LOCAL_PERSISTENCE)
        assertEquals(TUNNEL, failed.retainedResources.single().tunnelId)
        assertEquals(CloudflareSetupResource.Provenance.CREATED, failed.retainedResources.single().provenance)
        wire.drained()
    }

    @Test fun cancelledOperationDoesNotEnumerateOrMutateAccounts() {
        val wire = Wire(); val api = wire.client(); val calls = CloudflareRequestScope().apply { cancel() }
        assertFailed(setup(api).create(account(), zone(), HOST, "control-test", CloudflareSetupJournal {}, calls), CloudflareFailure.Kind.CANCELLED)
        assertEquals(1, wire.requests.size); wire.drained()
    }

    companion object {
        private const val ACCOUNT = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        private const val OTHER_ACCOUNT = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        private const val ZONE = "cccccccccccccccccccccccccccccccc"
        private const val DNS = "dddddddddddddddddddddddddddddddd"
        private const val TUNNEL = "11111111-2222-4333-8444-555555555555"
        private const val HOST = "phone.example.invalid"
        private const val SERVICE = "http://127.0.0.1:18888"
        private fun account() = CloudflareAccount(ACCOUNT, "Synthetic account")
        private fun zone() = CloudflareZone(ACCOUNT, ZONE, "example.invalid")
        private fun accountJson(id: String = ACCOUNT) = JSONObject().put("id", id).put("name", "Synthetic account")
        private fun zoneJson() = JSONObject().put("id", ZONE).put("name", "example.invalid").put("account", accountJson())
        private fun tunnelJson() = JSONObject().put("id", TUNNEL).put("account_tag", ACCOUNT).put("name", "control-test")
            .put("config_src", "cloudflare").put("deleted_at", JSONObject.NULL)
        private fun dnsJson() = JSONObject().put("id", DNS).put("zone_id", ZONE).put("name", HOST)
            .put("type", "CNAME").put("content", "$TUNNEL.cfargotunnel.com").put("proxied", true)
        private fun tokens(access: String = "synthetic-access-1", refresh: String = "synthetic-refresh-1") =
            JSONObject().put("access_token", access).put("refresh_token", refresh).put("token_type", "Bearer").put("expires_in", 1)
        private fun envelope(result: Any) = JSONObject().put("success", true).put("result", result)
        private fun JSONObject.putPage(page: Int, total: Int) = put("result_info", JSONObject().put("page", page).put("per_page", 50).put("total_pages", total))
        private fun configuration(config: JSONObject) = envelope(JSONObject().put("account_id", ACCOUNT).put("tunnel_id", TUNNEL).put("config", config))
        private fun routeConfig() = JSONObject().put("ingress", JSONArray().put(JSONObject().put("hostname", HOST).put("service", SERVICE)
            .put("originRequest", JSONObject().put("httpHostHeader", "127.0.0.1:18888")))
            .put(JSONObject().put("service", "http_status:404")))
        private fun selection(wire: Wire) {
            wire.answer(envelope(JSONArray().put(accountJson()))); wire.answer(envelope(JSONArray()))
            wire.answer(envelope(JSONArray().put(zoneJson()))) {
                assertEquals(ACCOUNT, it.url.queryParameter("account.id"))
            }
            wire.answer(envelope(JSONArray()))
        }
        private fun setup(api: CloudflareManagementClient) = CloudflareNamedSetup(api, SERVICE)
        private fun form(request: Request): Map<String, String> {
            val body = request.body as FormBody
            return (0 until body.size).associate { body.name(it) to body.value(it) }
        }
        private fun jsonBody(request: Request): JSONObject {
            val buffer = Buffer(); requireNotNull(request.body).writeTo(buffer); return JSONObject(buffer.readUtf8())
        }
        private fun failure(kind: CloudflareFailure.Kind, body: () -> Unit): CloudflareFailure {
            val error = assertThrows(CloudflareFailure::class.java) { body() }
            assertEquals(kind, error.kind); return error
        }
        private fun assertFailed(result: CloudflareNamedSetupResult, kind: CloudflareFailure.Kind): CloudflareNamedSetupResult.Failed {
            assertTrue("Setup must fail", result is CloudflareNamedSetupResult.Failed)
            val failed = result as CloudflareNamedSetupResult.Failed; assertEquals(kind, failed.failure.kind); return failed
        }
    }
}

class CloudflareOAuthCanonicalOriginTest {
    private val key = "a".repeat(64)
    private val origin = "https://control-android-qa-20261125.sanyambrar.com"

    private fun rejects(vararg values: String) {
        for (value in values) {
            assertFalse(value, CloudflareOAuthConfig.validOrigin(value))
            // Apply, import and stored-record loading all construct through this same boundary.
            assertNull(value, CloudflareOAuthConfig.fromFields(value, key))
        }
    }

    @Test fun explicitDefaultPortCannotBeCommitted() {
        rejects("$origin:443", "$origin:0443", "https://[::1]:443")
    }

    @Test fun hostAndSchemeCaseCannotBeCommitted() {
        rejects("https://CONTROL.example.com", "https://Control.Example.Com", "HTTPS://control.example.com")
    }

    @Test fun portSpellingMustAlreadyBeCanonical() {
        rejects("$origin:", "$origin:08443", "$origin:00080")
    }

    @Test fun numericHostSpellingsCannotChangeUnderNativeUrlParsing() {
        rejects("https://0177.0.0.1", "https://127.000.0.1", "https://127.1", "https://2130706433",
            "https://0x7f000001", "https://127.0.0.1.", "https://example.123", "https://example.0xff")
    }

    @Test fun ipv6MustAlreadyHaveCanonicalCompressionAndCase() {
        rejects("https://[0:0:0:0:0:0:0:1]", "https://[2001:0db8::1]", "https://[2001:DB8::1]",
            "https://[2001:db8:0:0:1::1]", "https://[fe80::1%25eth0]")
    }

    @Test fun urlSyntaxNormalizationsCannotReachStorage() {
        rejects("$origin/", "$origin/.", "$origin/a/..", "$origin?", "$origin#", "https://@control.example.com",
            "https://%63ontrol.example.com", "https://control.example.com\\", " $origin", "$origin\n")
    }

    @Test fun canonicalOriginsRetainExactResourceIdentity() {
        for (value in listOf(origin, "$origin:8443", "$origin:80", "https://127.0.0.1", "https://[::1]",
            "https://[2001:db8::1]:8443", "https://xn--bcher-kva.example", "https://control.example.com.")) {
            assertTrue(value, CloudflareOAuthConfig.validOrigin(value))
            val config = requireNotNull(CloudflareOAuthConfig.fromFields(value, key))
            assertEquals(value, config.publicOrigin)
            assertEquals("$value/mcp", config.serverUrl)
        }
    }

    @Test fun actualOriginChangesStillAllocateIndependentState() {
        val first = "00000000-0000-4000-8000-000000000001"
        val next = "00000000-0000-4000-8000-000000000002"
        fun config(value: String) = requireNotNull(CloudflareOAuthConfig.fromFields(value, key))
        val saved = StoredCloudflareOAuth(config(origin), first)
        assertEquals(first, StoredCloudflareOAuth.forCommit(config(origin), saved, false) { error("unexpected rotation") }.generation)
        for (value in listOf("$origin:8443", "https://other.example.com")) {
            assertEquals(next, StoredCloudflareOAuth.forCommit(config(value), saved, false) { next }.generation)
        }
        assertEquals(next, StoredCloudflareOAuth.forCommit(config(origin), saved, true) { next }.generation)
        assertEquals(first, saved.generation)
    }
}
