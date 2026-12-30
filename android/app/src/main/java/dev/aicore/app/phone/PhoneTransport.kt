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
    private val advisoryClient = lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE).cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS).apply {
                if (origin.host in setOf("127.0.0.1", "[::1]")) proxy(Proxy.NO_PROXY)
            }.build()
    }

    // This transport belongs to exactly one PhoneSession. Retire only its
    // advisory call/pool/dispatcher; the ordinary disconnect still uses post().
    fun retireWake() {
        val client = synchronized(advisoryLock) {
            if (advisoryRetired) return
            advisoryRetired = true
            if (!advisoryClient.isInitialized()) return
            advisoryClient.value
        }
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    fun waitForWake(session: String, revision: Long, complete: (Result<Long>) -> Unit): () -> Unit {
        require(session.matches(Regex("[0-9a-f]{32}")) && revision >= 0)
        val payload = JSONObject().put("session", session).put("revision", revision)
        val request = Request.Builder().url(origin.resolve("/phone/wait").toString())
            .header("Authorization", "Bearer $bearer")
            .post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        // Enqueue and retire are one exact lifetime fence; no async wait or
        // callback occurs under this lock.
        val callback = object : Callback {
            override fun onFailure(call: Call, e: IOException) = complete(Result.failure(e))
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
                            check(bytes.size() + count <= 256) { "Invalid advisory wake response." }
                            bytes.write(chunk, 0, count)
                        }
                        val reply = JSONObject(bytes.toString("UTF-8"))
                        check(reply.length() == 1)
                        checkNotNull(reply.exactWakeNumber("revision"))
                    }
                }
                complete(result)
            }
        }
        val call = synchronized(advisoryLock) {
            check(!advisoryRetired)
            advisoryClient.value.newCall(request).also { it.enqueue(callback) }
        }
        return { call.cancel() }
    }

    fun post(path: String, session: String? = null, id: String? = null, outcome: String? = null, content: JSONObject? = null,
        contentKey: String = "snapshot", targets: Set<String>? = null, appControl: Boolean = false,
        processModes: Set<String> = emptySet(), processGeneration: Long? = null,
        appControlSuspended: Boolean = false, appControlEpoch: Long? = null,
        processObservations: JSONArray? = null, commandAdmission: String? = null,
        cdpBackend: PhoneBrowserSelection? = null, userRequestsSupported: Boolean? = null,
        processStartFailure: ProcessStartFailure? = null, processIoFailure: ProcessIoFailure? = null,
        scriptHistoryLimit: Int? = null, browserPackages: List<String>? = null, selectedBrowserReady: Boolean = false, fileRoutes: PhoneFileRoutes? = null): JSONObject {
        val payload = JSONObject().apply {
            put("session", session); put("id", id); put("outcome", outcome); put(contentKey, content)
            if (fileRoutes != null) put("file_routes", fileRoutes.json())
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
                })
            if (userRequestsSupported != null) put("user_requests_supported", userRequestsSupported)
        }.toString().toByteArray(Charsets.UTF_8)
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
            return JSONObject(raw)
        } finally {
            connection.disconnect()
        }
    }
}
