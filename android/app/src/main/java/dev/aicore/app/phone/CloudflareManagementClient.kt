package dev.aicore.app.phone

import dev.aicore.app.phone.CloudflareConfigRejection.Reason
import dev.aicore.app.phone.CloudflareConfigRejection.Shape
import dev.aicore.app.phone.CloudflareInspection.Operation
import dev.aicore.app.phone.CloudflareInspection.Result
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class CloudflareFailure(val kind: Kind, val status: Int? = null,
    val outcomeUnknown: Boolean = false, val capability: CloudflareCapability? = null) : IOException("Cloudflare setup: ${kind.name}") {
    enum class Kind { CALLBACK, EXPIRED_LOGIN, DENIED, CANCELLED, LOGIN_REQUIRED, PERMISSION,
        HTTP, RATE_LIMITED, CONFLICT, INVALID_RESPONSE, RESPONSE_TOO_LARGE, INCOMPATIBLE, TRANSPORT, LOCAL_PERSISTENCE,
        CAPABILITY_UNAVAILABLE, UNSUPPORTED_REGION }
}

/** One concrete setup operation owns its active HTTP call and cancellation. */
internal class CloudflareRequestScope {
    private val stopped = AtomicBoolean()
    private val active = AtomicReference<Call?>()
    val cancelled get() = stopped.get()
    fun cancel() { stopped.set(true); active.get()?.cancel() }
    fun check() { if (cancelled) throw CloudflareFailure(CloudflareFailure.Kind.CANCELLED) }
    internal fun enter(call: Call) {
        check()
        kotlin.check(active.compareAndSet(null, call)) { "One HTTP call per setup operation" }
        if (cancelled) { call.cancel(); active.compareAndSet(call, null); check() }
    }
    internal fun leave(call: Call) { active.compareAndSet(call, null) }
}

internal inline fun <T> cloudflareResponse(block: () -> T): T = try { block() }
catch (_: JSONException) { throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE) }
catch (_: IllegalArgumentException) { throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE) }

/** The server already accepted a create; malformed returned IDs cannot erase that effect. */
private inline fun <T> cloudflareCreatedResponse(block: () -> T): T = try { cloudflareResponse(block) }
catch (failure: CloudflareFailure) { throw CloudflareFailure(failure.kind, failure.status, outcomeUnknown = true) }

/** Fixed production origins. Inject an OkHttp interceptor for synthetic HTTP controls,
 * never alternate endpoints. No response bodies, Authorization or callback codes in errors.
 */
