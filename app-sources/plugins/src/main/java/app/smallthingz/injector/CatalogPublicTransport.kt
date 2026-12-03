package app.smallthingz.injector

import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

/** One anonymous representation. Neither JVM credential handlers nor cookies participate. */
internal object CatalogPublicTransport {
    internal val client = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            val retry = response.header("Retry-After")
            // OkHttp still repeats 503 with a zero delay. It has no future deadline for our scheduler.
            if (response.code == 503 && !retry.isNullOrEmpty() && retry.all { it == '0' })
                response.newBuilder().removeHeader("Retry-After").build()
            else response
        }
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    // Changes to the values or absence of these fields require a new cache namespace.
    private val invariantFields = setOf("accept", "accept-encoding", "user-agent", "authorization",
        "cookie", "origin", "x-requested-with", "x-github-api-version", "x-github-otp")

    fun supportsVary(value: String?) = value.isNullOrBlank() || value.split(',').all {
        it.trim().lowercase(Locale.ROOT) in invariantFields
    }

    fun get(uri: URI, headers: Map<String, String> = emptyMap()): Response =
        client.newCall(request(uri, headers)).execute()

    // A status alone cannot distinguish a permission denial from GitHub's secondary limit.
    // Carry only the classification beyond this function. Ignore large, malformed or non-JSON errors.
    internal fun isSecondaryRateLimit(uri: URI, response: Response): Boolean {
        if (!uri.host.equals("api.github.com", true) || uri.port !in listOf(-1, 443) ||
            !uri.scheme.equals("https", true) || response.code !in setOf(403, 429)) return false
        val type = response.body?.contentType() ?: return false
        if (type.type != "application" || (type.subtype != "json" && !type.subtype.endsWith("+json"))) return false
        return try {
            val bytes = response.peekBody(4097).bytes()
            if (bytes.size > 4096) return false
            val message = JSONObject(bytes.toString(Charsets.UTF_8)).optString("message")
            message.substringBefore('.').equals("You have exceeded a secondary rate limit", ignoreCase = true)
        } catch (_: IOException) { false }
          catch (_: JSONException) { false }
    }

    internal fun request(uri: URI, headers: Map<String, String>): Request {
        val request = Request.Builder().url(catalogHttps(uri).toURL())
            .header("User-Agent", "Injector-PluginCatalog")
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
        headers.forEach { (name, value) ->
            require(name == "If-None-Match" || name == "If-Modified-Since")
            request.header(name, value)
        }
        return request.build()
    }
}
