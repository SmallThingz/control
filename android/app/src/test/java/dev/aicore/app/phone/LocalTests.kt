package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMcpEndpointTest {
    @Test fun defaultUsesOnlyLoopbackAndThisVariantsMcpPort() {
        val endpoint = LocalMcpEndpoint.default
        assertEquals("127.0.0.1", endpoint.host)
        assertEquals(PhoneRuntimeEndpoints.current.mcpPort, endpoint.port)
        assertEquals(PhoneRuntimeEndpoints.current.mcpUrl, endpoint.serverUrl)
        assertNull(endpoint.publicOrigin)
        assertFalse(endpoint.toSettingsJson().has("publicOrigin"))
        assertEquals(endpoint, endpoint.toSettingsJson().toLocalMcpEndpoint())
    }

    @Test fun requiresConcreteNumericBindAddressAndDistinctUnprivilegedPort() {
        for (host in listOf("", "localhost", "0.0.0.0", "255.255.255.255", "224.0.0.1", "256.0.0.1",
            "127.00.0.1", "127.1", "0x7f000001", "::1", "192.0.2.1/24", "192.0.2.1:8100")) {
            assertNull(host, LocalMcpEndpoint.fromFields(host, "8100"))
        }
        for (port in listOf("", "1023", "65536", "0", "-1", "1e4", "1.23", "+8100", "08100",
            PhoneRuntimeEndpoints.current.pairPort.toString())) {
            assertNull(port, LocalMcpEndpoint.fromFields("192.0.2.1", port))
        }
        for (port in listOf("1024", "65535")) assertNotNull(LocalMcpEndpoint.fromFields("192.0.2.1", port))
    }

    @Test fun forwardedClientsUseAnExplicitAuthorityIndependentOfTheListener() {
        val direct = LocalMcpEndpoint("192.0.2.5", 8100)
        assertEquals("http://192.0.2.5:8100/mcp", direct.serverUrl)
        val nat = direct.copy(publicOrigin = "http://203.0.113.9:9210")
        assertEquals("http://203.0.113.9:9210", nat.publicOrigin)
        assertEquals("http://203.0.113.9:9210/mcp", nat.serverUrl)
        assertEquals(nat, nat.toSettingsJson().toLocalMcpEndpoint())
        val proxy = requireNotNull(LocalMcpEndpoint.fromFields(direct.host, "8100", "HTTPS://MCP.example.com:443/"))
        assertEquals("https://mcp.example.com", proxy.publicOrigin)
        assertEquals("https://mcp.example.com/mcp", proxy.serverUrl)
        assertEquals(direct.host, proxy.host)
        assertEquals(direct.port, proxy.port)
    }

    @Test fun refusesAmbiguousOrNonOriginPublicUrls() {
        for (origin in listOf("*", "http://*.example.com", "https://user:pass@host", "http://192.168.1.1:",
            "http://127.1", "http://0x7f000001", "http://0177.0.0.1", "http://0.0.0.0", "http://[::1]",
            "http://host:00080", "http://host:0", "http://host:65536", "https://host/path", "https://host?x",
            "https://host#x", "https://example.com%2f@host", "https://host\\@other", "file://host",
            "http://example.com\n", "https://example.com.", "http://host/path/..")) {
            assertNull(origin, LocalMcpEndpoint.fromFields("127.0.0.1", "8100", origin))
        }
    }
}

class LocalPhoneBridgeTest {
    private var running: Pair<String, String>? = null
    private var starts = 0
    private var dead = false
    private var portBusy = false
    private var unavailableLocalBearer: String? = null
    private val attemptedPairingTokens = mutableListOf<String>()
    private val events = mutableListOf<String?>()
    private val bridge = LocalPhoneBridge({ token, pair ->
        check(running == null)
        attemptedPairingTokens += pair
        if (token == unavailableLocalBearer) throw LocalListenerUnavailable()
        if (!portBusy) {
            running = token to pair
            dead = false
            starts++
        }
        !portBusy
    }, {
        check(running != null)
        running = null
    }, { running != null && !dead }, { events += it })

    @Test fun foregroundBorrowsListenerAndRevokesPairingWithoutUnbinding() {
        val service = Any()
        val visit = Any()
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        val standby = running
        assertEquals(standby?.second, bridge.open(visit, "saved", "fresh"))
        assertNull(bridge.open(Any(), "saved", "other"))
        bridge.close(Any(), disconnected = false)
        bridge.close(visit, disconnected = true)
        assertEquals(standby, running)
        assertEquals(1, starts)
        assertEquals(listOf<String?>("saved"), events)
        bridge.suspendAvailability(service)
        assertEquals(listOf<String?>("saved", null), events)
    }

    @Test fun lostDisconnectRestartsListenerAndRevokesOldSession() {
        val service = Any()
        val visit = Any()
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        assertNotNull(bridge.open(visit, "saved", "fresh"))
        bridge.close(visit, disconnected = false)
        assertEquals("saved", running?.first)
        assertEquals(2, starts)
    }

