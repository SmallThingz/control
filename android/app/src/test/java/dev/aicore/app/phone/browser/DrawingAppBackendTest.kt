package dev.aicore.app.phone.browser

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class DrawingAppBackendTest {
    private val origin = BrowserAppOrigin("b".repeat(32))
    private val exactOrigin = origin.entry.removeSuffix("/")
    private val fields = linkedMapOf("name" to "A&B", "uppercase" to "true")

    private fun serve(handle: (HttpExchange) -> Unit, test: (Int) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try { handle(exchange) } finally { exchange.close() }
        }
        server.start()
        try { test(server.address.port) } finally { server.stop(0) }
    }

    private fun HttpExchange.allow(allowedOrigin: String = exactOrigin, method: String = "POST") {
        responseHeaders.set("Access-Control-Allow-Origin", allowedOrigin)
        responseHeaders.set("Access-Control-Allow-Methods", method)
    }

    private fun HttpExchange.reply(body: String, code: Int = 200) {
        val bytes = body.toByteArray()
        responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
        sendResponseHeaders(code, bytes.size.toLong())
        responseBody.write(bytes)
    }

    private fun send(port: Int, allowed: () -> Boolean = { true }): Result<String> {
        val result = CompletableFuture<Result<String>>()
        val backend = DrawingAppBackend(origin, BrowserAppNetworkBackend(port, true), allowed)
        return backend.submit(fields) { result.complete(it) }.use { result.get(5, TimeUnit.SECONDS) }
    }

    @Test fun sendsExactOriginAndEncodedValuesOnlyAfterPreflight() {
        val methods = CopyOnWriteArrayList<String>()
        val bodies = CopyOnWriteArrayList<String>()
        val origins = CopyOnWriteArrayList<String>()
        val paths = CopyOnWriteArrayList<String>()
        val requestedMethods = CopyOnWriteArrayList<String>()
        serve({ x ->
            methods.add(x.requestMethod)
            origins.add(x.requestHeaders.getFirst("Origin"))
            paths.add(x.requestURI.toString())
            requestedMethods.add(x.requestHeaders.getFirst("Access-Control-Request-Method").orEmpty())
            bodies.add(x.requestBody.bufferedReader().readText())
            x.allow()
            if (x.requestMethod == "OPTIONS") x.sendResponseHeaders(204, -1) else x.reply("A&B")
        }) { port -> assertEquals("A&B", send(port).getOrThrow()) }
        assertEquals(listOf("OPTIONS", "POST"), methods)
        assertEquals(listOf("/action", "/action"), paths)
        assertEquals(listOf(exactOrigin, exactOrigin), origins)
        assertEquals(listOf("POST", ""), requestedMethods)
        assertEquals(listOf("", "name=A%26B&uppercase=true"), bodies)
    }

    @Test fun wildcardForeignOriginAndMissingMethodStopBeforePost() {
        for ((host, method) in listOf("*" to "POST", "https://other.invalid" to "POST", exactOrigin to "GET")) {
            val methods = CopyOnWriteArrayList<String>()
            serve({ x ->
                methods.add(x.requestMethod)
                x.allow(host, method)
                x.sendResponseHeaders(204, -1)
            }) { port -> assertTrue(send(port).isFailure) }
            assertEquals(listOf("OPTIONS"), methods)
        }
    }

    @Test fun revokedAdmissionBetweenPreflightAndPostStopsSubmission() {
        val admitted = AtomicBoolean(true)
        val methods = CopyOnWriteArrayList<String>()
        serve({ x ->
            methods.add(x.requestMethod)
            admitted.set(false)
            x.allow()
            x.sendResponseHeaders(204, -1)
        }) { port -> assertTrue(send(port, admitted::get).isFailure) }
        assertEquals(listOf("OPTIONS"), methods)
    }

    @Test fun cancellationDuringPreflightSendsNoPost() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val post = CountDownLatch(1)
        val callback = CountDownLatch(1)
        serve({ x ->
            if (x.requestMethod == "POST") post.countDown()
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            x.allow()
            runCatching { x.sendResponseHeaders(204, -1) }
        }) { port ->
            val backend = DrawingAppBackend(origin, BrowserAppNetworkBackend(port, true)) { true }
            backend.submit(fields) { callback.countDown() }.use {
                try { assertTrue(started.await(5, TimeUnit.SECONDS)) } finally { it.close(); release.countDown() }
                assertFalse(post.await(250, TimeUnit.MILLISECONDS))
                assertEquals(1L, callback.count)
            }
        }
    }

    @Test fun noPostReplayRedirectOrUnapprovedResponseData() {
        for (mode in listOf("retry", "redirect", "wildcard", "oversized")) {
            val methods = CopyOnWriteArrayList<String>()
            serve({ x ->
                methods.add(x.requestMethod)
                x.allow()
                if (x.requestMethod == "OPTIONS") x.sendResponseHeaders(204, -1) else when (mode) {
                    "retry" -> {
                        x.responseHeaders.set("Retry-After", "0")
                        x.reply("Unavailable", 503)
                    }
                    "redirect" -> {
                        x.responseHeaders.set("Location", "/other")
                        x.reply("Moved", 307)
                    }
                    "wildcard" -> { x.allow("*"); x.reply("Wrong origin") }
                    else -> x.reply("x".repeat(16385))
                }
            }) { port -> assertTrue(mode, send(port).isFailure) }
            assertEquals(mode, listOf("OPTIONS", "POST"), methods)
        }
    }

    @Test fun deniedPolicyRejectsWithoutOpeningConnection() {
        val backend = DrawingAppBackend(origin, BrowserAppNetworkBackend(12345, false)) { true }
        assertThrows(IllegalArgumentException::class.java) { backend.submit(fields) { fail() } }
    }
}
