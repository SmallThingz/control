package dev.aicore.app.phone.browser

import dev.aicore.app.phone.browser.cdp.InstalledCdpEndpoint
import dev.aicore.app.phone.browser.cdp.OwnedCdpUserService
import dev.aicore.app.phone.browser.cdp.browserDebuggerPath
import dev.aicore.app.phone.browser.cdp.cdpBackendAuthorized
import dev.aicore.app.phone.browser.cdp.isCdpBrokerUid
import dev.aicore.app.phone.browser.cdp.supportedCdpPage
import dev.aicore.app.phone.browser.cdp.verifiedCdpPeer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstalledCdpEndpointTest {
    @Test fun switchingBrowserOrRevokingShizukuInvalidatesAttachment() {
        var selected = chrome
        var granted = true
        var cancelled = false
        fun authorized() = cdpBackendAuthorized(chrome, selected, cancelled) { granted }

        assertTrue(authorized())
        selected = brave
        assertFalse(authorized())
        selected = BrowserBackend.BUILT_IN
        assertFalse(authorized())
        selected = chrome
        granted = false
        assertFalse(authorized())
        granted = true
        cancelled = true
        assertFalse(authorized())
    }

    @Test fun bothGrantedShizukuBrokerModesAreEligible() {
        assertTrue(isCdpBrokerUid(0))
        assertTrue(isCdpBrokerUid(2000))
        assertFalse(isCdpBrokerUid(10200))
    }

    @Test fun probingAndReconnectingRequireTheSelectedPackagesSocketOwner() {
        assertTrue(verifiedCdpPeer(10200, 0, 10200, 301))
        assertFalse(verifiedCdpPeer(10200, 0, 10201, 301))
        assertFalse(verifiedCdpPeer(10200, 0, 10200, 0))
        assertTrue(verifiedCdpPeer(10200, 301, 10200, 301))
        assertFalse(verifiedCdpPeer(10200, 301, 10200, 302))
    }

    @Test fun browserVersionRequiresSupportedLocalCdpEndpointAndMatchingPackageWhenReported() {
        val path = "/devtools/browser/e95b1314-658b-437d-92af-877fe4134df6"
        fun parse(packageName: String, version: String, socket: String) =
            browserDebuggerPath(chrome, packageName, version, socket)

        assertEquals(path, parse(chrome, "1.3", "ws://localhost$path"))
        assertEquals("/devtools/browser", parse(chrome, "1.3", "ws://localhost/devtools/browser"))
        assertNull(parse(brave, "1.3", "ws://localhost$path"))
        assertNull(parse(chrome, "", "ws://localhost$path"))
        assertNull(parse(chrome, "1.3", ""))
        assertNull(parse(chrome, "1.3", "ws://other.example$path"))
        assertNull(parse(chrome, "1.3", "ws://localhost/devtools/page/123"))
        assertNull(parse(chrome, "1.3", "ws://localhost$path?next=not-a-path"))
    }

    @Test fun socketDiscoveryExcludesWebViewsAndFilesystemPaths() {
        val files = sequenceOf(
            "00000 @brave_devtools_remote",
            "00001 @webview_devtools_remote_1234",
            "00002 /dev/socket/devtools_remote",
            "00003 @brave_devtools_remote",
            "00004 @chrome_devtools_remote",
            "00005 @customDevTools",
        )
        assertEquals(
            listOf("chrome_devtools_remote", "com.brave.browser_devtools_remote", "brave_devtools_remote"),
            InstalledCdpEndpoint.sockets(brave, files),
        )
        assertTrue(InstalledCdpEndpoint.sockets("../browser", files).isEmpty())
    }

    @Test fun chromiumDiscoveryUsesKnownPackagesOrUpstreamBrowserComponents() {
        val tabbedActivity = "org.chromium.chrome.browser.ChromeTabbedActivity"
        for (packageName in listOf(
            "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
            "com.google.android.apps.chrome", "org.chromium.chrome",
            "com.brave.browser", "com.brave.browser_beta", "com.brave.browser_nightly",
        )) {
            assertTrue(packageName, BrowserBackend.isChromiumCandidate(packageName, null))
        }
        for (packageName in listOf("com.microsoft.emmx", "com.microsoft.emmx.beta",
            "com.microsoft.emmx.dev", "com.microsoft.emmx.canary")) {
            assertTrue(packageName, BrowserBackend.isChromiumCandidate(packageName, null))
            assertTrue(packageName, BrowserBackend.isChromiumCandidate(packageName, "com.microsoft.launcher.Main"))
        }
        assertFalse(BrowserBackend.isChromiumCandidate("com.microsoft.emmx.unverified", "com.microsoft.launcher.Main"))
        assertTrue(BrowserBackend.isChromiumCandidate("org.example.chromium", tabbedActivity))
        assertTrue(BrowserBackend.isChromiumCandidate(
            "org.example.chromium",
            "org.example.chromium.Main",
            "org.chromium.chrome.browser.document.ChromeLauncherActivity",
        ))
        assertFalse(BrowserBackend.isChromiumCandidate("org.mozilla.firefox", "org.mozilla.fenix.HomeActivity"))
        assertFalse(BrowserBackend.isChromiumCandidate("com.opera.browser", "com.opera.Opera"))
        assertTrue(BrowserBackend.isChromiumCandidate("com.opera.browser", tabbedActivity))
        assertFalse(BrowserBackend.isChromiumCandidate("../browser", tabbedActivity))
    }

    @Test fun installedOnlyControlsRequireSupportedArgumentsAndPageSchemes() {
        assertTrue(OwnedCdpUserService.validAction(chrome, "cdp_tabs", ""))
        assertFalse(OwnedCdpUserService.validAction(chrome, "cdp_tabs", "unexpected"))
        assertFalse(OwnedCdpUserService.validAction(BrowserBackend.BUILT_IN, "cdp_tabs", ""))
        assertTrue(OwnedCdpUserService.validAction(chrome, "cdp_select", "tab-14"))
        assertFalse(OwnedCdpUserService.validAction(chrome, "cdp_select", "../../browser"))
        assertFalse(OwnedCdpUserService.validAction(chrome, "cdp_open", "chrome://settings/"))
        assertTrue(supportedCdpPage("about:blank"))
        assertTrue(supportedCdpPage("https://example.com/"))
        assertFalse(supportedCdpPage("file:///data/local/tmp/sample.html"))
    }

    @Test fun externalDomControlsAcceptOnlyTypedArguments() {
        val ref = "12345678-1234-1234-1234-123456789abc"
        assertTrue(OwnedCdpUserService.validAction(chrome, "cdp_snapshot", ""))
        assertTrue(OwnedCdpUserService.validAction(chrome, "cdp_click", ref))
        assertTrue(OwnedCdpUserService.validAction(chrome, "cdp_fill", ref, "ordinary input"))
        assertTrue(OwnedCdpUserService.validAction(chrome, "cdp_enter", ref))
        assertTrue(OwnedCdpUserService.validAction(chrome, "cdp_scroll", "down"))
        assertFalse(OwnedCdpUserService.validAction(BrowserBackend.BUILT_IN, "cdp_snapshot", ""))
        assertFalse(OwnedCdpUserService.validAction(chrome, "cdp_click", "form > input"))
        assertFalse(OwnedCdpUserService.validAction(chrome, "cdp_fill", ref))
        assertFalse(OwnedCdpUserService.validAction(chrome, "cdp_enter", ref, "unexpected"))
        assertFalse(OwnedCdpUserService.validAction(chrome, "cdp_scroll", "1000"))
        assertFalse(OwnedCdpUserService.validAction(chrome, "Runtime.evaluate", "alert(1)"))
    }

    private companion object {
        const val chrome = "com.android.chrome"
        const val brave = "com.brave.browser"
    }
}