internal class CloudflareManagementHttp(client: OkHttpClient = OkHttpClient()) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS).build()

    fun oauth(url: HttpUrl, body: RequestBody, scope: CloudflareRequestScope): JSONObject {
        require(url.toString() == "https://dash.cloudflare.com/oauth2/token")
        return request(Request.Builder().url(url).post(body).build(), scope, 64 * 1024, true)
    }

    fun api(method: String, segments: List<String>, query: Map<String, String>, body: JSONObject?,
        access: CloudflareSecret, scope: CloudflareRequestScope): JSONObject {
        val url = API.newBuilder().apply {
            segments.forEach(::addPathSegment)
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val request = Request.Builder().url(url).header("Authorization", "Bearer ${access.value()}")
            .header("Accept", "application/json")
            .method(method, body?.toString()?.toRequestBody(JSON)).build()
        val envelope = request(request, scope, 1024 * 1024, method != "GET")
        if (envelope.opt("success") !is Boolean)
            throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE, outcomeUnknown = method != "GET")
        if (envelope.opt("success") != true) throw CloudflareFailure(CloudflareFailure.Kind.HTTP)
        return envelope
    }

    private fun request(request: Request, scope: CloudflareRequestScope, limit: Int, mutation: Boolean): JSONObject {
        val call = http.newCall(request)
        scope.enter(call)
        try {
            return call.execute().use { response ->
                if (!response.isSuccessful) {
                    val kind = when (response.code) {
                        401 -> CloudflareFailure.Kind.LOGIN_REQUIRED
                        403 -> CloudflareFailure.Kind.PERMISSION
                        409 -> CloudflareFailure.Kind.CONFLICT
                        429 -> CloudflareFailure.Kind.RATE_LIMITED
                        else -> CloudflareFailure.Kind.HTTP
                    }
                    throw CloudflareFailure(kind, response.code, mutation && (response.code >= 500 || response.code == 408))
                }
                val body = response.body
                if (body.contentLength() > limit) throw CloudflareFailure(CloudflareFailure.Kind.RESPONSE_TOO_LARGE,
                    outcomeUnknown = mutation)
                val bytes = ByteArray(limit + 1)
                var size = 0
                body.byteStream().use { input ->
                    while (size < bytes.size) {
                        scope.check()
                        val count = input.read(bytes, size, bytes.size - size)
                        if (count < 0) break
                        if (count == 0) throw CloudflareFailure(CloudflareFailure.Kind.TRANSPORT, outcomeUnknown = mutation)
                        size += count
                    }
                }
                if (size > limit) throw CloudflareFailure(CloudflareFailure.Kind.RESPONSE_TOO_LARGE, outcomeUnknown = mutation)
                scope.check()
                try { JSONObject(String(bytes, 0, size, Charsets.UTF_8)) }
                catch (_: JSONException) { throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE, outcomeUnknown = mutation) }
                finally { bytes.fill(0) }
            }
        } catch (failure: CloudflareFailure) {
            if (mutation && failure.kind == CloudflareFailure.Kind.CANCELLED)
                throw CloudflareFailure(failure.kind, outcomeUnknown = true)
            throw failure
        } catch (_: IOException) {
            throw CloudflareFailure(if (scope.cancelled) CloudflareFailure.Kind.CANCELLED else CloudflareFailure.Kind.TRANSPORT,
                outcomeUnknown = mutation)
        } finally { scope.leave(call) }
    }

    companion object {
        private val API = "https://api.cloudflare.com/client/v4/".toHttpUrl()
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

internal data class CloudflareAccount(val id: String, val name: String) {
    init { require(cloudflareId(id)); require(name.length in 1..512) }
}
internal data class CloudflareZone(val accountId: String, val id: String, val name: String) {
    init { require(cloudflareId(accountId) && cloudflareId(id) && cloudflareHostname(name)) }
}
internal data class CloudflareTunnel(val accountId: String, val id: String, val name: String, val remote: Boolean) {
    init { require(cloudflareId(accountId) && cloudflareTunnelId(id)); require(name.length in 1..256) }
}
internal data class CloudflareDnsRecord(val zoneId: String, val id: String, val hostname: String,
    val type: String, val target: String, val proxied: Boolean)
internal data class CloudflareAccountSelection(val account: CloudflareAccount, val zone: CloudflareZone)
internal data class CloudflareExistingChoice(val tunnel: CloudflareTunnel, val hostname: String) {
    val publicOrigin: String get() = "https://$hostname"
}
internal data class CloudflareTunnelPage(val accountId: String, val number: Int,
    val items: List<CloudflareTunnel>, val next: Int?, val complete: Boolean)
internal data class CloudflareInspectedChoice(val selection: CloudflareAccountSelection,
    val choice: CloudflareExistingChoice, val configurationFingerprint: String, val dnsRecordId: String)

internal data class CloudflareInspection(
    val operation: Operation,
    val result: Result,
    val failure: CloudflareFailure.Kind? = null,
    val httpStatus: Int? = null,
    val configRejection: CloudflareConfigRejection? = null,
) {
    enum class Operation { ZONE_GET, CONFIG_GET, CONFIG_VALIDATION, DNS_GET, DNS_VALIDATION }
    enum class Result { OK, FAILED, UNEXPECTED, CONFIG_REJECTED, DNS_MISSING, DNS_AMBIGUOUS, DNS_MISMATCH }
}

internal data class CloudflareConfigRejection(val reason: Reason, val shapes: Set<Shape> = emptySet()) {
    enum class Reason {
        SNAPSHOT_MALFORMED, INGRESS_MISSING_OR_NOT_ARRAY, PRIMARY_RULE_MISSING_OR_NOT_OBJECT,
        PRIMARY_HOSTNAME_MISSING_OR_NOT_STRING, PRIMARY_HOSTNAME_INVALID, PRIMARY_HOSTNAME_OUTSIDE_ZONE,
        GLOBAL_FIELDS, GLOBAL_OPTIONS_NOT_OBJECT, GLOBAL_OPTIONS_NONEMPTY, INGRESS_RULE_COUNT, FALLBACK_NOT_OBJECT,
        PRIMARY_FIELDS, PRIMARY_SERVICE_MALFORMED, PRIMARY_SERVICE_MISMATCH, PRIMARY_OPTIONS_NOT_OBJECT,
        PRIMARY_OPTIONS_FIELDS, PRIMARY_HOST_HEADER_MALFORMED, PRIMARY_HOST_HEADER_MISMATCH, FALLBACK_FIELDS,
        FALLBACK_SERVICE_MISMATCH, FALLBACK_OPTIONS_NOT_OBJECT, FALLBACK_OPTIONS_NONEMPTY, UNCLASSIFIED,
    }

    enum class Shape {
        WARP_DISABLED_ONLY, PRIMARY_EMPTY_PATH, FALLBACK_EMPTY_HOSTNAME, FALLBACK_EMPTY_PATH,
        OTHER_GLOBAL_FIELDS, OTHER_PRIMARY_FIELDS, OTHER_FALLBACK_FIELDS,
    }
}

internal data class CloudflareNewConnection(val tunnelName: String, val hostname: String) {
    val publicOrigin: String get() = "https://$hostname"
}

internal fun cloudflareId(value: String) = value.matches(Regex("[0-9a-f]{32}"))
internal fun cloudflareTunnelId(value: String) = value.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
internal fun cloudflareHostname(value: String) = value.length in 1..253 && value.split('.').all {
    it.length in 1..63 && it.matches(Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))
}
private fun JSONObject.fieldNames() = keys().asSequence().toSet()

