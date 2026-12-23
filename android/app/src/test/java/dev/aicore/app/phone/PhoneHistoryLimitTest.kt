package dev.aicore.app.phone

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PhoneHistoryLimitTest {
    @Test fun sliderStepsIncludeBothBoundsAndTheDefault() {
        val capacities = listOf(256, 512, 1024, 2048, 4096, 8192, 16384, 32768, 65536)
        assertEquals(4096, PhoneHistoryLimit.DEFAULT)
        for ((step, limit) in capacities.withIndex()) {
            assertEquals(limit, PhoneHistoryLimit.capacity(step))
            assertEquals(step, PhoneHistoryLimit.step(limit))
        }
        assertEquals(2, PhoneHistoryLimit.step(1200))
        assertEquals(3, PhoneHistoryLimit.step(2000))
    }

    @Test fun historyLimitIsOptionalOnThePhoneWire() {
        val requests = LinkedBlockingQueue<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/phone/") { exchange ->
            val body = exchange.requestBody.bufferedReader().use { it.readText() }
            requests.add(JSONObject(body))
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        server.start()
        try {
            val phone = PhoneTransport("http://127.0.0.1:${server.address.port}", "0".repeat(64))
            phone.post("session", targets = setOf("android"), scriptHistoryLimit = 256)
            phone.post("session", targets = setOf("android"))
            phone.post("poll", session = "test")
            phone.post("poll", session = "test", scriptHistoryLimit = 65536)
            assertEquals(256, requests.remove().get("script_history_limit"))
            assertFalse(requests.remove().has("script_history_limit"))
            assertFalse(requests.remove().has("script_history_limit"))
            assertEquals(65536, requests.remove().get("script_history_limit"))
        } finally {
            server.stop(0)
        }
    }
}
