package dev.aicore.app.phone.browser

import android.app.Activity
import android.app.Application
import android.webkit.WebView
import androidx.core.view.descendants
import dev.aicore.app.phone.ControlExports
import dev.aicore.app.phone.PhoneStyle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Real Control view hierarchy, with Robolectric handling WebView requests locally. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w360dp-h740dp-mdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneBrowserMountedTest {
    private fun withBrowser(check: (PhoneBrowserView) -> Unit) {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = host.get()
        val exports = ControlExports(activity, null, {}, { null }, {}, { _, _ -> }, {})
        exports.onResume()
        assertFalse(ControlExports.browserBusy)
        val browser = PhoneBrowserView(activity, PhoneStyle(activity), ClosedBrowserTab(), {}, {}, {})
        try {
            activity.setContentView(browser)
            host.visible().windowFocusChanged(true)
            shadowOf(activity.mainLooper).idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(browser.isAttachedToWindow)
            assertTrue(browser.isShown)
            assertEquals(android.view.View.VISIBLE, browser.windowVisibility)
            browser.setBrowserForeground(true)
            assertTrue(browser.canEnableCdp)
            check(browser)
        } finally {
            browser.dispose()
            exports.close()
            host.pause().stop().destroy()
        }
    }

    @Test fun navigateOpenExternalTabAndRestore() = withBrowser { browser ->
        assertFalse(browser.goForward())
        assertFalse(browser.navigate("not a URL"))
        assertTrue(browser.navigate("example.org/docs"))
        val first = browser.descendants.filterIsInstance<WebView>().single()
        assertEquals("https://example.org/docs", shadowOf(first).lastLoadedUrl)
        assertFalse(first.settings.allowFileAccess)
        assertFalse(first.settings.allowContentAccess)
        browser.openIncomingLink("https://example.com/help", BrowserExternalReturnMode.SAME_TASK)
        val saved = browser.captureForRecreation()
        assertEquals(2, saved.tabs.size)
        assertEquals(1, saved.activeIndex)
        assertEquals(1, saved.externalIndex)
        assertFalse(browser.canEnableCdp)
        assertEquals(listOf("https://example.org/docs", "https://example.com/help"), saved.tabs.map { it.pageUrl })
        browser.setBrowserForeground(false)
        browser.restoreAfterRecreation(saved)
        browser.setBrowserForeground(true)
        assertEquals(saved.tabs.map { it.pageUrl }, browser.captureForRecreation().tabs.map { it.pageUrl })
    }

    @Test fun reloadAndResumeAfterRepeatedMemoryPressure() = withBrowser { browser ->
        assertFalse(browser.reload())
        assertTrue(browser.navigate("https://example.org/watch"))
        val web = browser.descendants.filterIsInstance<WebView>().single()
        assertTrue(browser.reload())
        assertEquals(1, shadowOf(web).reloadInvocations)
        browser.setBrowserForeground(false)
        repeat(2) { browser.trimBackgroundResources() }
        browser.setBrowserForeground(true)
        assertSame(web, browser.descendants.filterIsInstance<WebView>().single())
        assertEquals("https://example.org/watch", browser.captureForRecreation().tabs.single().pageUrl)
    }

    @Test fun backgroundPageCannotTakeOverScreenOrRequestLocation() = withBrowser { browser ->
        assertTrue(browser.navigate("https://example.org/watch"))
        val web = browser.descendants.filterIsInstance<WebView>().single()
        val chrome = requireNotNull(web.webChromeClient)
        browser.setBrowserForeground(false)
        var hidden = 0
        chrome.onShowCustomView(android.view.View(browser.context)) { hidden++ }
        chrome.onHideCustomView()
        assertEquals(1, hidden)
        val answers = mutableListOf<Pair<Boolean, Boolean>>()
        chrome.onGeolocationPermissionsShowPrompt("https://example.org") { _, allow, remember ->
            answers.add(allow to remember)
        }
        browser.setBrowserForeground(true)
        assertEquals(listOf(false to false), answers)
        assertFalse(chrome.onCreateWindow(web, false, false, android.os.Message.obtain()))
        assertEquals(1, browser.captureForRecreation().tabs.size)
    }

    @Test fun failedExternalReturnKeepsTabUntilRetrySucceeds() = withBrowser { browser ->
        assertTrue(browser.navigate("https://example.org/docs"))
        browser.openIncomingLink("https://example.com/help", BrowserExternalReturnMode.SEPARATE_TASK)
        var canMove = false
        val outcomes = mutableListOf<String>()
        browser.onExternalBack = {
            it.returnVia({ true }, { fail("Unexpected finish") }, { canMove },
                { outcomes.add("returned") }, { outcomes.add("unavailable") })
        }
        assertTrue(browser.goBack())
        assertEquals(2, browser.captureForRecreation().tabs.size)
        canMove = true
        assertTrue(browser.goBack())
        assertEquals(listOf("unavailable", "returned"), outcomes)
        assertEquals("https://example.org/docs", browser.captureForRecreation().tabs.single().pageUrl)
    }
}
