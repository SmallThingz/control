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
    @Test fun factUnavailableAcknowledgementHasExactTokenAndNoRouteEvidence() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = LinkedBlockingQueue<JSONObject>()
        server.createContext("/phone/poll") { exchange ->
            seen.add(JSONObject(exchange.requestBody.bufferedReader().use { it.readText() }))
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        server.start()
        val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", "a".repeat(64))
        try {
            transport.post("poll", "owner", factsRequestId = 7, factsUnavailable = true,
                commandAdmission = "user_locked")
            val failed = checkNotNull(seen.poll(3, TimeUnit.SECONDS))
            assertEquals(7, failed.getInt("facts_request_id"))
            assertTrue(failed.getBoolean("facts_unavailable"))
            assertEquals("user_locked", failed.getString("command_admission"))
            assertFalse(failed.has("file_routes"))
            assertTrue(runCatching { transport.post("poll", "owner", factsRequestId = 7) }.isFailure)
            assertTrue(runCatching { transport.post("claim", "owner", "id", factsUnavailable = true) }.isFailure)
        } finally { transport.retireWake(); server.stop(0) }
    }

    @Test fun authorizationEventDuringActualUnavailableHttpAckRetainsOneFactRetry() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val received = LinkedBlockingQueue<JSONObject>()
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        server.createContext("/phone/poll") { exchange ->
            try {
                received.add(JSONObject(exchange.requestBody.bufferedReader().use { it.readText() }))
                check(release.await(5, TimeUnit.SECONDS))
                val body = """{"wake_revision":2}""".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            } finally { exchange.close() }
        }
        server.start()
        val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", "a".repeat(64))
        val gate = PhoneRouteObservationGate()
        try {
            val original = gate.sample()
            val effect = worker.submit<JSONObject> {
                transport.post("poll", "owner", factsRequestId = 7, factsUnavailable = true)
            }
            val request = checkNotNull(received.poll(3, TimeUnit.SECONDS))
            assertEquals(7, request.getInt("facts_request_id"))
            assertTrue(request.getBoolean("facts_unavailable"))
            assertFalse(effect.isDone)
            assertFalse(gate.actualEvent()) // exact owner event while response still parked
            release.countDown()
            assertEquals(2L, PhoneWakeNotice.parse(effect.get(3, TimeUnit.SECONDS), "wake_revision").revision)
            gate.acknowledge(original, unavailable = true)
            assertTrue(gate.pending)
            val retry = gate.sample()
            transport.post("poll", "owner", factsUnavailable = true)
            assertTrue(checkNotNull(received.poll(3, TimeUnit.SECONDS)).getBoolean("facts_unavailable"))
            gate.acknowledge(retry, unavailable = true)
            assertFalse(gate.pending)
            assertTrue(received.isEmpty()) // no self-generated window or ordinary poll
        } finally {
            release.countDown(); transport.retireWake(); server.stop(0); worker.shutdownNow()
        }
    }

    @Test fun browserReadinessWithoutPackageObservationNeverFabricatesEmptyCatalog() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = LinkedBlockingQueue<JSONObject>()
        server.createContext("/phone/poll") { exchange ->
            seen.add(JSONObject(exchange.requestBody.bufferedReader().use { it.readText() }))
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        server.start()
        val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", "a".repeat(64))
        val selection = PhoneBrowserSelection("com.example.second", "b".repeat(32), true)
        try {
            transport.post("poll", "owner", cdpBackend = selection, selectedBrowserReady = true,
                browserReadinessOnly = true)
            val failedPackages = checkNotNull(seen.poll(3, TimeUnit.SECONDS)).getJSONObject("cdp_backend")
            assertFalse(failedPackages.has("catalog"))
            assertTrue(failedPackages.getJSONObject("readiness").getBoolean("selected_ready"))
            transport.post("poll", "owner", cdpBackend = selection, browserPackages = emptyList())
            val actualEmpty = checkNotNull(seen.poll(3, TimeUnit.SECONDS)).getJSONObject("cdp_backend")
            assertEquals(0, actualEmpty.getJSONObject("catalog").getJSONArray("packages").length())
            assertFalse(actualEmpty.has("readiness"))
        } finally { transport.retireWake(); server.stop(0) }
    }

    @Test fun claimFileFactsAreScopedToExactClaimAndNeverPublishedAsFullPoll() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = LinkedBlockingQueue<JSONObject>()
        server.createContext("/phone/claim") { exchange ->
            seen.add(JSONObject(exchange.requestBody.bufferedReader().use { it.readText() }))
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        server.start()
        val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", "a".repeat(64))
        val facts = PhoneFileRoutes(10123, "/data/user/0/app.smallthingz.control/files",
            "/storage/emulated/0", true, null, false)
        try {
            transport.post("claim", "owner", "original", claimFileRoutes = facts)
            val request = checkNotNull(seen.poll(3, TimeUnit.SECONDS))
            assertEquals("owner", request.getString("session"))
            assertEquals("original", request.getString("id"))
            assertEquals(facts.json().toString(), request.getJSONObject("claim_file_routes").toString())
            assertFalse(request.has("file_routes"))
            assertTrue(runCatching { transport.post("poll", "owner", claimFileRoutes = facts) }.isFailure)
            transport.post("claim", "owner", "ordinary")
            val ordinary = checkNotNull(seen.poll(3, TimeUnit.SECONDS))
            assertFalse(ordinary.has("claim_file_routes"))
        } finally { transport.retireWake(); server.stop(0) }
    }

    @Test fun heartbeatAndAdvisoryCanRunWhileEffectRequestIsParkedAndOrdinaryAckUsesSendTime() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val workers = Executors.newFixedThreadPool(3)
        server.executor = workers
        val waitEntered = CountDownLatch(1)
        val effectEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val session = "1".repeat(32)
        val bearer = "a".repeat(64)
        val heartbeatSeen = LinkedBlockingQueue<JSONObject>()
        val leaseSamples = LinkedBlockingQueue<Long>()
        fun response(exchange: com.sun.net.httpserver.HttpExchange, value: String) {
            val bytes = value.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/phone/wait") { exchange ->
            try { exchange.requestBody.close(); waitEntered.countDown(); release.await(5, TimeUnit.SECONDS)
                response(exchange, """{"revision":1}""") } finally { exchange.close() }
        }
        server.createContext("/phone/claim") { exchange ->
            try { exchange.requestBody.close(); effectEntered.countDown(); release.await(5, TimeUnit.SECONDS)
                response(exchange, """{"ok":true}""") } finally { exchange.close() }
        }
        server.createContext("/phone/heartbeat") { exchange ->
            try {
                assertEquals("Bearer $bearer", exchange.requestHeaders.getFirst("Authorization"))
                heartbeatSeen.add(JSONObject(exchange.requestBody.bufferedReader().use { it.readText() }))
                response(exchange, """{"lease_ms":45000,"remaining_ms":45000}""")
            } finally { exchange.close() }
        }
        server.start()
        val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", bearer)
        val now = java.util.concurrent.atomic.AtomicLong(100)
        transport.observeLease(session, now::get) { leaseSamples.add(it) }
        val effects = Executors.newSingleThreadExecutor()
        try {
            val cancelWait = transport.waitForWake(session, 0) {}
            val effect = effects.submit<JSONObject> { transport.post("claim", session, "original") }
            assertTrue(waitEntered.await(3, TimeUnit.SECONDS) && effectEntered.await(3, TimeUnit.SECONDS))
            val completed = LinkedBlockingQueue<Result<PhoneLeaseAck>>()
            now.set(200)
            val cancelHeartbeat = transport.heartbeat(session, now::get) { completed.add(it) }
            try {
                assertEquals(PhoneLeaseAck(200, 45000), checkNotNull(completed.poll(3, TimeUnit.SECONDS)).getOrThrow())
                val seen = checkNotNull(heartbeatSeen.poll(3, TimeUnit.SECONDS))
                assertEquals(1, seen.length()); assertEquals(session, seen.getString("session"))
                assertTrue(leaseSamples.isEmpty() && !effect.isDone)
                now.set(500)
                release.countDown()
                assertTrue(effect.get(3, TimeUnit.SECONDS).getBoolean("ok"))
                assertEquals(100L, leaseSamples.poll(3, TimeUnit.SECONDS))
            } finally { cancelHeartbeat(); cancelWait() }
        } finally {
            transport.retireWake(); release.countDown(); server.stop(0); workers.shutdownNow(); effects.shutdownNow()
        }
    }

    @Test fun immediateFakeIdleDeadlineDoesNotQualifyReadOnlyRearm() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/phone/wait") { exchange ->
            exchange.requestBody.close()
            val body = """{"revision":0,"idle_wait_ms":45000}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", "a".repeat(64))
        try {
            val results = LinkedBlockingQueue<Result<PhoneWakeNotice>>()
            val cancel = transport.waitForWake("b".repeat(32), 0, { 100L }) { results.add(it) }
            try { assertTrue(checkNotNull(results.poll(3, TimeUnit.SECONDS)).isFailure) } finally { cancel() }
        } finally { transport.retireWake(); server.stop(0) }
    }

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
        val completed = LinkedBlockingQueue<Result<PhoneWakeNotice>>()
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
                val completed = LinkedBlockingQueue<Result<PhoneWakeNotice>>()
                val cancel = transport.waitForWake("b".repeat(32), 0) { completed.add(it) }
                try {
                    val result = checkNotNull(completed.poll(3, TimeUnit.SECONDS))
                    if (index == 3) assertEquals(PhoneWakeNotice(7), result.getOrThrow())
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
