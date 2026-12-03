package dev.aicore.app.phone.browser

import java.io.Closeable
import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/** An origin and port from the current snapshot and approved viewer lease. No app-supplied URLs. */
internal class DrawingAppBackend(
    origin: BrowserAppOrigin,
    private val policy: BrowserAppNetworkBackend,
    private val admitted: () -> Boolean,
) {
    private val originHeader = origin.entry.removeSuffix("/")

    /** The callback may run on the network thread. Closing cancels both phases of this one submission. */
    fun submit(values: Map<String, String>, done: (Result<String>) -> Unit): Closeable {
        val authority = requireNotNull(policy.authority)
        val uri = URI("http://$authority/action")
        require(policy.permits(uri) && values.size <= DrawingAppSpec.MAX_INPUTS)
        val form = FormBody.Builder().apply {
            for ((id, value) in values) {
                require(inputId.matches(id) && value.length <= DrawingAppSpec.MAX_TEXT && '\u0000' !in value)
                add(id, value)
            }
        }.build()
        require(form.contentLength() <= MAX_FORM_BYTES)
        val request = Request.Builder().url(uri.toString()).header("Origin", originHeader)
        val preflight = request.method("OPTIONS", null).header("Access-Control-Request-Method", "POST").build()
        val action = request.removeHeader("Access-Control-Request-Method").post(object : RequestBody() {
            override fun contentType() = form.contentType()
            override fun contentLength() = form.contentLength()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) = form.writeTo(sink)
        }).build()

        val submission = Submission(admitted)
        client.dispatcher.executorService.execute {
            val outcome = try {
                submission.execute(preflight).use { response ->
                    requireAllowed(response)
                    if (response.headers("Access-Control-Allow-Methods").flatMap { it.split(',') }
                            .none { it.trim() == "POST" }) throw IOException("POST was not allowed")
                }
                val result = submission.execute(action).use { response ->
                    requireAllowed(response)
                    val body = response.body
                    val media = body.contentType()
                    if (media?.type != "text" || media.subtype != "plain") throw IOException("Expected plain text")
                    val source = body.source()
                    if (source.request(MAX_RESULT_BYTES + 1L)) throw IOException("Action result too large")
                    source.readByteArray().decodeToString(throwOnInvalidSequence = true)
                }
                Result.success(result)
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            if (!submission.closed) done(outcome)
        }
        return submission
    }

    private fun requireAllowed(response: Response) {
        if (!response.isSuccessful || response.headers("Access-Control-Allow-Origin") != listOf(originHeader)) {
            throw IOException("Backend declined the origin or request")
        }
    }

    private class Submission(private val admitted: () -> Boolean) : Closeable {
        @Volatile var closed = false
            private set
        private var active: Call? = null

        fun execute(request: Request): Response {
            val call = synchronized(this) {
                if (closed || !admitted()) throw IOException("App is no longer admitted")
                client.newCall(request).also { active = it }
            }
            return call.execute()
        }

        @Synchronized override fun close() {
            closed = true
            active?.cancel()
        }
    }

    private companion object {
        const val MAX_FORM_BYTES = 64 * 1024
        const val MAX_RESULT_BYTES = 16 * 1024
        val inputId = Regex("[A-Za-z][A-Za-z0-9_]{0,63}")
        val client by lazy {
            OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .cookieJar(CookieJar.NO_COOKIES)
                .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(10, TimeUnit.SECONDS).build()
        }
    }
}
