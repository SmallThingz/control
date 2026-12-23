package app.smallthingz.injector

import java.net.Authenticator
import java.net.CookieHandler
import java.net.CookieManager
import java.net.HttpCookie
import java.net.InetAddress
import java.net.PasswordAuthentication
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.Executors
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class CatalogPublicTransportTest {
    @Test fun detailReviewShowsOneErrorWithOnlyAnApplicableRetryTime() {
        val locale = java.util.Locale.US
        val future = CatalogHttpException(403, 5_000)
        val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.MEDIUM, locale)
        assertEquals("HTTP 403. Try again after ${time.format(java.util.Date(5_000))}.", future.reviewMessage(locale, 4_000))
        assertEquals("HTTP 403", future.reviewMessage(locale, 5_000))
        assertEquals("HTTP 403", CatalogHttpException(403).reviewMessage(locale))
    }

    @Test fun classifiesOnlyAnExplicitBoundedGithubSecondaryLimitResponse() {
        val api = URI("https://api.github.com/repos/example/catalog")
        val notice = """{"message":"You have exceeded a secondary rate limit. Please wait a few minutes."}"""
        fun classify(body: String, uri: URI = api, code: Int = 403, type: String = "application/json"): Boolean {
            val request = CatalogPublicTransport.request(uri, emptyMap())
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(body.toResponseBody(type.toMediaType())).build().use {
                    CatalogPublicTransport.isSecondaryRateLimit(uri, it)
                }
        }
        assertTrue(classify(notice))
        assertTrue(classify(notice, code = 429))
        assertFalse(classify("""{"message":"Forbidden","note":"You have exceeded a secondary rate limit."}"""))
        assertFalse(classify("{"))
        assertFalse(classify(notice + " ".repeat(4100)))
        assertFalse(classify(notice, URI("https://example.org/repos/example/catalog")))
        assertFalse(classify(notice, code = 401))
        assertFalse(classify(notice, type = "text/plain"))
    }

    @Test fun loopbackPreservesAnonymousHeadersAndReturns503WithoutImplicitRetry() {
        val previousCookies = CookieHandler.getDefault()
        // The host JDK exposes this getter. Android's compile-time SDK omits it.
        val previousAuth = Authenticator::class.java.getMethod("getDefault").invoke(null) as Authenticator?
        val executor = Executors.newSingleThreadExecutor()
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            val destination = URI("http://127.0.0.1:${server.localPort}/fixture")
            val seen = executor.submit<List<List<String>>> {
                listOf("200 OK", "503 Service Unavailable", "503 Service Unavailable", "401 Unauthorized").mapIndexed { index, status ->
                    server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        val lines = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        val retry = when (index) {
                            1 -> "Retry-After: 0\r\n"
                            2 -> "Retry-After: 17\r\n"
                            else -> ""
                        }
                        socket.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Length: 0\r\n" +
                            retry + "Connection: close\r\nSet-Cookie: returned=fixture\r\n" +
                            "WWW-Authenticate: Basic realm=\"fixture\"\r\n\r\n").toByteArray())
                        lines
                    }
                }
            }
            try {
                val cookies = CookieManager()
                cookies.cookieStore.add(destination, HttpCookie("ambient", "fixture").apply { path = "/" })
                CookieHandler.setDefault(cookies)
                Authenticator.setDefault(object : Authenticator() {
                    override fun getPasswordAuthentication() = PasswordAuthentication("fixture", charArrayOf('x'))
                })
                val request = CatalogPublicTransport.request(URI("https://catalog.invalid/fixture"), emptyMap())
                // Only the fixture rewrites the destination. Production validates HTTPS and handles each redirect.
                val local = request.newBuilder().url(destination.toURL()).build()
                for ((expected, retry) in listOf(200 to null, 503 to null, 503 to "17", 401 to null)) {
                    CatalogPublicTransport.client.newCall(local).execute().use {
                        assertEquals(expected, it.code)
                        assertEquals(retry, it.header("Retry-After"))
                    }
                }
                for (received in seen.get()) {
                    assertTrue(received.contains("Accept: */*"))
                    assertTrue(received.contains("Accept-Encoding: identity"))
                    assertTrue(received.contains("User-Agent: Injector-PluginCatalog"))
                    assertFalse(received.any { it.startsWith("Authorization:", true) || it.startsWith("Cookie:", true) })
                }
            } finally {
                CookieHandler.setDefault(previousCookies)
                Authenticator.setDefault(previousAuth)
                executor.shutdownNow()
            }
        }
    }
}
