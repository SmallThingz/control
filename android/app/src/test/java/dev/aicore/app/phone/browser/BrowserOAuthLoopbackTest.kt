package dev.aicore.app.phone.browser

import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLEncoder
import java.util.concurrent.FutureTask
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class BrowserOAuthLoopbackTest {
    private val provider = "https://accounts.google.com"
    private val endpoint = "$provider/o/oauth2/v2/auth"
    private val state = "Synthetic_State_Only_123456789"
    private val port = 41234
    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
    private fun authorize(port: Int = this.port, host: String = "localhost",
        entry: String = endpoint, extra: String = "") =
        "$entry?redirect_uri=${encode("http://$host:$port")}&response_type=code&state=$state" +
            "&code_challenge=${"x".repeat(43)}&code_challenge_method=S256$extra"
    private fun callback(port: Int = this.port, host: String = "localhost", query: String = "code=synthetic_only&state=$state") =
        "http://$host:$port/?$query"

    @Test fun exactProviderRedirectRequiresOneShotExplicitAdmission() {
        val grant = BrowserOAuthLoopback()
        assertNull(grant.intercept(callback(), provider, true, true, "GET", 1))
        assertTrue(grant.arm(authorize(), 10))
        grant.observeHttps("$provider/signin", 20)
        val ticket = grant.intercept(callback(), provider, true, true, "GET", 30)!!
        assertTrue(grant.owns(ticket, 31))
        assertNull(grant.intercept(callback(), provider, true, true, "GET", 31))
        assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 31))
        val request = grant.confirm(ticket, 32)!!
        assertNull(grant.confirm(ticket, 33))
        val bytes = request.takeRequestBytes()!!
        assertEquals("GET /?code=synthetic_only&state=$state HTTP/1.1\r\nHost: localhost:$port\r\n" +
            "Connection: close\r\nAccept: text/plain\r\n\r\n", bytes.toString(Charsets.US_ASCII))
        assertNull(request.takeRequestBytes())
        assertNull(BrowserAddress.navigationUri(callback()))
    }

    @Test fun rejectsWrongTargetStateMethodFrameInitiatorAndAmbiguousQuery() {
        val cases = listOf(
            callback(port + 1), callback(host = "127.0.0.1"), callback(host = "localhost.example.test"),
            callback(host = "user@localhost"), callback().replace("/?", "/wrong?"),
            callback() + "#fragment", callback(query = "code=synthetic_only&state=Different_State_123456789"),
            callback(query = "code=synthetic_only&state=$state&%73tate=$state"),
            callback(query = "code=synthetic_only&code=other&state=$state"),
            callback(query = "code=synthetic_only&error=denied&state=$state"),
            callback(query = "code=&state=$state"), callback(query = "state=$state"),
        )
        for (url in cases) {
            val grant = BrowserOAuthLoopback()
            assertTrue(grant.arm(authorize(), 10))
            assertNull(grant.intercept(url, provider, true, true, "GET", 20))
        }
        val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(), 10)) }
        assertNull(grant.intercept(callback(), "https://other.example.test", true, true, "GET", 20))
        assertNull(grant.intercept(callback(), provider, false, true, "GET", 20))
        assertNull(grant.intercept(callback(), provider, true, false, "GET", 20))
        assertNull(grant.intercept(callback(), provider, true, true, "POST", 20))
        assertNotNull(grant.intercept(callback(query = "error=access_denied&state=$state"), provider, true, true, "GET", 20))
    }

    @Test fun rejectsInvalidAuthorizationAndRetiresOnExpiryCancelOrNavigation() {
        for (bad in listOf(authorize(host = "127.0.0.1"), authorize(port = 80),
            authorize(entry = "https://accounts.google.com.evil.example/o/oauth2/v2/auth"),
            authorize(entry = "$provider/unrelated"), authorize(extra = "&state=$state"),
            authorize().replace("S256", "plain"), authorize().replace("response_type=code", "response_type=token"))) {
            assertFalse(BrowserOAuthLoopback().arm(bad, 10))
        }
        val grant = BrowserOAuthLoopback()
        assertTrue(grant.arm(authorize(), 10))
        grant.observeHttps("https://other.example.test", 20)
        assertNull(grant.intercept(callback(), provider, true, true, "GET", 30))
        assertTrue(grant.arm(authorize(), 40))
        assertNull(grant.intercept(callback(), provider, true, true, "GET", 180_041))
        assertTrue(grant.arm(authorize(), 50))
        var ticket = grant.intercept(callback(), provider, true, true, "GET", 60)!!
        assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 60))
        grant.discard(ticket)
        assertNull(grant.confirm(ticket, 61))
        assertTrue(grant.arm(authorize(), 70))
        ticket = grant.intercept(callback(), provider, true, true, "GET", 75)!!
        assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 75))
        assertNull(grant.confirm(ticket, 180_071))
        assertTrue(grant.arm(authorize(), 80))
        ticket = grant.intercept(callback(), provider, true, true, "GET", 81)!!
        assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 81))
        grant.observeHttps("$provider/new", 82)
        assertNull(grant.confirm(ticket, 83))
    }

    @Test fun temporaryWindowFocusLossDefersOnlyOneExplicitPrompt() {
        val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(), 10)) }
        val ticket = grant.intercept(callback(), provider, true, true, "GET", 20)!!
        assertNull(grant.nextPrompt(ticket, { provider }, true, false, true, 21))
        assertNull(grant.confirm(ticket, 22))
        assertTrue(grant.owns(ticket, 23))
        assertNull(grant.nextPrompt(null, { provider }, true, false, true, 24))
        assertSame(ticket, grant.nextPrompt(null, { provider }, true, true, true, 25))
        // Both the queued offer and repeated window focus callbacks may run.
        // Opening our own popup may briefly make chrome/focus unavailable.
        assertNull(grant.nextPrompt(ticket, { provider }, true, true, true, 26))
        assertNull(grant.nextPrompt(null, { provider }, true, false, false, 27))
        assertTrue(grant.owns(ticket, 28))
        val delivered = grant.confirm(ticket, 29)!!
        assertNotNull(delivered.takeRequestBytes())
        assertNull(grant.confirm(ticket, 30))
        assertNull(grant.nextPrompt(null, { provider }, true, true, true, 31))
    }

    @Test fun deferredConsentRetiresOnVisibilityProviderChromeExpiryOrCancellation() {
        val grant = BrowserOAuthLoopback()
        fun deferred(start: Long): BrowserOAuthLoopback.Ticket {
            assertTrue(grant.arm(authorize(), start))
            val ticket = grant.intercept(callback(), provider, true, true, "GET", start + 1)!!
            assertNull(grant.nextPrompt(ticket, { provider }, true, false, true, start + 2))
            return ticket
        }
        for ((index, reason) in listOf("hidden", "provider", "modal", "expired", "cancelled", "navigation").withIndex()) {
            val now = index * 200_000L + 100
            val ticket = deferred(now)
            when (reason) {
                "hidden" -> assertNull(grant.nextPrompt(ticket, { provider }, false, false, true, now + 3))
                "provider" -> assertNull(grant.nextPrompt(ticket, { "https://else.example.test" }, true, true, true, now + 3))
                "modal" -> assertNull(grant.nextPrompt(ticket, { provider }, true, true, false, now + 3))
                "expired" -> assertNull(grant.nextPrompt(ticket, { provider }, true, true, true, now + 180_001))
                "cancelled" -> grant.cancelPrompt()
                "navigation" -> grant.observeHttps("$provider/other", now + 3)
            }
            assertFalse(reason, grant.owns(ticket, now + 4))
            assertNull(reason, grant.confirm(ticket, now + 4))
            assertNull(grant.nextPrompt(null, { provider }, true, true, true, now + 5))
        }
    }

    @Test fun staleQueuedOfferCannotClaimOrRetireReplacementTicket() {
        val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(), 10)) }
        val previous = grant.intercept(callback(), provider, true, true, "GET", 20)!!
        assertNull(grant.nextPrompt(previous, { provider }, true, false, true, 21))
        assertTrue(grant.arm(authorize(), 30))
        val replacement = grant.intercept(callback(), provider, true, true, "GET", 31)!!
        assertNull(grant.nextPrompt(previous, { error("Stale owner must not read its document") }, false, true, false, 32))
        assertFalse(grant.owns(previous, 33))
        assertTrue(grant.owns(replacement, 33))
        assertSame(replacement, grant.nextPrompt(null, { provider }, true, true, true, 34))
        assertNull(grant.confirm(previous, 35))
        assertNotNull(grant.confirm(replacement, 36))
    }

    @Test fun deliversOnlyToExactLiteralLoopbackWithExpectedHostAndNoExtraHeaders() {
        ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { server ->
            server.soTimeout = 3000
            val localPort = server.localPort
            val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(port = localPort), 10)) }
            val ticket = grant.intercept(callback(port = localPort), provider, true, true, "GET", 11)!!
            assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 11))
            val request = grant.confirm(ticket, 12)!!
            val received = FutureTask {
                server.accept().use { client ->
                    client.soTimeout = 2000
                    val lines = mutableListOf<String>()
                    val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                    repeat(8) {
                        val line = reader.readLine() ?: error("incomplete fixture request")
                        if (line.isEmpty()) {
                            client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            client.getOutputStream().flush()
                            return@FutureTask lines.toList()
                        }
                        lines += line
                    }
                    error("too many fixture headers")
                }
            }
            Thread(received, "SyntheticOAuthLoopback").apply { isDaemon = true }.start()
            assertTrue(deliverOAuthLoopback(request))
            assertEquals(listOf("GET /?code=synthetic_only&state=$state HTTP/1.1",
                "Host: localhost:$localPort", "Connection: close", "Accept: text/plain"), received.get(4, TimeUnit.SECONDS))
            // The same object is consumed even if accidentally handed to transport again.
            assertFalse(deliverOAuthLoopback(request))
        }
    }

    @Test fun cancellationAndUnreadableReceiverShareTheBoundedOwnedTransport() {
        for (cancelled in listOf(true, false)) {
            ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { server ->
                server.soTimeout = 3000
                val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(port = server.localPort), 10)) }
                val ticket = grant.intercept(callback(port = server.localPort), provider, true, true, "GET", 11)!!
                assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 11))
                val request = grant.confirm(ticket, 12)!!
                val connected = CountDownLatch(1)
                val release = CountDownLatch(1)
                val receiver = FutureTask {
                    server.accept().use {
                        connected.countDown()
                        // Intentionally neither read nor answer until the test retires.
                        release.await(7, TimeUnit.SECONDS)
                    }
                }
                val cancellation = BrowserOAuthCancellation()
                val started = System.nanoTime()
                val delivery = FutureTask { deliverOAuthLoopback(request, cancellation) }
                Thread(receiver, "SyntheticOAuthUnreadableReceiver").apply { isDaemon = true }.start()
                Thread(delivery, "SyntheticOAuthDelivery").apply { isDaemon = true }.start()
                try {
                    assertTrue(connected.await(3, TimeUnit.SECONDS))
                    if (cancelled) cancellation.cancel()
                    assertFalse(delivery.get(if (cancelled) 2L else 6L, TimeUnit.SECONDS))
                    val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    if (!cancelled) assertTrue("Deadline did not fire at four seconds: $elapsed", elapsed in 3500..6000)
                    assertFalse(deliverOAuthLoopback(request))
                } finally {
                    cancellation.cancel()
                    release.countDown()
                    receiver.get(2, TimeUnit.SECONDS)
                }
            }
        }
    }


    @Test fun sensitiveAuthorizationHistoryDropsOpaqueSnapshotsAndKeepsSafeFallback() {
        val auth = authorize()
        val before = "https://example.test/start"
        val ordinary = "https://example.test/mail"
        assertTrue(sensitiveOAuthHistory(sequenceOf(before to before, ordinary to auth)))
        assertTrue(sensitiveOAuthHistory(sequenceOf(auth to before)))
        assertFalse(sensitiveOAuthHistory(sequenceOf(before to before, ordinary to ordinary)))
        assertNull(retainedBrowserAddress(auth))
        assertNull(retainedBrowserAddress(callback()))
        assertEquals("$ordinary?ordinary_filter=1", retainedBrowserAddress("$ordinary?ordinary_filter=1"))
        val privacy = BrowserOAuthPrivacy()
        privacy.observe(before)
        assertFalse(privacy.historySensitive)
        assertEquals("$before?filter=1", privacy.stableAddress("$before?filter=1"))
        privacy.observe(auth)
        assertTrue(privacy.historySensitive)
        assertNull(privacy.stableAddress(auth))
        privacy.observe("$provider/signin?state=$state")
        assertNull(privacy.stableAddress("$provider/signin?state=$state"))
        privacy.observe(callback())
        assertNull(privacy.stableAddress(callback()))
        privacy.observe(ordinary)
        assertTrue(privacy.historySensitive)
        assertEquals(ordinary, privacy.stableAddress(ordinary))
        assertNull(privacy.stableAddress("$ordinary?unknown=1"))
        // A normal provider page unrelated to the recognized authorization flow survives.
        val independent = BrowserOAuthPrivacy()
        assertEquals("$provider/help", independent.stableAddress("$provider/help"))
    }

}