    @Test fun oneTimeControllerRestoresStandbyButDisabledStandbyDoesNotReturn() {
        val service = Any()
        val visit = Any()
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        assertEquals("differentPair", bridge.open(visit, "oneTime", "differentPair"))
        assertEquals("oneTime", running?.first)
        bridge.close(visit, disconnected = true)
        assertEquals("saved", running?.first)
        assertEquals(listOf<String?>("saved", null, "oneTime", null, "saved"), events)

        assertNotNull(bridge.open(visit, "saved", "fresh"))
        bridge.suspendAvailability(service)
        bridge.close(visit, disconnected = true)
        assertNull(running)
        assertFalse(bridge.keepAvailable(service, "saved") { false })
        assertNull(running)
    }

    @Test fun retriesBlockedBindAndRestartsExitedIdleListener() {
        val service = Any()
        portBusy = true
        assertFalse(bridge.keepAvailable(service, "saved") { true })
        assertNull(running)
        portBusy = false
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        dead = true
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        assertEquals(2, starts)
        assertEquals("saved", running?.first)
    }

    @Test fun unusedStandbyWaitsForAnAttendedOwnerAndDoesNotReportReady() {
        val service = Any()
        val visit = Any()
        assertEquals("fresh", bridge.open(visit, "oneTime", "fresh"))
        assertFalse(bridge.keepAvailable(service, "saved") { true })
        assertEquals("oneTime", running?.first)
        bridge.close(visit, disconnected = true)
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        assertEquals("saved", running?.first)
    }

    @Test fun localStartFailureRestoresStandbyBeforeReturningToTheAttendedOwner() {
        val service = Any()
        val visit = Any()
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        val standby = checkNotNull(running)
        unavailableLocalBearer = "visit"

        val requests = PhoneSessionRequests({ it() }, { it() }, { true }, { true }, { error("Admission lost") })
        var failure: Throwable? = null
        PhoneOpeningAckRecovery().submit(requests,
            work = { bridge.open(visit, "visit", "fresh") },
            capture = { error("A failed Local start requested handshake recovery") },
            schedule = { _, _ -> error("A failed Local start scheduled a retry") },
            complete = { failure = it.exceptionOrNull() })

        assertTrue(failure is LocalListenerUnavailable)
        assertEquals(standby, running)
        assertEquals(listOf<String?>("saved", null, "saved"), events)
        assertEquals(standby.second, bridge.open(visit, "saved", "other"))
        assertEquals(2, starts)
    }

    @Test fun failedStandbyRestoreDoesNotRelabelAnUnrelatedAttendedRefusal() {
        val service = Any()
        val visit = Any()
        assertTrue(bridge.keepAvailable(service, "saved") { true })
        portBusy = true
        unavailableLocalBearer = "saved"

        assertNull(bridge.open(visit, "visit", "fresh"))
        assertNull(running)
        assertEquals(listOf<String?>("saved", null), events)

        portBusy = false
        unavailableLocalBearer = null
        assertEquals("fresh", bridge.open(visit, "visit", "fresh"))
    }

    @Test fun onlyAnAttemptedLocalStartReportsTheRetryReasonAndPreservesStandby() {
        val service = Any()
        var releases = 0
        var localFailures = 0
        fun attempt(admitted: Boolean) = checkBackgroundListener(
            attempt = { bridge.keepAvailable(service, "saved", onLocalUnavailable = { localFailures++ }) { admitted } },
            release = {
                releases++
                bridge.suspendAvailability(service)
            },
        )
        unavailableLocalBearer = "saved"
        assertFalse(attempt(admitted = false))
        assertTrue(attemptedPairingTokens.isEmpty())
        assertEquals(0, localFailures)
        assertFalse(attempt(admitted = true))
        assertEquals(1, localFailures)
        assertTrue(events.isEmpty())

        unavailableLocalBearer = null
        portBusy = true
        assertFalse(attempt(admitted = true))
        assertEquals(1, localFailures)
        portBusy = false
        assertTrue(attempt(admitted = true))
        assertEquals(1, localFailures)
        assertEquals(0, releases)
        assertEquals(3, attemptedPairingTokens.size)
        assertEquals(1, attemptedPairingTokens.distinct().size)
        assertEquals(listOf<String?>("saved"), events)
    }

    @Test fun sameBearerBackgroundAdmissionUsesActiveListenerAndStopRevokesIt() {
        val service = Any()
        val visit = Any()
        val profile = "local-controller"
        val start = BackgroundControllerAdmission(profile)
        var activeProfile: String? = profile
        assertEquals("fresh", bridge.open(visit, "internal", "fresh"))
        assertTrue(bridge.keepAvailable(service, "internal") { start.current(start, activeProfile) })
        assertEquals(1, starts)
        assertEquals(listOf<String?>("internal"), events)

        activeProfile = null
        bridge.suspendAvailability(service)
        bridge.close(visit, disconnected = true)
        assertFalse(bridge.keepAvailable(service, "internal") { start.current(start, activeProfile) })
        assertNull(running)
        assertEquals(listOf<String?>("internal", null), events)
    }
}
