package dev.aicore.app.phone

import dev.aicore.app.phone.CloudflareConfigRejection.Reason
import dev.aicore.app.phone.CloudflareConfigRejection.Shape
import dev.aicore.app.phone.CloudflareInspection.Operation
import dev.aicore.app.phone.CloudflareInspection.Result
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

/** Actual cert parser and management operations; interceptors never call proceed(). */
class CloudflareCertificateSessionTest {
    private class Wire {
        val session = CloudflareCertificateSession.parse(pem())
        val requests = ArrayList<Request>()
        val answers = ArrayDeque<(Request) -> Response>()
        val api = CloudflareManagementClient(session, CloudflareManagementHttp(OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            check(answers.isNotEmpty()) { "Unexpected synthetic request" }
            answers.removeFirst()(chain.request())
        }.build()))
        fun answer(value: JSONObject, status: Int = 200, inspect: (Request) -> Unit = {}) {
            answers.add { request ->
                inspect(request)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("synthetic")
                    .body(value.toString().toResponseBody()).build()
            }
        }
        fun done() { assertTrue(answers.isEmpty()); session.close() }
    }

    @Test fun modernPinnedPemBindsAccountAndZoneWithoutExposingCredential() {
        val session = CloudflareCertificateSession.parse(pem())
        assertEquals(CloudflareCertificateBinding(ACCOUNT, ZONE), session.certificateBinding)
        assertFalse(session.toString().contains(TOKEN))
        session.close()
        failure(CloudflareFailure.Kind.LOGIN_REQUIRED) { session.access(CloudflareRequestScope()) }
    }

    @Test fun malformedLegacyDuplicateAndOversizeCertificatesAreRejected() {
        val valid = String(pem(), Charsets.US_ASCII)
        val invalid = listOf(
            ByteArray(0), ByteArray(CloudflareCertificateSession.MAX_CERTIFICATE_BYTES + 1),
            valid.replace("ARGO TUNNEL TOKEN", "PRIVATE KEY").toByteArray(),
            (valid + valid).toByteArray(),
            pem(JSONObject().put("accountID", ACCOUNT).put("zoneID", ZONE)),
            pem(fields().put("zoneID", "wrong")), pem(fields().put("apiToken", 42)),
            pem(fields().put("permissions", JSONArray().put("invented"))),
            pemText("{\"accountID\":\"$ACCOUNT\",\"accountID\":\"$OTHER\",\"zoneID\":\"$ZONE\",\"apiToken\":\"$TOKEN\"}"),
            pemText(fields().toString() + " trailing"),
        )
        for (bytes in invalid) {
            val error = failure(CloudflareFailure.Kind.INVALID_RESPONSE) { CloudflareCertificateSession.parse(bytes) }
            assertFalse(error.toString().contains(TOKEN)); assertNull(error.cause)
        }
    }

    @Test fun nonstandardEndpointCannotSilentlySendCertificateToGlobalApi() {
        for (endpoint in listOf("fed", "FED", "https://other.invalid"))
            failure(CloudflareFailure.Kind.UNSUPPORTED_REGION) { CloudflareCertificateSession.parse(pem(fields().put("endpoint", endpoint))) }
        CloudflareCertificateSession.parse(pem(fields().put("endpoint", ""))).close()
    }

    @Test fun selectionUsesOnlyExactZoneAndRejectsDifferentReturnedAccount() {
        val wire = Wire()
        wire.answer(envelope(zoneJson())) {
            assertEquals("/client/v4/zones/$ZONE", it.url.encodedPath)
            assertEquals("Bearer $TOKEN", it.header("Authorization"))
        }
        val selection = wire.api.certificateSelection(CloudflareRequestScope())
        assertEquals(ACCOUNT, selection.account.id); assertEquals(ZONE, selection.zone.id)
        assertEquals("example.invalid", selection.zone.name)
        wire.answer(envelope(zoneJson().put("account", JSONObject().put("id", OTHER).put("name", "Other"))))
        failure(CloudflareFailure.Kind.INVALID_RESPONSE) { wire.api.certificateSelection(CloudflareRequestScope()) }
        assertEquals(2, wire.requests.size); wire.done()
    }

    @Test fun accountEnumerationAndForeignResourceRequestsNeverReachHttp() {
        val wire = Wire()
        wire.answer(envelope(zoneJson()))
        assertEquals(1, wire.api.accounts(CloudflareRequestScope()).size)
        assertEquals("/client/v4/zones/$ZONE", wire.requests.single().url.encodedPath)
        failure(CloudflareFailure.Kind.PERMISSION) {
            wire.api.tunnels(CloudflareAccount(OTHER, "Other"), CloudflareRequestScope())
        }
        failure(CloudflareFailure.Kind.PERMISSION) {
            wire.session.authorize("DELETE", listOf("accounts", ACCOUNT, "cfd_tunnel", TUNNEL))
        }
        assertEquals(1, wire.requests.size); wire.done()
    }

    @Test fun eachDeniedEndpointNamesItsOwnCapabilityWithoutRetry() {
        val actions: List<Pair<CloudflareCapability, (Wire, CloudflareRequestScope) -> Unit>> = listOf(
            CloudflareCapability.ZONE_DETAILS to { w, c -> w.api.certificateSelection(c); Unit },
            CloudflareCapability.TUNNEL_LIST to { w, c -> w.api.tunnels(account(), c); Unit },
            CloudflareCapability.TUNNEL_CREATE to { w, c -> w.api.createTunnel(account(), "control-test", c); Unit },
            CloudflareCapability.TUNNEL_CONFIGURATION_READ to { w, c -> w.api.configuration(tunnel(), c); Unit },
            CloudflareCapability.TUNNEL_TOKEN to { w, c -> w.api.connectorToken(tunnel(), c); Unit },
            CloudflareCapability.DNS_READ to { w, c -> w.api.dns(zone(), HOST, c); Unit },
        )
        for ((capability, action) in actions) {
            val wire = Wire(); wire.answer(envelope(JSONObject()), 403)
            val error = failure(CloudflareFailure.Kind.CAPABILITY_UNAVAILABLE) { action(wire, CloudflareRequestScope()) }
            assertEquals(capability, error.capability); assertFalse(error.outcomeUnknown)
            assertEquals(1, wire.requests.size); wire.done()
        }
    }

    @Test fun successfulListDoesNotGrantConfigurationOrDnsWrite() {
        val wire = Wire(); val calls = CloudflareRequestScope()
        wire.answer(envelope(JSONArray().put(tunnelJson())))
        wire.answer(envelope(JSONArray()))
        wire.api.tunnels(account(), calls)
        wire.answer(envelope(tunnelJson()))
        val created = wire.api.createTunnel(account(), "control-test", calls)
        wire.answer(config(JSONObject()))
        wire.answer(envelope(JSONObject()), 403)
        val configure = failure(CloudflareFailure.Kind.CAPABILITY_UNAVAILABLE) {
            wire.api.configureCreated(created, HOST, SERVICE, calls)
        }
        assertEquals(CloudflareCapability.TUNNEL_CONFIGURATION_WRITE, configure.capability)
        wire.answer(envelope(JSONArray()))
        wire.answer(envelope(JSONObject()), 403)
        val dns = failure(CloudflareFailure.Kind.CAPABILITY_UNAVAILABLE) { wire.api.createDns(zone(), tunnel(), HOST, calls) }
        assertEquals(CloudflareCapability.DNS_CREATE, dns.capability)
        assertEquals(7, wire.requests.size); assertTrue(wire.requests.none { it.method == "DELETE" }); wire.done()
    }

    @Test fun metadataPageRetainsLocalsAnd33RemotesWithoutInspectingAny() {
        val wire = Wire()
        val ids = (1..33).map { "33333333-3333-4333-8333-${it.toString().padStart(12, '0')}" }
        val values = JSONArray().put(tunnelJson().put("config_src", "local"))
        ids.forEach { values.put(tunnelJson(it)) }
        wire.answer(envelope(values)) {
            assertEquals("1", it.url.queryParameter("page"))
            assertEquals("50", it.url.queryParameter("per_page"))
            assertEquals("false", it.url.queryParameter("is_deleted"))
        }
        val page = wire.api.tunnelsPage(account(), 1, CloudflareRequestScope())
        assertEquals(listOf(TUNNEL) + ids, page.items.map { it.id })
        assertEquals(ids, page.items.filter { it.remote }.map { it.id })
        assertFalse(page.complete); assertEquals(2, page.next)
        assertEquals(1, wire.requests.size)
        assertEquals("/client/v4/accounts/$ACCOUNT/cfd_tunnel", wire.requests.single().url.encodedPath)
        wire.done()
    }

    @Test fun localOnlyFullPageDoesNotDrainOrHideSecondPageRemote() {
        val wire = Wire()
        val values = JSONArray()
        (1..50).forEach { values.put(tunnelJson("33333333-3333-4333-8333-${it.toString().padStart(12, '0')}").put("config_src", "local")) }
        wire.answer(envelope(values))
        val first = wire.api.tunnelsPage(account(), 1, CloudflareRequestScope())
        assertEquals(50, first.items.size); assertTrue(first.items.none { it.remote })
        assertEquals(2, first.next); assertFalse(first.complete)
        assertEquals(1, wire.requests.size)
        wire.answer(envelope(JSONArray().put(tunnelJson()))) { assertEquals("2", it.url.queryParameter("page")) }
        val second = wire.api.tunnelsPage(account(), 2, CloudflareRequestScope())
        assertEquals(TUNNEL, second.items.single().id)
        assertFalse(second.complete); assertEquals(3, second.next)
        assertEquals(2, wire.requests.size)
        assertTrue(wire.requests.all { it.method == "GET" && it.url.encodedPath.endsWith("/cfd_tunnel") })
        wire.done()
    }

    @Test fun selectedInspectionReadsOnlyItsConfigurationAndDnsWithoutToken() {
        val wire = Wire()
        val outcomes = mutableListOf<CloudflareInspection>()
        wire.answer(envelope(zoneJson()))
        wire.answer(config(route()))
        wire.answer(envelope(JSONArray().put(dns())))
        wire.answer(envelope(JSONArray()))
        val checked = wire.api.inspectExisting(CloudflareAccountSelection(account(), zone()), tunnel(), SERVICE,
            CloudflareRequestScope()) { outcomes += it }!!
        assertEquals(TUNNEL, checked.choice.tunnel.id)
        assertEquals("https://$HOST", checked.choice.publicOrigin)
        assertEquals(dns().getString("id"), checked.dnsRecordId)
        assertEquals(CloudflareTunnelConfiguration(route().toString()).fingerprint(), checked.configurationFingerprint)
        assertEquals(listOf(CloudflareInspection(Operation.DNS_VALIDATION, Result.OK)), outcomes)
        assertEquals(listOf(
            "GET" to "/client/v4/zones/$ZONE",
            "GET" to "/client/v4/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/configurations",
            "GET" to "/client/v4/zones/$ZONE/dns_records",
            "GET" to "/client/v4/zones/$ZONE/dns_records",
        ), wire.requests.map { it.method to it.url.encodedPath })
        wire.done()
    }

    @Test fun selectedInspectionAcceptsEmptyFallbackOriginRequest() {
        val wire = Wire()
        val configuration = route()
        configuration.getJSONArray("ingress").getJSONObject(1).put("originRequest", JSONObject())
        wire.answer(envelope(zoneJson()))
        wire.answer(config(configuration))
        wire.answer(envelope(JSONArray().put(dns())))
        wire.answer(envelope(JSONArray()))
        val checked = wire.api.inspectExisting(CloudflareAccountSelection(account(), zone()), tunnel(), SERVICE, CloudflareRequestScope())
        assertEquals(CloudflareExistingChoice(tunnel(), HOST), checked?.choice)
        wire.done()
    }

    @Test fun selectedInspectionAcceptsOnlyExplicitlyDisabledWarpRouting() {
        fun disabledWarp() = JSONObject().put("enabled", false)
        fun routeWithDisabledWarp() = route().put("warp-routing", disabledWarp())
        val selection = CloudflareAccountSelection(account(), zone())
        val configGets = listOf("GET" to "/client/v4/zones/$ZONE",
            "GET" to "/client/v4/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/configurations")
        val dnsGet = "GET" to "/client/v4/zones/$ZONE/dns_records"
        val fingerprints = mutableListOf<String>()
        for (snapshot in listOf(routeWithDisabledWarp(), route())) {
            val wire = Wire()
            wire.answer(envelope(zoneJson()))
            wire.answer(config(snapshot))
            wire.answer(envelope(JSONArray().put(dns())))
            wire.answer(envelope(JSONArray()))
            val outcomes = mutableListOf<CloudflareInspection>()
            val inspected = wire.api.inspectExisting(selection, tunnel(), SERVICE, CloudflareRequestScope()) { outcomes += it }
            assertNotNull("disabled-only warp read-back or omission must reach DNS", inspected)
            assertEquals(HOST, inspected!!.choice.hostname)
            fingerprints += inspected.configurationFingerprint
            assertEquals(listOf(CloudflareInspection(Operation.DNS_VALIDATION, Result.OK)), outcomes)
            assertEquals(configGets + listOf(dnsGet, dnsGet), wire.requests.map { it.method to it.url.encodedPath })
            wire.done()
        }
        assertNotEquals("the real read-back shape still contributes to the fingerprint", fingerprints[0], fingerprints[1])
        assertFalse(CloudflareTunnelConfiguration(JSONObject().put("warp-routing", disabledWarp()).toString()).isEmpty())

        data class Rejection(val snapshot: JSONObject, val reason: Reason, val shapes: Set<Shape>)
        val invalidWarp: List<Any> = listOf(
            JSONObject().put("enabled", true), JSONObject().put("enabled", "false"), JSONObject().put("enabled", 0),
            JSONObject().put("enabled", JSONObject.NULL), JSONObject(), disabledWarp().put("connectTimeout", "1s"),
            JSONObject.NULL, JSONArray(), false, "false",
        )
        val rejected = invalidWarp.map {
            Rejection(route().put("warp-routing", it), Reason.GLOBAL_FIELDS, setOf(Shape.OTHER_GLOBAL_FIELDS))
        } + listOf(
            Rejection(routeWithDisabledWarp().put("unrecognized", false), Reason.GLOBAL_FIELDS,
                setOf(Shape.WARP_DISABLED_ONLY, Shape.OTHER_GLOBAL_FIELDS)),
            Rejection(routeWithDisabledWarp().put("originRequest", JSONObject().put("httpHostHeader", "unexpected")),
                Reason.GLOBAL_OPTIONS_NONEMPTY, setOf(Shape.WARP_DISABLED_ONLY)),
            Rejection(routeWithDisabledWarp().apply {
                getJSONArray("ingress").getJSONObject(0).put("path", "")
            }, Reason.PRIMARY_FIELDS, setOf(Shape.WARP_DISABLED_ONLY, Shape.PRIMARY_EMPTY_PATH)),
            Rejection(routeWithDisabledWarp().apply {
                getJSONArray("ingress").getJSONObject(0).put("service", "http://127.0.0.1:9999")
            }, Reason.PRIMARY_SERVICE_MISMATCH, setOf(Shape.WARP_DISABLED_ONLY)),
            Rejection(routeWithDisabledWarp().apply {
                getJSONArray("ingress").getJSONObject(1).put("hostname", "").put("path", "")
            }, Reason.FALLBACK_FIELDS, setOf(Shape.WARP_DISABLED_ONLY, Shape.FALLBACK_EMPTY_HOSTNAME, Shape.FALLBACK_EMPTY_PATH)),
        )
        for (case in rejected) {
            val wire = Wire()
            wire.answer(envelope(zoneJson()))
            wire.answer(config(case.snapshot))
            val outcomes = mutableListOf<CloudflareInspection>()
            assertNull(wire.api.inspectExisting(selection, tunnel(), SERVICE, CloudflareRequestScope()) { outcomes += it })
            assertEquals(CloudflareInspection(Operation.CONFIG_VALIDATION, Result.CONFIG_REJECTED,
                configRejection = CloudflareConfigRejection(case.reason, case.shapes)), outcomes.single())
            assertEquals(configGets, wire.requests.map { it.method to it.url.encodedPath })
            wire.done()
        }
    }

    @Test fun selectedInspectionRejectsNonemptyOrWrongTypeFallbackOriginRequest() {
        val selection = CloudflareAccountSelection(account(), zone())
        for (options in listOf(JSONObject().put("httpHostHeader", HOST), "{}", JSONArray(), JSONObject.NULL)) {
            val wire = Wire()
            val configuration = route()
            configuration.getJSONArray("ingress").getJSONObject(1).put("originRequest", options)
            wire.answer(envelope(zoneJson()))
            wire.answer(config(configuration))
            assertNull("fallback originRequest=$options", wire.api.inspectExisting(selection, tunnel(), SERVICE, CloudflareRequestScope()))
            wire.done()
        }
    }

    @Test fun selectedInspectionRejectsFallbackWithoutService() {
        val selection = CloudflareAccountSelection(account(), zone())
        for (fallback in listOf(JSONObject(), JSONObject().put("originRequest", JSONObject()))) {
            val wire = Wire()
            val configuration = route()
            configuration.getJSONArray("ingress").put(1, fallback)
            wire.answer(envelope(zoneJson()))
            wire.answer(config(configuration))
            assertNull("fallback=$fallback", wire.api.inspectExisting(selection, tunnel(), SERVICE, CloudflareRequestScope()))
            wire.done()
        }
    }

    @Test fun selectedInspectionDoesNotTreatDifferentIngressOrDnsAsCompatible() {
        val wire = Wire()
        val selection = CloudflareAccountSelection(account(), zone())
        val outcomes = mutableListOf<CloudflareInspection>()
        wire.answer(envelope(zoneJson()))
        val unrelated = route().apply { getJSONArray("ingress").getJSONObject(0).put("service", "http://127.0.0.1:9999") }
        wire.answer(config(unrelated))
        assertNull(wire.api.inspectExisting(selection, tunnel(), SERVICE, CloudflareRequestScope()) { outcomes += it })
        assertEquals(listOf(CloudflareInspection(Operation.CONFIG_VALIDATION, Result.CONFIG_REJECTED,
            configRejection = CloudflareConfigRejection(Reason.PRIMARY_SERVICE_MISMATCH))), outcomes)
        assertEquals(2, wire.requests.size)
        val cases = listOf(
            JSONArray() to Result.DNS_MISSING,
            JSONArray().put(dns()).put(dns().put("id", OTHER)) to Result.DNS_AMBIGUOUS,
            JSONArray().put(dns().put("content", "$SECOND.cfargotunnel.com")) to Result.DNS_MISMATCH,
        )
        for ((records, result) in cases) {
            val start = wire.requests.size
            outcomes.clear()
            wire.answer(envelope(zoneJson()))
            wire.answer(config(route()))
            wire.answer(envelope(records))
            if (records.length() != 0) wire.answer(envelope(JSONArray()))
            assertNull(wire.api.inspectExisting(selection, tunnel(), SERVICE, CloudflareRequestScope()) { outcomes += it })
            assertEquals(listOf(CloudflareInspection(Operation.DNS_VALIDATION, result)), outcomes)
            assertEquals(if (records.length() == 0) 3 else 4, wire.requests.size - start)
        }
        assertTrue(wire.requests.all { it.method == "GET" && !it.url.encodedPath.endsWith("/token") })
        wire.done()
    }

    @Test fun selectedInspectionDistinguishesReadFailuresWithoutFollowup() {
        val cases = listOf(
            Triple(Operation.ZONE_GET, 401, CloudflareFailure.Kind.LOGIN_REQUIRED),
            Triple(Operation.CONFIG_GET, 503, CloudflareFailure.Kind.HTTP),
            Triple(Operation.DNS_GET, 429, CloudflareFailure.Kind.RATE_LIMITED),
        )
        val paths = listOf("/client/v4/zones/$ZONE", "/client/v4/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/configurations",
            "/client/v4/zones/$ZONE/dns_records")
        for ((index, test) in cases.withIndex()) {
            val (operation, status, kind) = test
            val wire = Wire()
            val outcomes = mutableListOf<CloudflareInspection>()
            if (index > 0) wire.answer(envelope(zoneJson()))
            if (index > 1) wire.answer(config(route()))
            wire.answer(envelope(JSONObject()), status)
            val error = failure(kind) {
                wire.api.inspectExisting(CloudflareAccountSelection(account(), zone()), tunnel(), SERVICE,
                    CloudflareRequestScope()) {
                    outcomes += it
                    error("synthetic diagnostic callback failure")
                }
            }
            assertEquals(status, error.status)
            assertEquals(listOf(CloudflareInspection(operation, Result.FAILED, kind, status)), outcomes)
            assertEquals(paths.take(index + 1).map { "GET" to it },
                wire.requests.map { it.method to it.url.encodedPath })
            wire.done()
        }
    }

    @Test fun selectedInspectionExplainsRejectedConfigWithoutExposingSnapshot() {
        data class Rejection(val snapshot: JSONObject, val reason: Reason, val invalidResponse: Boolean = false,
            val shapes: Set<Shape> = emptySet())

        fun primary(change: (JSONObject) -> Unit) =
            route().apply { change(getJSONArray("ingress").getJSONObject(0)) }
        fun fallback(change: (JSONObject) -> Unit) =
            route().apply { change(getJSONArray("ingress").getJSONObject(1)) }

        val canary = "private-snapshot-canary"
        val compound = route().apply {
            put("warp-routing", JSONObject().put("enabled", false))
            put("unknown-global-$canary", canary)
            getJSONArray("ingress").getJSONObject(0).put("path", "").put("unknown-primary-$canary", canary)
            getJSONArray("ingress").getJSONObject(1).put("hostname", "").put("path", "")
                .put("unknown-fallback-$canary", canary)
        }
        val cases = listOf(
            Rejection(JSONObject(), Reason.INGRESS_MISSING_OR_NOT_ARRAY),
            Rejection(JSONObject().put("ingress", canary), Reason.INGRESS_MISSING_OR_NOT_ARRAY),
            Rejection(JSONObject().put("ingress", JSONArray().put(canary)), Reason.PRIMARY_RULE_MISSING_OR_NOT_OBJECT),
            Rejection(primary { it.remove("hostname") }, Reason.PRIMARY_HOSTNAME_MISSING_OR_NOT_STRING),
            Rejection(primary { it.put("hostname", "BAD_$canary") }, Reason.PRIMARY_HOSTNAME_INVALID),
            Rejection(primary { it.put("hostname", "private-other.invalid") }, Reason.PRIMARY_HOSTNAME_OUTSIDE_ZONE),
            Rejection(compound, Reason.GLOBAL_FIELDS, shapes = setOf(Shape.WARP_DISABLED_ONLY, Shape.PRIMARY_EMPTY_PATH,
                Shape.FALLBACK_EMPTY_HOSTNAME, Shape.FALLBACK_EMPTY_PATH, Shape.OTHER_GLOBAL_FIELDS,
                Shape.OTHER_PRIMARY_FIELDS, Shape.OTHER_FALLBACK_FIELDS)),
            Rejection(route().put("warp-routing", JSONObject().put("enabled", "false")), Reason.GLOBAL_FIELDS,
                shapes = setOf(Shape.OTHER_GLOBAL_FIELDS)),
            Rejection(route().put("warp-routing", JSONObject().put("enabled", false).put("extra-$canary", canary)),
                Reason.GLOBAL_FIELDS, shapes = setOf(Shape.OTHER_GLOBAL_FIELDS)),
            Rejection(route().put("originRequest", JSONArray()), Reason.GLOBAL_OPTIONS_NOT_OBJECT, invalidResponse = true),
            Rejection(route().put("originRequest", JSONObject().put("private-option", canary)), Reason.GLOBAL_OPTIONS_NONEMPTY),
            Rejection(route().apply { getJSONArray("ingress").put(JSONObject()) }, Reason.INGRESS_RULE_COUNT),
            Rejection(primary { it.put("path", "") }.apply { getJSONArray("ingress").put(1, canary) },
                Reason.FALLBACK_NOT_OBJECT, invalidResponse = true, shapes = setOf(Shape.PRIMARY_EMPTY_PATH)),
            Rejection(primary { it.put("path", "") }, Reason.PRIMARY_FIELDS, shapes = setOf(Shape.PRIMARY_EMPTY_PATH)),
            Rejection(primary { it.put("path", JSONObject.NULL) }, Reason.PRIMARY_FIELDS,
                shapes = setOf(Shape.OTHER_PRIMARY_FIELDS)),
            Rejection(primary { it.put("service", JSONArray()) }, Reason.PRIMARY_SERVICE_MALFORMED, invalidResponse = true),
            Rejection(primary { it.put("service", "http://127.0.0.1:9999") }, Reason.PRIMARY_SERVICE_MISMATCH),
            Rejection(primary { it.put("originRequest", canary) }, Reason.PRIMARY_OPTIONS_NOT_OBJECT, invalidResponse = true),
            Rejection(primary { it.getJSONObject("originRequest").put("unknown-$canary", canary) }, Reason.PRIMARY_OPTIONS_FIELDS),
            Rejection(primary { it.getJSONObject("originRequest").put("httpHostHeader", JSONArray()) },
                Reason.PRIMARY_HOST_HEADER_MALFORMED, invalidResponse = true),
            Rejection(primary { it.getJSONObject("originRequest").put("httpHostHeader", canary) }, Reason.PRIMARY_HOST_HEADER_MISMATCH),
            Rejection(fallback { it.put("hostname", "").put("path", "") }, Reason.FALLBACK_FIELDS,
                shapes = setOf(Shape.FALLBACK_EMPTY_HOSTNAME, Shape.FALLBACK_EMPTY_PATH)),
            Rejection(fallback { it.put("hostname", false).put("path", " ") }, Reason.FALLBACK_FIELDS,
                shapes = setOf(Shape.OTHER_FALLBACK_FIELDS)),
            Rejection(fallback { it.remove("service") }, Reason.FALLBACK_SERVICE_MISMATCH),
            Rejection(fallback { it.put("originRequest", canary) }, Reason.FALLBACK_OPTIONS_NOT_OBJECT),
            Rejection(fallback { it.put("originRequest", JSONObject().put("private-option", canary)) }, Reason.FALLBACK_OPTIONS_NONEMPTY),
        )
        val selection = CloudflareAccountSelection(account(), zone())
        val expectedGets = listOf("GET" to "/client/v4/zones/$ZONE",
            "GET" to "/client/v4/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/configurations")
        for (case in cases) {
            val wire = Wire()
            wire.answer(envelope(zoneJson()))
            wire.answer(config(case.snapshot))
            val outcomes = mutableListOf<CloudflareInspection>()
            val inspect = {
                wire.api.inspectExisting(selection, tunnel(), SERVICE, CloudflareRequestScope()) { outcomes += it }
            }
            val expectedResult = if (case.invalidResponse) Result.FAILED else Result.CONFIG_REJECTED
            val expectedFailure = if (case.invalidResponse) CloudflareFailure.Kind.INVALID_RESPONSE else null
            if (expectedFailure == null) assertNull(inspect())
            else assertNull(failure(expectedFailure) { inspect() }.status)
            assertEquals(CloudflareInspection(Operation.CONFIG_VALIDATION, expectedResult, expectedFailure,
                configRejection = CloudflareConfigRejection(case.reason, case.shapes)), outcomes.single())
            val message = TunnelIncidentLog.NamedLogin.Inspection(outcomes.single()).message()
            val failureMessage = if (case.invalidResponse) " failure=invalid_response" else ""
            val shapeMessage = if (case.shapes.isEmpty()) "" else
                case.shapes.joinToString(",", prefix = " config_shape=") { it.name.lowercase() }
            assertEquals("stage=named-setup-inspect operation=config_validation result=" + expectedResult.name.lowercase() +
                failureMessage + " config_reason=" + case.reason.name.lowercase() + shapeMessage, message)
            assertEquals(expectedGets, wire.requests.map { it.method to it.url.encodedPath })
            wire.done()
        }

        val wire = Wire()
        wire.answer(envelope(zoneJson()))
        wire.answer(envelope(JSONObject().put("config", canary)))
        val outcomes = mutableListOf<CloudflareInspection>()
        failure(CloudflareFailure.Kind.INVALID_RESPONSE) {
            wire.api.inspectExisting(selection, tunnel(), SERVICE, CloudflareRequestScope()) { outcomes += it }
        }
        assertEquals(CloudflareInspection(Operation.CONFIG_GET, Result.FAILED, CloudflareFailure.Kind.INVALID_RESPONSE),
            outcomes.single())
        assertEquals(expectedGets, wire.requests.map { it.method to it.url.encodedPath })
        wire.done()
    }

    @Test fun metadataRejectsDuplicatesOversizeAndInvalidPaginationWithoutFollowup() {
        val invalid = listOf(
            envelope(JSONArray().put(tunnelJson()).put(tunnelJson())),
            envelope(JSONArray().apply { repeat(51) { put(tunnelJson()) } }),
            envelope(JSONArray().put(tunnelJson())).put("result_info", JSONObject().put("page", 2)),
            envelope(JSONArray().put(tunnelJson())).put("result_info", JSONObject().put("per_page", 51)),
            envelope(JSONArray().put(tunnelJson())).put("result_info", JSONObject().put("total_count", -1)),
            envelope(JSONArray().put(tunnelJson())).put("result_info", "not-an-object"),
        )
        for (value in invalid) {
            val wire = Wire(); wire.answer(value)
            failure(CloudflareFailure.Kind.INVALID_RESPONSE) { wire.api.tunnelsPage(account(), 1, CloudflareRequestScope()) }
            assertEquals(1, wire.requests.size); wire.done()
        }
    }

    @Test fun finalNonemptyPageIsLimitedNotCompleteAndEnumerationNeverReturnsPartial() {
        for (size in listOf(1, 50)) {
            val wire = Wire()
            val values = JSONArray().apply { (1..size).forEach {
                put(tunnelJson("33333333-3333-4333-8333-${it.toString().padStart(12, '0')}"))
            } }
            wire.answer(envelope(values))
            val page = wire.api.tunnelsPage(account(), 100, CloudflareRequestScope())
            assertNull(page.next); assertFalse(page.complete)
            failure(CloudflareFailure.Kind.INVALID_RESPONSE) { wire.api.tunnelsPage(account(), 101, CloudflareRequestScope()) }
            assertEquals(1, wire.requests.size); wire.done()
        }
        val wire = Wire()
        repeat(100) { index -> wire.answer(envelope(JSONArray().put(
            tunnelJson("33333333-3333-4333-8333-${(index + 1).toString().padStart(12, '0')}")))) {
            assertEquals("${index + 1}", it.url.queryParameter("page"))
        } }
        failure(CloudflareFailure.Kind.RESPONSE_TOO_LARGE) { wire.api.tunnels(account(), CloudflareRequestScope()) }
        assertEquals(100, wire.requests.size); wire.done()
    }

    @Test fun filteredCountsNeverTerminateShortMetadataPagesOrLimitUnfilteredTotals() {
        for (count in listOf(1000, 6000)) {
            val wire = Wire()
            wire.answer(envelope(JSONArray().put(tunnelJson())).put("result_info", JSONObject()
                .put("page", 1).put("per_page", 50).put("total_pages", 1).put("total_count", count)))
            val first = wire.api.tunnelsPage(account(), 1, CloudflareRequestScope())
            assertFalse(first.complete); assertEquals(2, first.next)
            assertEquals(1, wire.requests.size) // No automatic next metadata request.
            wire.done()
        }
        for (pages in listOf(0, 1)) for (count in listOf(0, 6000)) {
            val wire = Wire()
            wire.answer(envelope(JSONArray()).put("result_info", JSONObject()
                .put("page", 1).put("total_pages", pages).put("total_count", count)))
            val empty = wire.api.tunnelsPage(account(), 1, CloudflareRequestScope())
            assertTrue(empty.complete); assertTrue(empty.items.isEmpty()); assertNull(empty.next)
            assertEquals(1, wire.requests.size); wire.done()
        }
    }

    @Test fun sharedDnsPaginationUsesReturnedArraysNotUnfilteredCounts() {
        for (hasRecord in listOf(false, true)) {
            val wire = Wire()
            if (hasRecord) wire.answer(envelope(JSONArray().put(dns())).put("result_info", JSONObject()
                .put("page", 1).put("total_count", 6000).put("total_pages", 1)))
            wire.answer(envelope(JSONArray()).put("result_info", JSONObject().put("total_count", 6000))) {
                assertEquals(if (hasRecord) "2" else "1", it.url.queryParameter("page"))
            }
            assertEquals(if (hasRecord) 1 else 0, wire.api.dns(zone(), HOST, CloudflareRequestScope()).size)
            assertEquals(if (hasRecord) 2 else 1, wire.requests.size); wire.done()
        }
    }

    @Test fun cancelledOrForeignMetadataRequestNeverReachesHttp() {
        val wire = Wire()
        val scope = CloudflareRequestScope().also { it.cancel() }
        failure(CloudflareFailure.Kind.CANCELLED) { wire.api.tunnelsPage(account(), 1, scope) }
        failure(CloudflareFailure.Kind.PERMISSION) { wire.api.tunnelsPage(CloudflareAccount(OTHER, "Other"), 1, CloudflareRequestScope()) }
        assertTrue(wire.requests.isEmpty()); wire.done()
    }

    @Test fun closeCancelsObtainedScopesAndPreventsFurtherCredentialUse() {
        val wire = Wire(); val calls = CloudflareRequestScope()
        wire.answer(envelope(zoneJson())) { wire.session.close() }
        failure(CloudflareFailure.Kind.CANCELLED) { wire.api.certificateSelection(calls) }
        assertTrue(calls.cancelled)
        failure(CloudflareFailure.Kind.LOGIN_REQUIRED) { wire.api.tunnels(account(), CloudflareRequestScope()) }
        assertEquals(1, wire.requests.size); wire.done()
    }

    @Test fun generatedProposalIsOnlyAZoneBoundSuggestion() {
        val wire = Wire(); val selection = CloudflareAccountSelection(account(), zone())
        val first = wire.api.suggestNewConnection(selection); val second = wire.api.suggestNewConnection(selection)
        assertTrue(first.tunnelName.matches(Regex("control-[0-9a-f]{12}")))
        assertEquals(first.tunnelName + ".example.invalid", first.hostname)
        assertNotEquals(first.hostname, second.hostname)
        assertTrue(wire.requests.isEmpty()); wire.done()
    }

    companion object {
        internal const val ACCOUNT = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        private const val OTHER = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        internal const val ZONE = "cccccccccccccccccccccccccccccccc"
        private const val TUNNEL = "11111111-2222-4333-8444-555555555555"
        private const val SECOND = "22222222-2222-4333-8444-555555555555"
        private const val HOST = "control-test.example.invalid"
        private const val SERVICE = "http://127.0.0.1:18888"
        private const val TOKEN = "synthetic-account-certificate-token"
        private fun fields() = JSONObject().put("accountID", ACCOUNT).put("zoneID", ZONE).put("apiToken", TOKEN)
        internal fun pem(value: JSONObject = fields()) = pemText(value.toString())
        private fun pemText(value: String): ByteArray = ("-----BEGIN ARGO TUNNEL TOKEN-----\n" +
            Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8)).chunked(64).joinToString("\n") +
            "\n-----END ARGO TUNNEL TOKEN-----\n").toByteArray(Charsets.US_ASCII)
        private fun account() = CloudflareAccount(ACCOUNT, "Synthetic account")
        private fun zone() = CloudflareZone(ACCOUNT, ZONE, "example.invalid")
        private fun tunnel() = CloudflareTunnel(ACCOUNT, TUNNEL, "control-test", true)
        private fun zoneJson() = JSONObject().put("id", ZONE).put("name", "example.invalid").put("status", "active")
            .put("account", JSONObject().put("id", ACCOUNT).put("name", "Synthetic account"))
        private fun tunnelJson(id: String = TUNNEL) = JSONObject().put("id", id).put("account_tag", ACCOUNT)
            .put("name", "control-test").put("config_src", "cloudflare").put("deleted_at", JSONObject.NULL)
        private fun route() = JSONObject().put("ingress", JSONArray().put(JSONObject().put("hostname", HOST)
            .put("service", SERVICE).put("originRequest", JSONObject().put("httpHostHeader", "127.0.0.1:18888")))
            .put(JSONObject().put("service", "http_status:404")))
        private fun dns() = JSONObject().put("id", "dddddddddddddddddddddddddddddddd").put("zone_id", ZONE)
            .put("name", HOST).put("type", "CNAME").put("content", "$TUNNEL.cfargotunnel.com").put("proxied", true)
        private fun config(value: JSONObject, id: String = TUNNEL) = envelope(JSONObject().put("account_id", ACCOUNT).put("tunnel_id", id).put("config", value))
        private fun envelope(value: Any) = JSONObject().put("success", true).put("result", value)
        private fun failure(kind: CloudflareFailure.Kind, body: () -> Unit): CloudflareFailure {
            val error = assertThrows(CloudflareFailure::class.java) { body() }
            assertEquals(kind, error.kind); return error
        }
    }
}
