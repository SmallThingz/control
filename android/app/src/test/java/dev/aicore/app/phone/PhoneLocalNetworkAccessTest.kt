package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class PhoneLocalNetworkAccessTest {
    @Test fun localListenerGrantIsTarget37AndNonLoopbackOnly() {
        for (host in listOf("192.168.1.2", "10.2.3.4", "172.16.3.4", "169.254.8.9")) {
            assertTrue(host, PhoneLocalNetworkAccess.requiresListenerGrant(37, 37, host))
            assertFalse(host, PhoneLocalNetworkAccess.requiresListenerGrant(36, 37, host))
            assertFalse(host, PhoneLocalNetworkAccess.requiresListenerGrant(37, 36, host))
        }
        for (host in listOf("127.0.0.1", "127.0.0.2", "127.255.1.2", "localhost", "0.0.0.0"))
            assertFalse(host, PhoneLocalNetworkAccess.requiresListenerGrant(37, 37, host))
    }

    @Test fun deliberateBrowserLanAddressDoesNotClassifyOAuthLoopbackOrRemoteRedirect() {
        val local = listOf("http://192.168.1.2:80/", "https://10.2.3.4/", "https://172.31.2.3/",
            "http://169.254.8.9/", "https://[fd00::2]/", "http://[fe80::2]/", "http://printer.local/")
        for (url in local) {
            assertTrue(url, PhoneLocalNetworkAccess.requiresBrowserGrant(37, 37, url))
            assertFalse(url, PhoneLocalNetworkAccess.requiresBrowserGrant(36, 37, url))
        }
        for (url in listOf("http://localhost:4025/callback?code=x", "http://127.0.0.1:4556/callback",
            "http://127.0.0.2:4556/", "http://[::1]:4556/callback", "https://example.com/",
            "https://172.32.0.1/", "https://[2001:db8::2]/", "https://user@192.168.1.2/",
            "file:///192.168.1.2", "https://example.com/?next=http://192.168.1.2"))
            assertFalse(url, PhoneLocalNetworkAccess.requiresBrowserGrant(37, 37, url))
    }

    @Test fun externalBridgeOnlyRequestsForExplicitValidHttpsLanOrigin() {
        for (url in listOf("https://192.168.1.2:1234", "https://printer.local", "https://[fd00::1]:443/"))
            assertTrue(url, PhoneLocalNetworkAccess.requiresExternalBridgeGrant(37, 37, url))
        for (url in listOf("http://192.168.1.2", "https://192.168.1.2/path", "https://192.168.1.2/?secret=x",
            "https://user@192.168.1.2", "https://example.com", "http://127.0.0.1:1234"))
            assertFalse(url, PhoneLocalNetworkAccess.requiresExternalBridgeGrant(37, 37, url))
    }

    @Test fun deniedNativeOwnerDoesNotBecomeReadyAndReportsExactPermissionCause() {
        var admitted = false
        var running = false
        var starts = 0
        var stops = 0
        var permissionFailures = 0
        val owner = Any()
        val bridge = LocalPhoneBridge(startNative = { _, _ ->
            starts++
            if (!admitted) throw LocalNetworkPermissionRequired()
            running = true
            true
        }, stopNative = { stops++; running = false }, nativeRunning = { running })
        assertFalse(bridge.keepAvailable(owner, "owned", onLocalUnavailable = {
            assertTrue(it is LocalNetworkPermissionRequired); permissionFailures++
        }) { true })
        assertFalse(running)
        assertEquals(1, starts)
        assertEquals(1, permissionFailures)
        admitted = true
        assertTrue(bridge.keepAvailable(owner, "owned") { true })
        assertTrue(running)
        bridge.suspendAvailability(owner)
        admitted = false
        assertFalse(running)
        assertEquals(1, stops)
        assertFalse(bridge.keepAvailable(owner, "owned", onLocalUnavailable = {
            assertTrue(it is LocalNetworkPermissionRequired); permissionFailures++
        }) { true })
        assertFalse(running)
        assertEquals(2, permissionFailures)
    }
}