/** Snapshot is immutable to callers. Existing configuration is inspected, never rewritten. */
internal class CloudflareTunnelConfiguration internal constructor(private val source: String) {
    fun isEmpty(): Boolean = cloudflareResponse {
        val config = JSONObject(source)
        config.length() == 0 || (config.fieldNames() == setOf("ingress") && config.getJSONArray("ingress").length() == 0)
    }
    fun compatible(hostname: String, service: String): Boolean = cloudflareResponse {
        val config = JSONObject(source)
        if (config.hasUnexpectedGlobalFields() ||
            (config.has("originRequest") && config.getJSONObject("originRequest").length() != 0)) return@cloudflareResponse false
        val rules = config.optJSONArray("ingress") ?: return@cloudflareResponse false
        if (rules.length() != 2) return@cloudflareResponse false
        val route = rules.getJSONObject(0)
        val fallback = rules.getJSONObject(1)
        route.fieldNames() == setOf("hostname", "service", "originRequest") &&
            route.getString("hostname") == hostname && route.getString("service") == service &&
            route.getJSONObject("originRequest").let {
                it.fieldNames() == setOf("httpHostHeader") && it.getString("httpHostHeader") == service.removePrefix("http://")
            } && fallback.fieldNames().all { it in setOf("service", "originRequest") } &&
            fallback.opt("service") == "http_status:404" &&
            // Cloudflare may serialize an empty per-rule options object. It adds no
            // override, unlike nonempty settings or a malformed value.
            (!fallback.has("originRequest") || fallback.optJSONObject("originRequest")?.length() == 0)
    }
    fun compatibleHostname(zone: CloudflareZone, service: String): String? = cloudflareResponse {
        val route = JSONObject(source).optJSONArray("ingress")?.optJSONObject(0) ?: return@cloudflareResponse null
        val hostname = route.opt("hostname") as? String ?: return@cloudflareResponse null
        if (!cloudflareHostname(hostname) || (hostname != zone.name && !hostname.endsWith(".${zone.name}"))) return@cloudflareResponse null
        hostname.takeIf { compatible(it, service) }
    }

