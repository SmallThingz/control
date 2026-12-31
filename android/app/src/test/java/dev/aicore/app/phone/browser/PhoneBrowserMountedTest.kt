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
    @Test fun navigateOpenExternalTabAndRestore() {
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
        } finally {
            browser.dispose()
            exports.close()
            host.pause().stop().destroy()
        }
    }
}
