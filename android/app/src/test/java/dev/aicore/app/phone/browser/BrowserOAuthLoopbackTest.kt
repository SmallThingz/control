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

    private fun incomingAuthorization(route: String, entry: String = "https://identity.example.test/oauth2/authorize") =
        "$entry?redirect_uri=${encode(route)}&response_type=code&client_id=synthetic_client&state=$state" +
            "&code_challenge=${"x".repeat(43)}&code_challenge_method=S256"

    @Test fun pausedIncomingGateRequiresExactRetainedOwnerAndNeverAdmitsManualPrompt() {
        fun allowed(foreground: Boolean = false, verified: Boolean = true, owner: Boolean = true,
            attached: Boolean = true, unobstructed: Boolean = true) =
            browserPausedIncomingOAuthAllowed(foreground, verified, owner, attached, unobstructed)
        assertTrue(allowed())
        assertFalse(allowed(foreground = true)) // existing foreground path is independent
        assertFalse(allowed(verified = false)) // manual/unknown authorization
        assertFalse(allowed(owner = false)) // replaced tab or renderer
        assertFalse(allowed(attached = false)) // closed/detached/internal screen
        assertFalse(allowed(unobstructed = false)) // modal, busy, failed or non-page screen
    }

    @Test fun pausedExactIncomingReceiptCanDispatchOnceButExplicitScreenRetirementCannot() {
        val route = "http://localhost:$port/owned/callback?fixture=synthetic"
        val initial = incomingAuthorization(route)
        val target = "$route&code=synthetic_only&state=$state"
        val origin = "https://identity.example.test"
        val grant = BrowserOAuthLoopback()
        assertTrue(grant.arm(initial, 10, incoming = true))
        grant.observeHttps("$origin/continue", 11)
        val source = grant.incomingSource("$origin/continue", "$origin/continue", 12)
        assertEquals(origin, source)
        assertTrue(browserPausedIncomingOAuthAllowed(false, source != null, true, true, true))
        assertTrue(grant.refusesWrongLoopbackResponse(target.replace("http:", "https:"), 12))
        assertTrue(grant.intercept(target, source, true, true, "POST", 12, true) is OAuthAdmission.Rejected)
        assertTrue(grant.intercept(target.replace("synthetic_only", ""), source, true, true, "GET", 12, true) is OAuthAdmission.Rejected)
        val admitted = grant.intercept(target, source, true, true, "GET", 13, true) as OAuthAdmission.Admitted
        assertTrue(admitted.ticket.incoming)
        assertNotNull(grant.takeIncoming(admitted.ticket, 13))
        assertNull(grant.takeIncoming(admitted.ticket, 14))
        assertTrue(grant.arm(initial, 15, incoming = true))
        grant.clear() // explicit leaveBrowserScreen retires original receiver authority
        assertNull(grant.incomingSource(initial, initial, 16))
        assertFalse(browserPausedIncomingOAuthAllowed(false, false, true, true, true))
        assertTrue(grant.intercept(target, origin, true, true, "GET", 16, false) is OAuthAdmission.Rejected)
    }

    @Test fun incomingExactLoopbackRouteAutomaticallyDispatchesOnlyOnceAcrossOwnedHttpsChain() {
        for (host in listOf("localhost", "127.0.0.1", "[::1]")) {
            val route = "http://$host:$port/app/callback?app=owned"
            val grant = BrowserOAuthLoopback()
            val initial = incomingAuthorization(route)
            assertTrue(sensitiveOAuthAddress(initial))
            assertNull(browserLink(initial.replace("https://", "http://")))
            assertEquals(initial, browserLink(initial))
            assertNull(retainedBrowserAddress(initial))
            assertTrue(BrowserIncomingLink.receive(initial, initial, 1)!!.sensitive)
            assertTrue(grant.arm(initial, 10, incoming = true))
            grant.observeHttps("https://identity.example.test/login", 11)
            grant.observeHttps("https://federated.example.test/continue", 12)
            val source = grant.incomingSource("https://identity.example.test/login",
                "https://identity.example.test/login", 13)
            assertEquals("https://federated.example.test", source)
            val callback = "$route&code=synthetic_only&state=$state"
            assertNull(grant.incomingSource("https://unobserved.example.test/", null, 13))
            assertNull(grant.incomingSource("https://identity.example.test/login",
                "https://unobserved.example.test/", 13))
            for (bad in listOf(callback.replace("/app/callback", "/other"),
                callback.replace(":$port", ":${port+1}"),
                callback.replace("app=owned", "app=wrong"),
                callback.replace(state, "Wrong_State_Synthetic_123456"),
                callback.replace("http://", "https://"),
                callback + "&access_token=forbidden")) {
                assertNull(grant.interceptTicket(bad, source, true, true, "GET", 14, true))
            }
            assertNull(grant.interceptTicket(callback, source, false, true, "GET", 14, true))
            assertNull(grant.interceptTicket(callback, source, true, false, "GET", 14, true))
            assertNull(grant.interceptTicket(callback, source, true, true, "POST", 14, true))
            assertNull(grant.interceptTicket(callback, source, true, true, "GET", 14))
            val ticket = grant.interceptTicket(callback, source, true, true, "GET", 14, true)!!
            assertTrue(ticket.incoming)
            val request = grant.takeIncoming(ticket, 15)!!
            assertEquals("GET /app/callback?app=owned&code=synthetic_only&state=$state HTTP/1.1\r\nHost: $host:$port\r\n" +
                "Connection: close\r\nAccept: text/plain\r\n\r\n", request.takeRequestBytes()!!.toString(Charsets.US_ASCII))
            assertNull(grant.takeIncoming(ticket, 16))
            assertNull(grant.interceptTicket(callback, source, true, true, "GET", 16, true))
        }
    }

    @Test fun incomingBackgroundNativeLoopbackReceiverGetsExactPathQueryAndHost() {
        for ((host, address) in listOf("localhost" to byteArrayOf(127,0,0,1),
            "127.0.0.1" to byteArrayOf(127,0,0,1),
            "[::1]" to ByteArray(16).also { it[15]=1 })) {
            ServerSocket(0, 1, InetAddress.getByAddress(address)).use { listener ->
                listener.soTimeout = 4000
                val route = "http://$host:${listener.localPort}/oauth/callback"
                val grant = BrowserOAuthLoopback()
                val initial = incomingAuthorization(route)
                assertTrue(grant.arm(initial, 10, incoming = true))
                val src = grant.incomingSource(initial, null, 11)
                val target = "$route?code=synthetic%2Bonly&state=$state"
                val ticket = grant.interceptTicket(target, src, true, true, "GET", 11, true)!!
                val callback = grant.takeIncoming(ticket, 12)!!
                val received = FutureTask {
                    listener.accept().use { connection ->
                        connection.soTimeout = 4000
                        val input = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val lines = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        connection.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        lines
                    }
                }
                Thread(received, "owned-loopback-fixture").start()
                assertEquals(OAuthDeliveryResult.Delivered, deliverOAuthLoopback(callback))
                assertEquals(listOf("GET /oauth/callback?code=synthetic%2Bonly&state=$state HTTP/1.1",
                    "Host: $host:${listener.localPort}", "Connection: close", "Accept: text/plain"),
                    received.get(4, TimeUnit.SECONDS))
            }
        }
    }

    /** Both families are locally reserved at the same port first. Closing
     * the unused family proves its own refused connection rather than relying
     * on an assumption about the host's localhost resolution order. */
    private fun admittedFamilyCallback(host: String, port: Int): BrowserOAuthCallback {
        val route = "http://$host:$port/oauth/callback"
        val initial = incomingAuthorization(route)
        val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(initial, 10, incoming = true)) }
        val source = grant.incomingSource(initial, null, 11)
        val target = "$route?code=synthetic%2Bonly&state=$state"
        val ticket = grant.interceptTicket(target, source, true, true, "GET", 11, true)!!
        return grant.takeIncoming(ticket, 12)!!
    }

    private val ipv4Loopback get() = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val ipv6Loopback get() = InetAddress.getByAddress(ByteArray(16).also { it[15] = 1 })

    private fun assertNoConnection(listener: ServerSocket) {
        listener.soTimeout = 250
        try {
            listener.accept().close()
            fail("Unexpected replay or alternate literal receiver connection")
        } catch (_: java.net.SocketTimeoutException) { }
    }

    @Test fun localhostFallsBackToIpv6OnlyAfterRefusedIpv4Connect() {
        ServerSocket(0, 1, ipv6Loopback).use { listener ->
            // No competing IPv4 listener on this exact port; release it before delivery.
            ServerSocket(listener.localPort, 1, ipv4Loopback).close()
            listener.soTimeout = 4000
            val request = admittedFamilyCallback("localhost", listener.localPort)
            val received = FutureTask {
                listener.accept().use { connection ->
                    connection.soTimeout = 3000
                    val input = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val lines = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                    connection.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    lines
                }
            }
            Thread(received, "owned-localhost-ipv6-fixture").apply { isDaemon = true }.start()
            assertEquals(OAuthDeliveryResult.Delivered, deliverOAuthLoopback(request))
            assertEquals(listOf("GET /oauth/callback?code=synthetic%2Bonly&state=$state HTTP/1.1",
                "Host: localhost:${listener.localPort}", "Connection: close", "Accept: text/plain"),
                received.get(4, TimeUnit.SECONDS))
            assertEquals(OAuthDeliveryResult.Consumed, deliverOAuthLoopback(request))
            assertNoConnection(listener)
        }
    }

    @Test fun explicitIpv4AndIpv6NeverChangeLiteralFamilies() {
        for ((live, unused, literal) in listOf(Triple(ipv6Loopback, ipv4Loopback, "127.0.0.1"),
            Triple(ipv4Loopback, ipv6Loopback, "[::1]"))) {
            ServerSocket(0, 1, live).use { listener ->
                ServerSocket(listener.localPort, 1, unused).close()
                val request = admittedFamilyCallback(literal, listener.localPort)
                assertEquals(OAuthDeliveryResult.IoFailure(OAuthTransportStage.CONNECT), deliverOAuthLoopback(request))
                assertEquals(OAuthDeliveryResult.Consumed, deliverOAuthLoopback(request))
                assertNoConnection(listener)
            }
        }
    }

    @Test fun localhostNeverReplaysAfterSuccessfulConnectionAndHttpFailure() {
        ServerSocket(0, 1, ipv6Loopback).use { alternate ->
            ServerSocket(alternate.localPort, 1, ipv4Loopback).use { primary ->
                primary.soTimeout = 4000
                val request = admittedFamilyCallback("localhost", primary.localPort)
                val received = FutureTask {
                    primary.accept().use { connection ->
                        connection.soTimeout = 3000
                        val input = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val lines = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        connection.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        lines
                    }
                }
                Thread(received, "owned-localhost-no-replay-fixture").apply { isDaemon = true }.start()
                assertEquals(OAuthDeliveryResult.HttpFailure(403), deliverOAuthLoopback(request))
                assertEquals(listOf("GET /oauth/callback?code=synthetic%2Bonly&state=$state HTTP/1.1",
                    "Host: localhost:${primary.localPort}", "Connection: close", "Accept: text/plain"),
                    received.get(4, TimeUnit.SECONDS))
                assertEquals(OAuthDeliveryResult.Consumed, deliverOAuthLoopback(request))
                assertNoConnection(alternate)
            }
        }
    }

    @Test fun betterMailMicrosoftOriginalExactLocalhostCallbackSurvivesAuthenticatedCrossOriginHop() {
        val microsoft = "https://login.microsoftonline.com"
        val original = incomingAuthorization("http://localhost:$port",
            "$microsoft/common/oauth2/v2.0/authorize")
        val grant = BrowserOAuthLoopback()
        assertTrue(grant.arm(original, 10, incoming = true))
        grant.observeHttps("$microsoft/common/login", 11)
        grant.observeHttps("https://login.live.com/synthetic", 12)
        val source = grant.incomingSource("https://login.live.com/synthetic", "$microsoft/common/login", 13)
        assertEquals("https://login.live.com", source)
        val exact = callback(query = "code=owned%2Bcode&state=$state")
        val ticket = grant.interceptTicket(exact, source, true, true, "GET", 14, true)!!
        assertNotNull(grant.takeIncoming(ticket, 15))
        assertFalse(BrowserOAuthLoopback().arm(original.replace("&client_id=synthetic_client", ""),16, incoming = true))
        assertTrue(grant.arm(original, 20, incoming = true))
        assertFalse(grant.arm(incomingAuthorization("http://localhost:$port/new"),21))
        assertNull(grant.incomingSource(original,null,22))
    }

    @Test fun activeOrRetiredOriginalStateRefusesOnlyLoopbackResponseRendererAccess() {
        val route = "http://localhost:$port/owned/callback"
        val initial = incomingAuthorization(route)
        val wrong = listOf("https://localhost/owned/callback", "https://localhost:443/owned/callback",
            "https://127.0.0.2:$port/owned/callback", "https://[0:0:0:0:0:0:0:1]:$port/owned/callback",
            "https://[::ffff:127.0.0.1]:$port/owned/callback", "https://localhost.:$port/owned/callback",
            "https://127.0.0.1.:$port/owned/callback")
        fun response(target: String) = "$target?code=owned_fixture&state=$state"
        val grant = BrowserOAuthLoopback()
        for (target in wrong) assertFalse(grant.refusesRendererResponse(response(target), 1))
        assertTrue(grant.arm(initial, 10, incoming = true))
        val source = grant.incomingSource(initial, null, 11)
        for (target in wrong) {
            val address = response(target)
            assertTrue(grant.refusesWrongLoopbackResponse(address, 12))
            assertTrue(grant.refusesRendererResponse(address, 12))
            assertNull(grant.interceptTicket(address, source, true, true, "GET", 12, true))
            assertFalse(grant.refusesRendererResponse(address.replace(state, "Different_State_123456789"), 12))
        }
        assertFalse(grant.refusesRendererResponse("https://localhost/health?code=diagnostic",12))
        assertFalse(grant.refusesRendererResponse("https://localhost/health?state=$state",12))
        assertFalse(grant.refusesRendererResponse(response("https://localhost.example.test:$port/owned/callback"),12))
        assertFalse(grant.refusesRendererResponse(response("https://192.168.1.8:$port/owned/callback"),12))
        val worker = FutureTask {
            wrong.all { grant.refusesRendererResponse(response(it),12) } &&
                !grant.refusesRendererResponse("https://localhost/health?code=diagnostic",12)
        }
        Thread(worker,"owned-renderer-denial-fixture").start()
        assertTrue(worker.get(2,TimeUnit.SECONDS))
        val exact = response(route)
        assertTrue(grant.refusesRendererResponse(exact,12))
        assertFalse(grant.refusesWrongLoopbackResponse(exact,12))
        val ticket = grant.interceptTicket(exact, source, true, true, "GET", 12, true)!!
        assertNotNull(grant.takeIncoming(ticket,13))
        assertTrue(grant.refusesRendererResponse(response(wrong.first()),14))
        assertTrue(grant.refusesWrongLoopbackResponse(response(wrong.first()),14))
        assertFalse(grant.refusesRendererResponse(response(wrong.first()),180_011))
        assertFalse(grant.refusesRendererResponse(response(wrong.first()),180_012))
    }

    @Test fun genericEntryWithoutIncomingAuthorityOrValidProofCannotDispatch() {
        val route = "http://127.0.0.1:$port/auth/callback"
        val initial = incomingAuthorization(route)
        assertFalse(BrowserOAuthLoopback().arm(initial, 10))
        for (bad in listOf(initial.replace("S256", "plain"),
            incomingAuthorization(route.replace("127.0.0.1", "127.0.0.2")),
            incomingAuthorization(route.replace("127.0.0.1", "localhost.")),
            incomingAuthorization("$route/../callback"),
            incomingAuthorization("$route/%2Fother"),
            incomingAuthorization("$route?state=preloaded"),
            incomingAuthorization("$route?app=owned&app=duplicate"))) {
            assertFalse(BrowserOAuthLoopback().arm(bad, 10, incoming = true))
        }
        val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(initial, 10, incoming = true)) }
        grant.clear()
        assertNull(grant.incomingSource(initial, null, 11))
        assertTrue(grant.arm(initial, 20, incoming = true))
        assertNull(grant.incomingSource(initial, null, 180_021))
        val wrong = "https://127.0.0.1:$port/auth/callback?code=x&state=$state"
        assertTrue(incomingLocalOAuthCallback(wrong))
        assertNull(BrowserAddress.navigationUri(wrong))
        assertNull(BrowserIncomingLink.receive(wrong, wrong, 20))
        val ordinary = "https://127.0.0.1:$port/health?code=diagnostic"
        assertFalse(incomingLocalOAuthCallback(ordinary))
        assertEquals(ordinary, BrowserAddress.restorableUrl(ordinary))
    }

    @Test fun exactProviderRedirectRequiresOneShotExplicitAdmission() {
        val grant = BrowserOAuthLoopback()
        assertNull(grant.interceptTicket(callback(), provider, true, true, "GET", 1))
        assertTrue(grant.arm(authorize(), 10))
        grant.observeHttps("$provider/signin", 20)
        val ticket = grant.interceptTicket(callback(), provider, true, true, "GET", 30)!!
        assertTrue(grant.owns(ticket, 31))
        assertNull(grant.interceptTicket(callback(), provider, true, true, "GET", 31))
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
            assertNull(grant.interceptTicket(url, provider, true, true, "GET", 20))
        }
        val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(), 10)) }
        assertNull(grant.interceptTicket(callback(), "https://other.example.test", true, true, "GET", 20))
        assertNull(grant.interceptTicket(callback(), provider, false, true, "GET", 20))
        assertNull(grant.interceptTicket(callback(), provider, true, false, "GET", 20))
        assertNull(grant.interceptTicket(callback(), provider, true, true, "POST", 20))
        assertNotNull(grant.interceptTicket(callback(query = "error=access_denied&state=$state"), provider, true, true, "GET", 20))
    }

    @Test fun rejectsInvalidAuthorizationAndRetiresOnExpiryCancelOrNavigation() {
        for (bad in listOf(authorize(port = 80),
            authorize(entry = "https://accounts.google.com.evil.example/o/oauth2/v2/auth"),
            authorize(entry = "$provider/unrelated"), authorize(extra = "&state=$state"),
            authorize().replace("S256", "plain"), authorize().replace("response_type=code", "response_type=token"))) {
            assertFalse(BrowserOAuthLoopback().arm(bad, 10))
        }
        val grant = BrowserOAuthLoopback()
        assertTrue(grant.arm(authorize(), 10))
        grant.observeHttps("https://other.example.test", 20)
        assertNull(grant.interceptTicket(callback(), provider, true, true, "GET", 30))
        assertTrue(grant.arm(authorize(), 40))
        assertNull(grant.interceptTicket(callback(), provider, true, true, "GET", 180_041))
        assertTrue(grant.arm(authorize(), 50))
        var ticket = grant.interceptTicket(callback(), provider, true, true, "GET", 60)!!
        assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 60))
        grant.discard(ticket)
        assertNull(grant.confirm(ticket, 61))
        assertTrue(grant.arm(authorize(), 70))
        ticket = grant.interceptTicket(callback(), provider, true, true, "GET", 75)!!
        assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 75))
        assertNull(grant.confirm(ticket, 180_071))
        assertTrue(grant.arm(authorize(), 80))
        ticket = grant.interceptTicket(callback(), provider, true, true, "GET", 81)!!
        assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 81))
        grant.observeHttps("$provider/new", 82)
        assertNull(grant.confirm(ticket, 83))
    }

    @Test fun explicitMalformedReplacementRetiresPriorSameProviderAuthorizationButOrdinaryHopDoesNot() {
        val microsoft = "https://login.microsoftonline.com"
        val entry = "$microsoft/common/oauth2/v2.0/authorize"
        val grant = BrowserOAuthLoopback()
        val replacement = authorize(entry = entry).replace(state, "Replacement_Synthetic_State_987654321")
        val malformed = listOf(replacement.replace("S256", "plain"),
            "$replacement&padding=${"x".repeat(16 * 1024)}", "$replacement#fragment",
            "$replacement&invalid=%zz")
        for ((index, address) in malformed.withIndex()) {
            val now = 10L + index * 10
            assertTrue(grant.arm(authorize(entry = entry), now))
            assertTrue(explicitOAuthAuthorizationEndpoint(address))
            if (index == 0) assertTrue(knownOAuthAuthorizationEntry(address))
            else assertFalse(knownOAuthAuthorizationEntry(address))
            assertFalse(grant.arm(address, now + 1))
            grant.observeHttps(address, now + 2)
            assertNull(grant.interceptTicket(callback(), microsoft, true, true, "GET", now + 3))
        }

        assertTrue(grant.arm(authorize(entry = entry), 100))
        val ordinary = "$microsoft/common/login"
        assertFalse(explicitOAuthAuthorizationEndpoint(ordinary))
        assertFalse(explicitOAuthAuthorizationEndpoint("$entry/other?state=$state"))
        assertFalse(explicitOAuthAuthorizationEndpoint("https://login.microsoftonline.com.evil.example/common/oauth2/v2.0/authorize?state=$state"))
        assertFalse(grant.arm(ordinary, 101))
        grant.observeHttps(ordinary, 102)
        // Re-observing the admitted entry or same-provider sign-in hop is
        // not a new explicit authorization and must preserve the attempt.
        grant.observeHttps(authorize(entry = entry), 103)
        assertNotNull(grant.interceptTicket(callback(), microsoft, true, true, "GET", 104))
    }

    @Test fun malformedMicrosoftAuthorizationIsSensitiveWithoutReceiverAdmission() {
        val microsoft = "https://login.microsoftonline.com"
        val entry = "$microsoft/common/oauth2/v2.0/authorize"
        val valid = authorize(entry = entry)
        val malformed = listOf("$valid#synthetic_fragment", "$valid&padding=${"x".repeat(17 * 1024)}",
            "$valid&bad=%zz")
        for (address in malformed) {
            assertTrue(explicitOAuthAuthorizationEndpoint(address))
            assertFalse(knownOAuthAuthorizationEntry(address))
            assertFalse(BrowserOAuthLoopback().arm(address, 10))
            assertTrue(sensitiveOAuthAddress(address))
            assertTrue(sensitiveOAuthAddress(address.substringAfter("://"))) // raw unsaved editor draft
            assertTrue(sensitiveOAuthAddress(address.replace("https://", "http://"))) // normalized predecessor
            assertNull(retainedBrowserAddress(address))
            assertNull(BrowserAddress.historyUrl(address))
            assertTrue(sensitiveOAuthHistory(sequenceOf("https://example.invalid/" to address)))
            val privacy = BrowserOAuthPrivacy()
            privacy.observe(address)
            assertTrue(privacy.historySensitive)
            assertTrue(privacy.currentSensitive("$microsoft/common/login"))
            assertNull(privacy.stableAddress(address))
            assertNull(privacy.stableAddress("$microsoft/common/login"))
            val ordinary = "https://example.invalid/next"
            privacy.observe(ordinary)
            assertFalse(privacy.currentSensitive(ordinary))
            assertEquals(ordinary, privacy.stableAddress(ordinary))
        }
        for (ordinary in listOf("$microsoft/common/login?view=synthetic",
                "$entry/other?state=synthetic",
                "https://login.microsoftonline.com.evil.example/common/oauth2/v2.0/authorize?state=synthetic",
                "https://login.microsoftonline.com:444/common/oauth2/v2.0/authorize?state=synthetic",
                "$microsoft/common/oauth2/v2.0/%61uthorize?state=synthetic")) {
            assertFalse(explicitOAuthAuthorizationEndpoint(ordinary))
            assertFalse(sensitiveOAuthAddress(ordinary))
            assertFalse(sensitiveOAuthAddress(ordinary.substringAfter("://")))
            assertEquals(ordinary, retainedBrowserAddress(ordinary))
            val privacy = BrowserOAuthPrivacy().also { it.observe(ordinary) }
            assertFalse(privacy.historySensitive)
            assertEquals(ordinary, privacy.stableAddress(ordinary))
        }
        // Privacy recognition does not alter the valid receiver route.
        val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(valid, 20)) }
        assertNotNull(grant.interceptTicket(callback(), microsoft, true, true, "GET", 21))
    }

    @Test fun secureOrNormalizedCallbackShapesCannotNavigateSearchPersistOrEnterReceiverPath() {
        val secure = "https://localhost:$port/"
        val callbacks = listOf(
            "$secure?code=synthetic_only&state=$state",
            "$secure?%63ode=synthetic_only",
            "$secure#error=synthetic_only",
            "$secure?view=main#access_token=synthetic_only",
            "$secure?id_token=synthetic_only",
            "$secure?refresh_token=synthetic_only",
            "HTTPS://LOCALHOST:$port/?code=synthetic_only",
            "https://localhost:0$port/?code=synthetic_only",
            "https://localhost.:$port/?code=synthetic_only",
            "HTTPS://LOCALHOST.:0$port/?code=synthetic_only",
            "${secure}./?code=synthetic_only",
            "${secure}%2e?code=synthetic_only",
            "${secure}health/..?code=synthetic_only",
            "${secure}health/%2e%2e?code=synthetic_only",
            "${secure}health/.%2E?code=synthetic_only",
            "${secure}health/%2e./?code=synthetic_only",
            "${secure}a/../%2e?code=synthetic_only",
            "${secure}/..?code=synthetic_only",
        )
        for (address in callbacks) {
            assertTrue(incomingLocalOAuthCallback(address))
            assertTrue(nonReceiverLocalOAuthCallback(address))
            val bare = address.substringAfter("://")
            assertTrue(incomingLocalOAuthCallbackInput(bare))
            assertTrue(incomingLocalOAuthCallbackInput(" $address "))
            assertTrue(sensitiveOAuthAddress(address))
            assertTrue(sensitiveOAuthAddress(bare))
            assertNull(BrowserAddress.navigationUri(address))
            assertNull(BrowserAddress.fromInput(address))
            assertNull(BrowserAddress.fromInput(bare))
            assertNull(BrowserAddress.fromOmnibox(address))
            assertNull(BrowserAddress.fromOmnibox(bare))
            assertNull(BrowserAddress.restorableUrl(address))
            assertNull(retainedBrowserAddress(address))
            assertNull(BrowserIncomingLink.receive(address, address, 10))
            assertNull(BrowserIncomingLink.restore(address, 10))
            val privacy = BrowserOAuthPrivacy()
            assertTrue(privacy.currentSensitive(address))
            assertNull(privacy.stableAddress(address))
            privacy.observe(address)
            assertTrue(privacy.historySensitive)
            assertTrue(sensitiveOAuthHistory(sequenceOf(address to "https://example.test/")))
            assertNull(privacy.stableAddress(address))
            val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(), 10)) }
            assertNull(grant.interceptTicket(address, provider, true, true, "GET", 11))
        }
        // The already-admitted HTTP receiver route remains the sole way to
        // dispatch a callback; ordinary HTTPS localhost pages still navigate.
        assertFalse(nonReceiverLocalOAuthCallback(callback()))
        assertTrue(nonReceiverLocalOAuthCallback(callback() + "#fragment"))
        for (ordinary in listOf(secure, "$secure?view=main", "${secure}health?code=diagnostic",
                "https://localhost.:0$port/?view=main",
                "${secure}/?code=diagnostic", "${secure}//?code=diagnostic",
                "${secure}/./?code=diagnostic", "${secure}health//..?code=diagnostic",
                "${secure}%2f?code=diagnostic", "${secure}health/.?code=diagnostic",
                "https://localhost.example.test:$port/?code=diagnostic")) {
            assertFalse(incomingLocalOAuthCallback(ordinary))
            assertFalse(sensitiveOAuthAddress(ordinary))
            assertEquals(ordinary, BrowserAddress.fromInput(ordinary))
            assertEquals(ordinary, BrowserAddress.restorableUrl(ordinary))
            assertEquals(ordinary, retainedBrowserAddress(ordinary))
        }
        val admitted = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(), 10)) }
        // Redaction treats equivalent spellings as callback-shaped, but
        // that must never add them to exact receiver authorization.
        for (alias in listOf("http://localhost:0$port/?code=synthetic_only&state=$state",
                "http://localhost.:$port/?code=synthetic_only&state=$state",
                "http://localhost:$port/./?code=synthetic_only&state=$state",
                "http://localhost:$port/%2e?code=synthetic_only&state=$state",
                "http://localhost:$port/health/..?code=synthetic_only&state=$state")) {
            assertTrue(incomingLocalOAuthCallback(alias))
            assertTrue(nonReceiverLocalOAuthCallback(alias))
            assertFalse(localOAuthCallbackAddress(alias))
            assertNull(admitted.interceptTicket(alias, provider, true, true, "GET", 11))
        }
        val paddedEntry = authorize().replace("localhost%3A$port", "localhost%3A0$port")
        assertNotEquals(authorize(), paddedEntry)
        assertFalse(BrowserOAuthLoopback().arm(paddedEntry, 10))
        assertFalse(BrowserOAuthLoopback().arm(authorize(host = "localhost."), 10))
        assertNotNull(admitted.interceptTicket(callback(), provider, true, true, "GET", 11))

        // A malformed unrelated value never permits the exact callback
        // shape to survive as an editable or recreation draft.
        for (malformed in listOf("$secure?bad=%zz&code=synthetic_only",
                "$secure?code=synthetic_only&bad=%zz",
                "$secure?bad=%zz#?id_token=synthetic_only",
                "https://localhost:0$port/health/..?bad=%&error=synthetic_only",
                "$secure?bad=\u0001&refresh_token=synthetic_only")) {
            val bare = malformed.substringAfter("://")
            assertTrue(incomingLocalOAuthCallback(malformed))
            assertTrue(nonReceiverLocalOAuthCallback(malformed))
            assertTrue(incomingLocalOAuthCallbackInput(bare))
            assertTrue(sensitiveOAuthAddress(malformed))
            assertTrue(sensitiveOAuthAddress(bare))
            assertNull(BrowserAddress.fromInput(malformed))
            assertNull(BrowserAddress.fromOmnibox(bare))
            assertNull(retainedBrowserAddress(malformed))
            assertNull(BrowserIncomingLink.receive(malformed, null, 10))
            assertNull(BrowserOAuthPrivacy().stableAddress(malformed))
        }
        assertFalse(incomingLocalOAuthCallback("$secure?view=%zz"))
        assertFalse(sensitiveOAuthAddress("$secure?view=%zz"))

        // The receiver's size limit is not permission to render or retain
        // a callback-shaped HTTPS URL that happens to exceed it.
        val oversized = "$secure?view=" + "x".repeat(BrowserAddress.MAX_RETAINED_ADDRESS_CHARS) + "&code=synthetic_only"
        assertTrue(nonReceiverLocalOAuthCallback(oversized))
        assertNull(BrowserAddress.navigationUri(oversized))
        assertNull(retainedBrowserAddress(oversized))
        assertNull(BrowserIncomingLink.receive(oversized, oversized, 10))
    }

    @Test fun temporaryWindowFocusLossDefersOnlyOneExplicitPrompt() {
        val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(), 10)) }
        val ticket = grant.interceptTicket(callback(), provider, true, true, "GET", 20)!!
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
            val ticket = grant.interceptTicket(callback(), provider, true, true, "GET", start + 1)!!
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
        val previous = grant.interceptTicket(callback(), provider, true, true, "GET", 20)!!
        assertNull(grant.nextPrompt(previous, { provider }, true, false, true, 21))
        assertTrue(grant.arm(authorize(), 30))
        val replacement = grant.interceptTicket(callback(), provider, true, true, "GET", 31)!!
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
            val ticket = grant.interceptTicket(callback(port = localPort), provider, true, true, "GET", 11)!!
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
            assertEquals(OAuthDeliveryResult.Delivered, deliverOAuthLoopback(request))
            assertEquals(listOf("GET /?code=synthetic_only&state=$state HTTP/1.1",
                "Host: localhost:$localPort", "Connection: close", "Accept: text/plain"), received.get(4, TimeUnit.SECONDS))
            // The same object is consumed even if accidentally handed to transport again.
            assertEquals(OAuthDeliveryResult.Consumed, deliverOAuthLoopback(request))
        }
    }

    @Test fun cancellationAndUnreadableReceiverShareTheBoundedOwnedTransport() {
        for (cancelled in listOf(true, false)) {
            ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { server ->
                server.soTimeout = 3000
                val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(port = server.localPort), 10)) }
                val ticket = grant.interceptTicket(callback(port = server.localPort), provider, true, true, "GET", 11)!!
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
                    assertEquals(if (cancelled) OAuthDeliveryResult.Cancelled else OAuthDeliveryResult.Timeout(OAuthTransportStage.READ),
                        delivery.get(if (cancelled) 2L else 6L, TimeUnit.SECONDS))
                    val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    if (!cancelled) assertTrue("Deadline did not fire at four seconds: $elapsed", elapsed in 3500..6000)
                    assertEquals(OAuthDeliveryResult.Consumed, deliverOAuthLoopback(request))
                } finally {
                    cancellation.cancel()
                    release.countDown()
                    receiver.get(2, TimeUnit.SECONDS)
                }
            }
        }
    }


    @Test fun diagnosticReasonsDoNotGrantAuthorityOrConsumeTheOriginalReceipt() {
        val grant = BrowserOAuthLoopback()
        fun reason(address: String, source: String? = provider, redirect: Boolean = true,
            main: Boolean = true, method: String = "GET", now: Long = 20) =
            (grant.intercept(address, source, redirect, main, method, now) as OAuthAdmission.Rejected).reason
        assertSame(OAuthAdmission.NotCallback,
            grant.intercept("fixture-app://ordinary", provider, true, true, "GET", 9))
        assertEquals(OAuthAdmissionFailure.NO_RECEIPT, reason(callback()))
        assertTrue(grant.arm(authorize(), 10))
        assertEquals(OAuthAdmissionFailure.NOT_REDIRECT, reason(callback(), redirect = false))
        assertEquals(OAuthAdmissionFailure.NOT_MAIN_FRAME, reason(callback(), main = false))
        assertEquals(OAuthAdmissionFailure.WRONG_METHOD, reason(callback(), method = "POST"))
        assertEquals(OAuthAdmissionFailure.WRONG_PROVIDER, reason(callback(), source = "https://other.example.test"))
        assertEquals(OAuthAdmissionFailure.WRONG_SCHEME, reason(callback().replace("http:", "https:")))
        assertEquals(OAuthAdmissionFailure.WRONG_HOST, reason(callback(host = "127.0.0.1")))
        assertEquals(OAuthAdmissionFailure.WRONG_PORT, reason(callback(port = port + 1)))
        assertEquals(OAuthAdmissionFailure.WRONG_PATH, reason(callback().replace("/?", "/different?")))
        assertEquals(OAuthAdmissionFailure.MALFORMED_RESPONSE, reason(callback(query = "code=a&code=b&state=$state")))
        assertEquals(OAuthAdmissionFailure.TOKEN_RESPONSE, reason(callback(query = "access_token=synthetic&state=$state")))
        assertEquals(OAuthAdmissionFailure.MISSING_STATE, reason(callback(query = "code=synthetic")))
        assertEquals(OAuthAdmissionFailure.INVALID_STATE, reason(callback(query = "code=synthetic&state=short")))
        assertEquals(OAuthAdmissionFailure.STATE_MISMATCH, reason(callback(query = "code=synthetic&state=Different_Synthetic_State_123456")))
        assertEquals(OAuthAdmissionFailure.INVALID_RESPONSE, reason(callback(query = "code=a&error=b&state=$state")))
        assertSame(OAuthAdmission.NotCallback,
            grant.intercept("fixture-app://ordinary", provider, true, true, "GET", 20))
        val admitted = grant.intercept(callback(), provider, true, true, "GET", 21) as OAuthAdmission.Admitted
        assertSame(admitted.ticket, grant.nextPrompt(admitted.ticket, { provider }, true, true, true, 21))
        assertNotNull(grant.confirm(admitted.ticket, 22))
        assertEquals(OAuthAdmissionFailure.NO_RECEIPT, reason(callback(), now = 23))
        assertTrue(grant.arm(authorize(), 30))
        assertEquals(OAuthAdmissionFailure.EXPIRED, reason(callback(), now = 180_031))
        assertEquals(OAuthAdmissionFailure.NO_RECEIPT, reason(callback(), now = 180_032))
    }

    @Test fun incomingDiagnosticDistinguishesWrongOwnerAndExactOriginalParameters() {
        val grant = BrowserOAuthLoopback()
        val route = "http://localhost:$port/callback?app=owned"
        val initial = incomingAuthorization(route)
        val origin = "https://identity.example.test"
        assertTrue(grant.arm(initial, 10, incoming = true))
        val valid = "$route&code=synthetic&state=$state"
        val invalid = valid.replace("app=owned", "app=other")
        fun rejected(address: String, owner: Boolean) =
            (grant.intercept(address, origin, true, true, "GET", 20, owner) as OAuthAdmission.Rejected).reason
        assertEquals(OAuthAdmissionFailure.OWNER_CHANGED, rejected(valid, false))
        assertEquals(OAuthAdmissionFailure.WRONG_BASE_QUERY, rejected(invalid, true))
        assertEquals(OAuthAdmissionFailure.WRONG_PORT,
            grant.refusalReason(valid.replace(":$port", ":${port + 1}"), 20))
        assertEquals(OAuthAdmissionFailure.WRONG_SCHEME,
            grant.refusalReason(valid.replace("http:", "https:"), 20))
        val admitted = grant.intercept(valid, origin, true, true, "GET", 21, true) as OAuthAdmission.Admitted
        assertNotNull(grant.takeIncoming(admitted.ticket, 21))
        assertNull(grant.takeIncoming(admitted.ticket, 22))
    }

    @Test fun nativeReceiverDiagnosticsClassifyActualStatusEofAndConnectFailure() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        fun request(localPort: Int): BrowserOAuthCallback {
            val grant = BrowserOAuthLoopback().also { assertTrue(it.arm(authorize(port = localPort), 10)) }
            val ticket = grant.interceptTicket(callback(port = localPort), provider, true, true, "GET", 11)!!
            assertSame(ticket, grant.nextPrompt(ticket, { provider }, true, true, true, 11))
            return grant.confirm(ticket, 12)!!
        }
        for ((line, expected) in listOf(
            "HTTP/1.1 403 Forbidden\r\n" to OAuthDeliveryResult.HttpFailure(403),
            "HTTP/1.1 302 Found\r\n" to OAuthDeliveryResult.HttpFailure(302),
            "not HTTP\r\n" to OAuthDeliveryResult.InvalidStatus,
            "" to OAuthDeliveryResult.ReceiverClosed)) {
            ServerSocket(0, 1, loopback).use { server ->
                server.soTimeout = 3000
                val callback = request(server.localPort)
                // Read the full bounded request before writing the exact synthetic response.
                val owned = FutureTask {
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        var ended = false
                        repeat(8) {
                            if (!ended && input.readLine().isNullOrEmpty()) ended = true
                        }
                        assertTrue(ended)
                        socket.getOutputStream().write(line.toByteArray(Charsets.US_ASCII))
                        socket.getOutputStream().flush()
                    }
                }
                Thread(owned, "SyntheticOAuthStatus").apply { isDaemon = true }.start()
                assertEquals(expected, deliverOAuthLoopback(callback))
                owned.get(4, TimeUnit.SECONDS)
                assertEquals(OAuthDeliveryResult.Consumed, deliverOAuthLoopback(callback))
            }
        }
        // The exact owned local port was reserved and closed, no external network.
        val closedPort = ServerSocket(0, 1, loopback).use { it.localPort }
        assertEquals(OAuthDeliveryResult.IoFailure(OAuthTransportStage.CONNECT), deliverOAuthLoopback(request(closedPort)))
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