    /** Called only for an already rejected inspect snapshot. Never decides compatibility. */
    fun describeRejection(zone: CloudflareZone, service: String): CloudflareConfigRejection {
        val config = try { JSONObject(source) } catch (_: JSONException) {
            return CloudflareConfigRejection(Reason.SNAPSHOT_MALFORMED)
        }
        val rules = config.optJSONArray("ingress")
        val route = rules?.optJSONObject(0)
        val fallback = rules?.optJSONObject(1)
        val reason = rejectionReason(config, rules, route, fallback, zone, service)
        val shapes = buildSet {
            val primaryEmptyPath = route?.opt("path") == ""
            val fallbackEmptyHostname = fallback?.opt("hostname") == ""
            val fallbackEmptyPath = fallback?.opt("path") == ""
            if (config.hasDisabledOnlyWarpRouting()) add(Shape.WARP_DISABLED_ONLY)
            if (primaryEmptyPath) add(Shape.PRIMARY_EMPTY_PATH)
            if (fallbackEmptyHostname) add(Shape.FALLBACK_EMPTY_HOSTNAME)
            if (fallbackEmptyPath) add(Shape.FALLBACK_EMPTY_PATH)
            if (config.hasUnexpectedGlobalFields()) add(Shape.OTHER_GLOBAL_FIELDS)
            if (route?.fieldNames()?.any {
                    it !in setOf("hostname", "service", "originRequest") && !(it == "path" && primaryEmptyPath)
                } == true) add(Shape.OTHER_PRIMARY_FIELDS)
            if (fallback?.fieldNames()?.any {
                    it !in setOf("service", "originRequest") && !(it == "hostname" && fallbackEmptyHostname) &&
                        !(it == "path" && fallbackEmptyPath)
                } == true) add(Shape.OTHER_FALLBACK_FIELDS)
        }
        return CloudflareConfigRejection(reason, shapes)
    }

    private fun rejectionReason(config: JSONObject, rules: JSONArray?, route: JSONObject?, fallback: JSONObject?,
        zone: CloudflareZone, service: String): Reason {
        if (rules == null) return Reason.INGRESS_MISSING_OR_NOT_ARRAY
        if (route == null) return Reason.PRIMARY_RULE_MISSING_OR_NOT_OBJECT
        val hostname = route.opt("hostname") as? String ?: return Reason.PRIMARY_HOSTNAME_MISSING_OR_NOT_STRING
        if (!cloudflareHostname(hostname)) return Reason.PRIMARY_HOSTNAME_INVALID
        if (hostname != zone.name && !hostname.endsWith("." + zone.name)) return Reason.PRIMARY_HOSTNAME_OUTSIDE_ZONE
        if (config.hasUnexpectedGlobalFields()) return Reason.GLOBAL_FIELDS
        if (config.has("originRequest")) {
            val options = config.optJSONObject("originRequest") ?: return Reason.GLOBAL_OPTIONS_NOT_OBJECT
            if (options.length() != 0) return Reason.GLOBAL_OPTIONS_NONEMPTY
        }
        if (rules.length() != 2) return Reason.INGRESS_RULE_COUNT
        // The original validator gets both rule objects before checking any primary fields.
        if (fallback == null) return Reason.FALLBACK_NOT_OBJECT
        if (route.fieldNames() != setOf("hostname", "service", "originRequest")) return Reason.PRIMARY_FIELDS
        // The original hostname comparison uses the string just extracted from this same rule.
        val configuredService = route.inspectedString("service") ?: return Reason.PRIMARY_SERVICE_MALFORMED
        if (configuredService != service) return Reason.PRIMARY_SERVICE_MISMATCH
        val primaryOptions = route.optJSONObject("originRequest") ?: return Reason.PRIMARY_OPTIONS_NOT_OBJECT
        if (primaryOptions.fieldNames() != setOf("httpHostHeader")) return Reason.PRIMARY_OPTIONS_FIELDS
        val hostHeader = primaryOptions.inspectedString("httpHostHeader") ?: return Reason.PRIMARY_HOST_HEADER_MALFORMED
        if (hostHeader != service.removePrefix("http://")) return Reason.PRIMARY_HOST_HEADER_MISMATCH
        if (fallback.fieldNames().any { it !in setOf("service", "originRequest") }) return Reason.FALLBACK_FIELDS
        if (fallback.opt("service") != "http_status:404") return Reason.FALLBACK_SERVICE_MISMATCH
        if (fallback.has("originRequest")) {
            val options = fallback.optJSONObject("originRequest") ?: return Reason.FALLBACK_OPTIONS_NOT_OBJECT
            if (options.length() != 0) return Reason.FALLBACK_OPTIONS_NONEMPTY
        }
        return Reason.UNCLASSIFIED
    }

