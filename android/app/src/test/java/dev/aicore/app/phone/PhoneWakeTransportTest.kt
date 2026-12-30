package dev.aicore.app.phone

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PhoneWakeTransportTest {
    @Test fun parkedAdvisoryHttpDoesNotBlockOrdinaryPollAndCanBeCancelled() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val workers = Executors.newFixedThreadPool(2)
        server.executor = workers
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val seen = LinkedBlockingQueue<Pair<String?, JSONObject>>()
        val id = "1".repeat(32)
        val key = "2".repeat(64)
        server.createContext("/phone/wait") { exchange ->
            try {
                seen.add(exchange.requestHeaders.getFirst("Authorization") to
                    JSONObject(exchange.requestBody.bufferedReader().use { it.readText() }))
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                exchange.sendResponseHeaders(200, 14)
                exchange.responseBody.use { it.write("{\"revision\":1}".toByteArray()) }
            } catch (_: java.io.IOException) {
                // Exact client cancellation may close this owned fixture socket.
            } finally { exchange.close() }
        }
        server.createContext("/phone/poll") { exchange ->
            exchange.requestBody.close()
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        server.start()
        val completed = LinkedBlockingQueue<Result<Long>>()
        val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", key)
        try {
            val cancel = transport.waitForWake(id, 0) { completed.add(it) }
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                val request = checkNotNull(seen.poll(3, TimeUnit.SECONDS))
                assertEquals("Bearer $key", request.first)
                assertEquals(id, request.second.getString("session"))
                assertEquals(0, request.second.getInt("revision"))
                assertEquals(2, request.second.length())
                assertEquals(0, transport.post("poll", id).length())
                assertTrue(completed.isEmpty())
                cancel()
                assertTrue(checkNotNull(completed.poll(3, TimeUnit.SECONDS)).isFailure)
            } finally { cancel() }
            transport.retireWake()
            transport.retireWake()
            assertTrue(runCatching { transport.waitForWake(id, 0) { error("retired call") } }.isFailure)
            // Exact advisory retirement must not close the ordinary transport.
            assertEquals(0, transport.post("poll", id).length())
        } finally {
            transport.retireWake()
            release.countDown()
            server.stop(0)
            workers.shutdownNow()
        }
    }

    @Test fun advisoryHttpNeverFollowsRedirectReplaysCookieOrRetriesUnauthorized() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val redirects = AtomicInteger()
        val calls = AtomicInteger()
        val cookieReplay = AtomicInteger()
        val mode = AtomicInteger()
        server.createContext("/phone/wait") { exchange ->
            calls.incrementAndGet()
            if (exchange.requestHeaders.getFirst("Cookie") != null) cookieReplay.incrementAndGet()
            exchange.requestBody.close()
            when (mode.get()) {
                0 -> {
                    exchange.responseHeaders.add("Location", "/redirect-target")
                    exchange.sendResponseHeaders(302, -1)
                    exchange.close()
                }
                4 -> {
                    exchange.responseHeaders.add("WWW-Authenticate", "Basic realm=fixture")
                    exchange.sendResponseHeaders(401, -1)
                    exchange.close()
                }
                else -> {
                    if (mode.get() == 1) exchange.responseHeaders.add("Set-Cookie", "advisory=fixture; Path=/")
                    val reply = when (mode.get()) {
                        1 -> "{\"revision\":\"1\"}"
                        2 -> " ".repeat(257)
                        else -> "{\"revision\":7}"
                    }.toByteArray()
                    exchange.sendResponseHeaders(200, reply.size.toLong())
                    exchange.responseBody.use { it.write(reply) }
                }
            }
        }
        server.createContext("/redirect-target") { exchange ->
            redirects.incrementAndGet()
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        server.start()
        val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", "a".repeat(64))
        try {
            repeat(5) { index ->
                mode.set(index)
                val completed = LinkedBlockingQueue<Result<Long>>()
                val cancel = transport.waitForWake("b".repeat(32), 0) { completed.add(it) }
                try {
                    val result = checkNotNull(completed.poll(3, TimeUnit.SECONDS))
                    if (index == 3) assertEquals(7L, result.getOrThrow())
                    else assertTrue(result.isFailure)
                    if (index == 0) assertEquals(302, (result.exceptionOrNull() as PhoneHttpFailure).code)
                    if (index == 4) assertEquals(401, (result.exceptionOrNull() as PhoneHttpFailure).code)
                } finally { cancel() }
            }
            assertEquals(0, redirects.get())
            assertEquals(0, cookieReplay.get())
            assertEquals(5, calls.get())
        } finally {
            transport.retireWake()
            server.stop(0)
        }
    }
}
