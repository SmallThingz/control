package dev.aicore.app.phone

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal class PhoneHttpFailure(val code: Int) : Exception("Bridge returned HTTP $code.")

/** One foreground pairing. Never persist or redirect the bearer. */
internal class PhoneTransport(address: String, private val bearer: String) {
    private val origin = (try { URI(address.trim()) } catch (_: java.net.URISyntaxException) {
        throw IllegalArgumentException("Enter a valid bridge origin.")
    }).also { uri ->
        val loopback = uri.scheme == "http" && uri.host in setOf("127.0.0.1", "[::1]")
        require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null &&
            uri.path.orEmpty() in setOf("", "/") && (uri.scheme == "https" || loopback)) {
            "Enter an HTTPS origin or an HTTP loopback address."
        }
        require(bearer.matches(Regex("[0-9a-f]{64}"))) { "Enter the 64-character lowercase hexadecimal pairing token." }
    }

    // Existing OkHttp dependency provides real independent cancellable calls;
    // no blocking the serial effect-bearing pairing transport worker.
    private val advisoryLock = Any()
    private var advisoryRetired = false
    private var waitCall: Call? = null
    private var heartbeatCall: Call? = null
    private class LeaseObserver(val session: String, val now: () -> Long, val accepted: (Long) -> Unit)
    private var leaseObserver: LeaseObserver? = null
    private val advisoryClient = lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE).cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(PHONE_TRANSPORT_LEASE_MS + PHONE_HTTP_CALL_BUDGET_MS, TimeUnit.MILLISECONDS)
            .callTimeout(PHONE_TRANSPORT_LEASE_MS + PHONE_HTTP_CALL_BUDGET_MS, TimeUnit.MILLISECONDS).apply {
                if (origin.host in setOf("127.0.0.1", "[::1]")) proxy(Proxy.NO_PROXY)
            }.build()
    }

    // This transport belongs to exactly one PhoneSession. Retire only its
    // advisory call/pool/dispatcher; the ordinary disconnect still uses post().
    fun retireWake() {
        val client = synchronized(advisoryLock) {
            if (advisoryRetired) return
            advisoryRetired = true
            leaseObserver = null
            waitCall = null
            heartbeatCall = null
            if (!advisoryClient.isInitialized()) return
            advisoryClient.value
        }
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    /** Install exact owner only after validated pairing. Ordinary ACKs renew
     * the same native transport lease, so avoid extra heartbeat traffic. */
    fun observeLease(session: String, now: () -> Long, accepted: (Long) -> Unit) {
        synchronized(advisoryLock) {
            check(!advisoryRetired && leaseObserver == null)
            leaseObserver = LeaseObserver(session, now, accepted)
        }
    }

    private fun <T> asyncPost(path: String, payload: JSONObject, timeoutMs: Long,
        parse: (JSONObject) -> T, complete: (Result<T>) -> Unit): () -> Unit {
        val heartbeat = path == "heartbeat"
        val request = Request.Builder().url(origin.resolve("/phone/$path").toString())
            .header("Authorization", "Bearer $bearer")
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        fun finish(call: Call, result: Result<T>) {
            val owned = synchronized(advisoryLock) {
                val current = if (heartbeat) heartbeatCall else waitCall
                if (current !== call) false else {
                    if (heartbeat) heartbeatCall = null else waitCall = null
                    !advisoryRetired
                }
            }
            if (owned) complete(result)
        }
        val callback = object : Callback {
            override fun onFailure(call: Call, e: IOException) = finish(call, Result.failure(e))
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw PhoneHttpFailure(it.code)
                        val body = checkNotNull(it.body).byteStream()
                        val bytes = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(128)
                        while (true) {
                            val count = body.read(chunk)
                            if (count < 0) break
                            check(bytes.size() + count <= 256) { "Invalid bridge advisory response." }
                            bytes.write(chunk, 0, count)
                        }
                        parse(JSONObject(bytes.toString("UTF-8")))
                    }
                }
                finish(call, result)
            }
        }
        val call = synchronized(advisoryLock) {
            check(!advisoryRetired)
            check(if (heartbeat) heartbeatCall == null else waitCall == null)
            advisoryClient.value.newCall(request).also { call ->
                call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
                if (heartbeat) heartbeatCall = call else waitCall = call
                try { call.enqueue(callback) } catch (failure: Exception) {
                    if (heartbeat) heartbeatCall = null else waitCall = null
                    throw failure
                }
            }
        }
        return { call.cancel() }
    }

    fun waitForWake(session: String, revision: Long,
        now: () -> Long = { System.nanoTime() / 1_000_000L },
        complete: (Result<PhoneWakeNotice>) -> Unit): () -> Unit {
        require(session.matches(Regex("[0-9a-f]{32}")) && revision >= 0)
        val started = now()
        return asyncPost("wait", JSONObject().put("session", session).put("revision", revision),
            PHONE_TRANSPORT_LEASE_MS + PHONE_HTTP_CALL_BUDGET_MS, { reply ->
                check(reply.keys().asSequence().all { it == "revision" || it == "facts_request_id" ||
                    it == "reclaim_due" || it == "idle_wait_ms" })
                PhoneWakeNotice.parse(reply, "revision").also { notice ->
                    notice.idleWaitMs?.let { idle ->
                        // Local elapsed time includes actual network and wait.
                        // One millisecond allows integer clock rounding only.
                        check(notice.revision == revision && now() - started + 1 >= idle)
                    }
                }
            }, complete)
    }

    fun heartbeat(session: String, now: () -> Long, complete: (Result<PhoneLeaseAck>) -> Unit): () -> Unit {
        require(session.matches(Regex("[0-9a-f]{32}")))
        val sentAt = now()
        return asyncPost("heartbeat", JSONObject().put("session", session), PHONE_HTTP_CALL_BUDGET_MS, { reply ->
            check(reply.length() == 2 && reply.exactWakeNumber("lease_ms") == PHONE_TRANSPORT_LEASE_MS)
            val remaining = checkNotNull(reply.exactWakeNumber("remaining_ms")?.takeIf { it in 1..PHONE_TRANSPORT_LEASE_MS })
            PhoneLeaseAck(sentAt, remaining)
        }, complete)
    }

    fun post(path: String, session: String? = null, id: String? = null, outcome: String? = null, content: JSONObject? = null,
        contentKey: String = "snapshot", targets: Set<String>? = null, appControl: Boolean = false,
        processModes: Set<String> = emptySet(), processGeneration: Long? = null,
        appControlSuspended: Boolean = false, appControlEpoch: Long? = null,
        processObservations: JSONArray? = null, commandAdmission: String? = null,
        cdpBackend: PhoneBrowserSelection? = null, userRequestsSupported: Boolean? = null,
        processStartFailure: ProcessStartFailure? = null, processIoFailure: ProcessIoFailure? = null,
        scriptHistoryLimit: Int? = null, browserPackages: List<String>? = null, selectedBrowserReady: Boolean = false, fileRoutes: PhoneFileRoutes? = null,
        claimFileRoutes: PhoneFileRoutes? = null, factsRequestId: Long? = null,
        browserReadinessOnly: Boolean = false, factsUnavailable: Boolean = false): JSONObject {
        require(!browserReadinessOnly || cdpBackend != null && browserPackages == null)
        require(claimFileRoutes == null || path == "claim" && session != null && id != null && fileRoutes == null)
        require(!factsUnavailable || path == "poll" && session != null && fileRoutes == null)
        require(factsRequestId == null || path == "poll" && session != null && factsRequestId > 0 &&
            (factsUnavailable || fileRoutes != null && commandAdmission != null))
        val payload = JSONObject().apply {
            put("session", session); put("id", id); put("outcome", outcome); put(contentKey, content)
            if (fileRoutes != null) put("file_routes", fileRoutes.json())
            if (claimFileRoutes != null) put("claim_file_routes", claimFileRoutes.json())
            if (factsRequestId != null) put("facts_request_id", factsRequestId)
            if (factsUnavailable) put("facts_unavailable", true)
            if (targets != null) put("targets", JSONArray(targets.toList()))
            if (scriptHistoryLimit != null) put("script_history_limit", scriptHistoryLimit)
            if (appControl) put("app_control", true)
            if (appControlSuspended) put("app_control_suspended", true)
            if (appControlEpoch != null) put("app_control_epoch", appControlEpoch)
            if (processModes.isNotEmpty()) put("process_modes", JSONArray(processModes.toList()))
            if (processGeneration != null) put("process_generation", processGeneration)
            if (processStartFailure != null) put("process_start_failure", processStartFailure.wire)
            if (processIoFailure != null) put("process_io_failure", processIoFailure.json())
            if (processObservations != null) put("process_observations", processObservations)
            if (commandAdmission != null) put("command_admission", commandAdmission)
            if (cdpBackend != null) put("cdp_backend", JSONObject()
                .put("package_name", cdpBackend.packageName).put("revision", cdpBackend.revision).apply {
                    if (browserPackages != null) put("catalog", JSONObject().put("built_in", cdpBackend.builtInAvailable)
                        .put("selected_ready", selectedBrowserReady).put("packages", JSONArray(browserPackages)))
                    else if (browserReadinessOnly) put("readiness", JSONObject().put("built_in", cdpBackend.builtInAvailable)
                        .put("selected_ready", selectedBrowserReady))
                })
            if (userRequestsSupported != null) put("user_requests_supported", userRequestsSupported)
        }.toString().toByteArray(Charsets.UTF_8)
        val observer = synchronized(advisoryLock) {
            leaseObserver?.takeIf { it.session == session && path != "disconnect" }
        }
        val sampledAt = observer?.now?.invoke()
        val url = origin.resolve("/phone/$path").toURL()
        val connection = (if (origin.host in setOf("127.0.0.1", "[::1]")) url.openConnection(Proxy.NO_PROXY)
            else url.openConnection()) as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = if (path == "targets") 1000 else 5000
            connection.readTimeout = if (path == "targets") 1000 else 15000
            connection.useCaches = false
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $bearer")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            val code = connection.responseCode
            if (code !in 200..299) throw PhoneHttpFailure(code)
            val raw = connection.inputStream.use { stream ->
                val bytes = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(2048)
                val limit = if (path == "poll") PhoneFiles.inputBytes else 16384
                while (true) {
                    val count = stream.read(chunk)
                    if (count == -1) break
                    check(bytes.size() + count <= limit) { "Bridge response too large." }
                    bytes.write(chunk, 0, count)
                }
                bytes.toString("UTF-8")
            }
            val reply = JSONObject(raw)
            if (observer != null && sampledAt != null &&
                synchronized(advisoryLock) { !advisoryRetired && leaseObserver === observer }) {
                observer.accepted(sampledAt)
            }
            return reply
        } finally {
            connection.disconnect()
        }
    }
}