    private fun JSONObject.inspectedString(key: String): String? =
        try { getString(key) } catch (_: JSONException) { null }

    private fun JSONObject.hasUnexpectedGlobalFields(): Boolean =
        fieldNames().any { it !in setOf("ingress", "originRequest", "warp-routing") } ||
            (has("warp-routing") && !hasDisabledOnlyWarpRouting())

    // This exact read-back shape leaves the pinned connector's warp options at their omitted defaults.
    private fun JSONObject.hasDisabledOnlyWarpRouting(): Boolean =
        optJSONObject("warp-routing")?.let { it.fieldNames() == setOf("enabled") && it.opt("enabled") == false } == true

    fun fingerprint(): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(canonical(JSONObject(source)).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun canonical(value: Any): String = when (value) {
        is JSONObject -> value.fieldNames().sorted().joinToString(",", "{", "}") {
            JSONObject.quote(it) + ":" + canonical(value.get(it))
        }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }
}

/** Concrete Cloudflare v4 named-tunnel operations. No delete or arbitrary endpoint API. */
internal class CloudflareManagementClient(
    private val session: CloudflareManagementAuth,
    private val http: CloudflareManagementHttp = CloudflareManagementHttp(),
) {
    /** Only a successful create response mints this capability. A prefix never does. */
    internal class CreatedTunnel private constructor(val tunnel: CloudflareTunnel) {
        companion object { internal fun returned(tunnel: CloudflareTunnel) = CreatedTunnel(tunnel) }
    }

    /** Certificate selection uses one exact zone GET, never /accounts or /zones enumeration.
     * Zone Details officially accepts DNS Read/Write (among other permissions), unlike
     * Account Read enumeration. Its account identity must match the browser-issued cert.
     * https://developers.cloudflare.com/api/resources/zones/methods/get/
     */
    fun certificateSelection(calls: CloudflareRequestScope): CloudflareAccountSelection = cloudflareResponse {
        val bound = session.certificateBinding ?: throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
        val zone = api("GET", listOf("zones", bound.zoneId), calls).getJSONObject("result")
        require(zone.getString("id") == bound.zoneId && zone.getString("status") == "active")
        val account = zone.getJSONObject("account")
        require(account.getString("id") == bound.accountId)
        CloudflareAccountSelection(CloudflareAccount(bound.accountId, account.getString("name")),
            CloudflareZone(bound.accountId, bound.zoneId, zone.getString("name")))
    }

    fun accounts(calls: CloudflareRequestScope): List<CloudflareAccount> =
        if (session.certificateBinding != null) listOf(certificateSelection(calls).account)
        else pages(listOf("accounts"), emptyMap(), calls) {
            CloudflareAccount(it.getString("id"), it.getString("name"))
        }.also { unique(it.map(CloudflareAccount::id)) }

    fun tunnels(account: CloudflareAccount, calls: CloudflareRequestScope): List<CloudflareTunnel> =
        pages(listOf("accounts", account.id, "cfd_tunnel"), mapOf("is_deleted" to "false"), calls) { tunnel(account, it) }
            .also { unique(it.map(CloudflareTunnel::id)) }

    /** Exactly one metadata request. Continuation describes the unfiltered page, including
     * local tunnels. No configuration, DNS, token, journal or automatic next-page work.
     */
    fun tunnelsPage(account: CloudflareAccount, number: Int, calls: CloudflareRequestScope): CloudflareTunnelPage = cloudflareResponse {
        require(number in 1..100)
        val envelope = api("GET", listOf("accounts", account.id, "cfd_tunnel"), calls,
            query = mapOf("is_deleted" to "false", "page" to "$number", "per_page" to "50"))
        val values = envelope.getJSONArray("result")
        val end = pageEnd(envelope, number, values.length())
        val items = (0 until values.length()).map { tunnel(account, values.getJSONObject(it)) }
        unique(items.map(CloudflareTunnel::id))
        calls.check()
        CloudflareTunnelPage(account.id, number, items, if (!end && number < 100) number + 1 else null, end)
    }

    /** A metadata row is not ready. Inspect only the selected identity; failures stay typed
     * and null means a successfully inspected but incompatible configuration/DNS binding.
     */
    fun inspectExisting(selection: CloudflareAccountSelection, tunnel: CloudflareTunnel,
        loopbackOrigin: String, calls: CloudflareRequestScope,
        observe: (CloudflareInspection) -> Unit = {}): CloudflareInspectedChoice? {
        requireLoopbackService(loopbackOrigin)
        require(tunnel.accountId == selection.account.id && tunnel.remote)
        var operation = Operation.ZONE_GET
        var validationRejection: CloudflareConfigRejection? = null
        fun observed(result: Result, failure: CloudflareFailure? = null) {
            runCatching { observe(CloudflareInspection(operation, result, failure?.kind, failure?.status, validationRejection)) }
        }
        try {
            verifySelection(selection.account, selection.zone, calls)
            calls.check()
            operation = Operation.CONFIG_GET
            val config = configuration(tunnel, calls)
            operation = Operation.CONFIG_VALIDATION
            fun describeRejection() = runCatching { config.describeRejection(selection.zone, loopbackOrigin) }.getOrNull()
            val hostname = try {
                config.compatibleHostname(selection.zone, loopbackOrigin)
            } catch (failure: CloudflareFailure) {
                if (failure.kind == CloudflareFailure.Kind.INVALID_RESPONSE) validationRejection = describeRejection()
                throw failure
            }
            if (hostname == null) {
                validationRejection = describeRejection()
                observed(Result.CONFIG_REJECTED)
                return null
            }
            operation = Operation.DNS_GET
            val records = dns(selection.zone, hostname, calls)
            operation = Operation.DNS_VALIDATION
            val dns = records.singleOrNull()
            if (dns == null) {
                observed(if (records.isEmpty()) Result.DNS_MISSING else Result.DNS_AMBIGUOUS)
                return null
            }
            if (dns.type != "CNAME" || !dns.proxied || dns.target != "${tunnel.id}.cfargotunnel.com") {
                observed(Result.DNS_MISMATCH)
                return null
            }
            calls.check()
            operation = Operation.CONFIG_VALIDATION
            val inspected = CloudflareInspectedChoice(selection, CloudflareExistingChoice(tunnel, hostname),
                config.fingerprint(), dns.id)
            operation = Operation.DNS_VALIDATION
            observed(Result.OK)
            return inspected
        } catch (failure: CloudflareFailure) {
            observed(Result.FAILED, failure)
            throw failure
        } catch (failure: Throwable) {
            observed(Result.UNEXPECTED)
            throw failure
        }
    }

    fun zones(account: CloudflareAccount, calls: CloudflareRequestScope): List<CloudflareZone> =
        if (session.certificateBinding != null) {
            require(account.id == session.certificateBinding?.accountId)
            listOf(certificateSelection(calls).zone)
        } else pages(listOf("zones"), mapOf("account.id" to account.id, "status" to "active"), calls) {
            require(it.getJSONObject("account").getString("id") == account.id)
            CloudflareZone(account.id, it.getString("id"), it.getString("name"))
        }.also { unique(it.map(CloudflareZone::id)) }

    internal fun verifySelection(account: CloudflareAccount, zone: CloudflareZone, calls: CloudflareRequestScope) {
        val matches = if (session.certificateBinding != null) {
            val selected = certificateSelection(calls)
            selected.account.id == account.id && selected.zone == zone
        } else accounts(calls).any { it.id == account.id } && zones(account, calls).any { it == zone }
        if (!matches) throw CloudflareFailure(CloudflareFailure.Kind.PERMISSION)
    }

    /** User confirms this proposal; create() still checks DNS and handles name conflicts.
     * The prefix is a label, never proof of ownership or authority to delete/adopt.
     */
    fun suggestNewConnection(selection: CloudflareAccountSelection): CloudflareNewConnection {
        require(selection.zone.accountId == selection.account.id)
        val name = "control-" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
        val hostname = "$name.${selection.zone.name}"
        if (!cloudflareHostname(hostname)) throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
        return CloudflareNewConnection(name, hostname)
    }

    fun createTunnel(account: CloudflareAccount, name: String, calls: CloudflareRequestScope): CreatedTunnel {
        require(name.length in 1..256 && name.none(Char::isISOControl))
        val response = api("POST", listOf("accounts", account.id, "cfd_tunnel"), calls,
            JSONObject().put("name", name).put("config_src", "cloudflare"))
        return cloudflareCreatedResponse {
            val returned = tunnel(account, response.getJSONObject("result"))
            require(returned.remote && returned.name == name)
            CreatedTunnel.returned(returned)
        }
    }

    fun configuration(tunnel: CloudflareTunnel, calls: CloudflareRequestScope): CloudflareTunnelConfiguration = cloudflareResponse {
        val result = api("GET", path(tunnel) + "configurations", calls).getJSONObject("result")
        require(!result.has("account_id") || result.getString("account_id") == tunnel.accountId)
        require(!result.has("tunnel_id") || result.getString("tunnel_id") == tunnel.id)
        CloudflareTunnelConfiguration(if (result.isNull("config")) "{}" else result.getJSONObject("config").toString())
    }

    fun connectorToken(tunnel: CloudflareTunnel, calls: CloudflareRequestScope): CloudflareSecret = cloudflareResponse {
        require(tunnel.remote)
        CloudflareSecret.of(api("GET", path(tunnel) + "token", calls).getString("result"))
    }

    fun configureCreated(created: CreatedTunnel, hostname: String, service: String, calls: CloudflareRequestScope) {
        require(cloudflareHostname(hostname)); requireLoopbackService(service)
        if (!configuration(created.tunnel, calls).isEmpty()) throw CloudflareFailure(CloudflareFailure.Kind.CONFLICT)
        val route = JSONObject().put("hostname", hostname).put("service", service)
            .put("originRequest", JSONObject().put("httpHostHeader", service.removePrefix("http://")))
        val config = JSONObject().put("ingress", JSONArray().put(route).put(JSONObject().put("service", "http_status:404")))
        api("PUT", path(created.tunnel) + "configurations", calls, JSONObject().put("config", config))
        try {
            if (!configuration(created.tunnel, calls).compatible(hostname, service))
                throw CloudflareFailure(CloudflareFailure.Kind.CONFLICT)
        } catch (failure: Exception) {
            // PUT succeeded. A failed verification GET does not undo that write,
            // even when the GET's own transport reports no mutation uncertainty.
            val typed = failure as? CloudflareFailure
            throw CloudflareFailure(typed?.kind ?: CloudflareFailure.Kind.INVALID_RESPONSE,
                typed?.status, outcomeUnknown = true, capability = typed?.capability)
        }
    }

    fun dns(zone: CloudflareZone, hostname: String, calls: CloudflareRequestScope): List<CloudflareDnsRecord> {
        requireHostnameInZone(zone, hostname)
        return pages(listOf("zones", zone.id, "dns_records"), mapOf("name" to hostname), calls) {
            dnsRecord(zone, hostname, it)
        }.also { unique(it.map(CloudflareDnsRecord::id)) }
    }

    fun createDns(zone: CloudflareZone, tunnel: CloudflareTunnel, hostname: String, calls: CloudflareRequestScope): CloudflareDnsRecord {
        require(zone.accountId == tunnel.accountId); requireHostnameInZone(zone, hostname)
        if (dns(zone, hostname, calls).isNotEmpty()) throw CloudflareFailure(CloudflareFailure.Kind.CONFLICT)
        val body = JSONObject().put("type", "CNAME").put("name", hostname)
            .put("content", "${tunnel.id}.cfargotunnel.com").put("proxied", true).put("ttl", 1)
        val response = api("POST", listOf("zones", zone.id, "dns_records"), calls, body)
        return cloudflareCreatedResponse {
            dnsRecord(zone, hostname, response.getJSONObject("result"))
                .also { require(it.type == "CNAME" && it.target == "${tunnel.id}.cfargotunnel.com" && it.proxied) }
        }
    }

    private fun dnsRecord(zone: CloudflareZone, hostname: String, value: JSONObject): CloudflareDnsRecord {
        require(value.getString("name") == hostname)
        require(!value.has("zone_id") || value.getString("zone_id") == zone.id)
        val id = value.getString("id"); require(cloudflareId(id))
        return CloudflareDnsRecord(zone.id, id, hostname, value.getString("type"), value.getString("content"), value.optBoolean("proxied", false))
    }
    private fun tunnel(account: CloudflareAccount, value: JSONObject): CloudflareTunnel {
        require(!value.has("account_tag") || value.getString("account_tag") == account.id)
        require(value.isNull("deleted_at"))
        val source = value.getString("config_src"); require(source == "cloudflare" || source == "local")
        return CloudflareTunnel(account.id, value.getString("id"), value.getString("name"), source == "cloudflare")
    }
    private fun path(tunnel: CloudflareTunnel) = listOf("accounts", tunnel.accountId, "cfd_tunnel", tunnel.id)
    private fun unique(ids: List<String>) { if (ids.toSet().size != ids.size) throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE) }
    private fun api(method: String, path: List<String>, calls: CloudflareRequestScope, body: JSONObject? = null,
        query: Map<String, String> = emptyMap()): JSONObject {
        val capability = session.authorize(method, path)
        return try { http.api(method, path, query, body, session.access(calls), calls) }
        catch (failure: CloudflareFailure) {
            // Certificate contents do not promise endpoint grants. A denied read/write
            // is terminal for this operation; never infer permission from tunnel listing.
            if (capability != null && failure.kind == CloudflareFailure.Kind.PERMISSION)
                throw CloudflareFailure(CloudflareFailure.Kind.CAPABILITY_UNAVAILABLE, failure.status,
                    failure.outcomeUnknown, capability)
            throw failure
        }
    }

    private fun <T> pages(path: List<String>, query: Map<String, String>, calls: CloudflareRequestScope, read: (JSONObject) -> T): List<T> = cloudflareResponse {
        val result = ArrayList<T>()
        for (page in 1..100) {
            val envelope = api("GET", path, calls, query = query + mapOf("page" to "$page", "per_page" to "50"))
            val values = envelope.getJSONArray("result")
            val end = pageEnd(envelope, page, values.length())
            for (i in 0 until values.length()) result += read(values.getJSONObject(i))
            if (end) return@cloudflareResponse result
        }
        throw CloudflareFailure(CloudflareFailure.Kind.RESPONSE_TOO_LARGE)
    }

    /** Shared with the existing confirm-time enumerator; no widened page/response budget. */
    private fun pageEnd(envelope: JSONObject, page: Int, size: Int): Boolean {
        require(size <= 50)
        val info = envelope.optJSONObject("result_info")
        require(!envelope.has("result_info") || info != null)
        if (info != null) {
            require(!info.has("page") || info.getInt("page") == page)
            require(!info.has("per_page") || info.getInt("per_page") == 50)
        }
        // Counts can describe unfiltered results. Like V4PagePaginationArray, only an
        // empty returned array establishes exhaustion; a short page still has a next page.
        if (info?.has("total_count") == true) require(info.getLong("total_count") >= 0)
        if (info?.has("total_pages") == true) require(info.getLong("total_pages") >= 0)
        return size == 0
    }
    companion object {
        fun requireHostnameInZone(zone: CloudflareZone, hostname: String) {
            require(cloudflareHostname(hostname) && (hostname == zone.name || hostname.endsWith(".${zone.name}")))
        }
        fun requireLoopbackService(service: String) {
            val url = service.toHttpUrl()
            require(url.scheme == "http" && url.host == "127.0.0.1" && url.port in 1024..65535 &&
                url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null &&
                url.encodedPath == "/" && "$service/" == url.toString())
        }
    }
}
