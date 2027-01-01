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

    @Test fun downloadManagerPreferenceLivesInTheMountedSettingsNotNavigationOverflow() = withBrowser { browser ->
        val context = browser.context
        val preference = BrowserDownloadPreference(dev.aicore.app.phone.browserContentPreferences(context))
        preference.useControl()
        val managerLabel = context.getString(dev.aicore.app.R.string.browser_download_manager)
        val downloadsLabel = context.getString(dev.aicore.app.R.string.browser_downloads_title)
        val popupField = PhoneBrowserView::class.java.getDeclaredField("popup").apply { isAccessible = true }
        fun popup() = requireNotNull(popupField.get(browser))
        fun method(name: String) = PhoneBrowserView::class.java.getDeclaredMethod(name).apply { isAccessible = true }
        // The navigation popup deliberately moves its fixed icon strip OUT of
        // the scrolling body. Traverse the real window content, not a private
        // scrolling subtree that cannot contain History/Forward/Refresh.
        fun panel(owner: Any): android.view.ViewGroup = owner.javaClass.getDeclaredField("panel")
            .apply { isAccessible = true }.get(owner) as android.view.ViewGroup
        fun mountedPanel(owner: Any): android.view.ViewGroup = panel(owner).also { view ->
            assertTrue(view.isAttachedToWindow && view.isShown && view.isLaidOut)
            assertTrue(android.view.inspector.WindowInspector.getGlobalWindowViews().any { it === view.rootView })
        }
        fun labels(owner: Any): Set<String> = mountedPanel(owner).descendants.flatMap { view ->
            val node = view.createAccessibilityNodeInfo()
            listOfNotNull(node?.text?.toString(), node?.contentDescription?.toString()).asSequence()
        }.toSet()
        fun settle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(250, java.util.concurrent.TimeUnit.MILLISECONDS)
        // Robolectric does not always transfer focus between the registered
        // Activity and PopupWindow roots. Deliver the same framework event as
        // ActivityController.windowFocusChanged, not a fake owner-admission flag.
        fun windowFocus(view: android.view.View, focused: Boolean) {
            assertTrue(view.isAttachedToWindow)
            val root = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(view, "getViewRootImpl")
            org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowViewRootImpl>(root)
                .callWindowFocusChanged(focused)
            settle()
        }
        fun restoreBrowserFocus() {
            if (!browser.hasWindowFocus()) windowFocus(browser, true)
            assertTrue(browser.hasWindowFocus())
        }
        val pkg = "fixture.mounted.downloader"
        val component = android.content.ComponentName(pkg, pkg + ".Download")
        val pm = shadowOf(context.packageManager)
        pm.addOrUpdateActivity(android.content.pm.ActivityInfo().apply {
            packageName = pkg
            name = component.className
            enabled = true
            exported = true
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = pkg
                enabled = true
                nonLocalizedLabel = "Fixture downloader"
            }
        })
        pm.addIntentFilterForActivity(component, android.content.IntentFilter(android.content.Intent.ACTION_VIEW).apply {
            addCategory(android.content.Intent.CATEGORY_DEFAULT)
            addDataScheme("https")
            addDataType("application/octet-stream")
        })
        val art = android.graphics.Color.MAGENTA
        pm.setApplicationIcon(pkg, android.graphics.drawable.ColorDrawable(art))
        try {
            method("showNavigationMenu").invoke(browser)
            settle()
            val overflow = popup()
            assertTrue(downloadsLabel in labels(overflow))
            assertFalse(managerLabel in labels(overflow))
            assertFalse(context.getString(dev.aicore.app.R.string.rc_browser_back) in labels(overflow))
            assertFalse(context.getString(dev.aicore.app.R.string.rc_browser_close_current_tab) in labels(overflow))
            val historyLabel = context.getString(dev.aicore.app.R.string.rc_browser_history)
            assertTrue(historyLabel in labels(overflow))
            val overflowPanel = mountedPanel(overflow)
            val historyAction = overflowPanel.descendants
                .filterIsInstance<smallthingz.ui.reverb.ReverbBrowserChromeActionView>()
                .map { it.accessibilityAction }.single { it.createAccessibilityNodeInfo()?.contentDescription == historyLabel }
            val node = requireNotNull(historyAction.createAccessibilityNodeInfo())
            val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
            assertTrue(historyAction.isAttachedToWindow && historyAction.isShown && historyAction.isLaidOut)
            assertTrue(historyAction.width > 0 && historyAction.height > 0 && !bounds.isEmpty)
            assertTrue(node.isVisibleToUser && node.isEnabled && node.isClickable)
            assertTrue(node.actionList.any { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK })
            assertTrue(historyAction.getGlobalVisibleRect(android.graphics.Rect()))
            if (!historyAction.hasWindowFocus()) {
                if (browser.hasWindowFocus()) windowFocus(browser, false)
                windowFocus(overflowPanel, true)
            }
            assertTrue(historyAction.hasWindowFocus())
            assertTrue(historyAction.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
            settle()
            restoreBrowserFocus()
            val historyPopup = popup()
            assertNotSame(overflow, historyPopup)
            assertTrue(historyLabel in labels(historyPopup))
            method("dismissBrowserModal").invoke(browser)
            settle()
            restoreBrowserFocus()
            method("showBrowserSettings").invoke(browser)
            settle()
            val screen = browser.descendants.filterIsInstance<BrowserSettings>().single()
            val row = screen.descendants.filterIsInstance<smallthingz.ui.reverb.ReverbBrowserPanelSettingRow>()
                .single { it.titleView.text.toString() == managerLabel }
            assertTrue(row.isAttachedToWindow && row.isShown && row.isLaidOut)
            assertEquals(context.getString(dev.aicore.app.R.string.browser_download_builtin), row.valueView.text.toString())
            assertTrue(row.performClick())
            settle()
            val chooser = popup()
            assertSame(row, chooser.javaClass.getDeclaredField("anchor").apply { isAccessible = true }.get(chooser))
            assertTrue(context.getString(dev.aicore.app.R.string.browser_download_ask) in labels(chooser))
            assertTrue(context.getString(dev.aicore.app.R.string.browser_download_builtin) in labels(chooser))
            val content = mountedPanel(chooser).descendants.filterIsInstance<smallthingz.ui.components.NativeToolbarMenuContent>().single()
            val icon = content.descendants.filterIsInstance<android.widget.ImageView>().single {
                (it.drawable as? android.graphics.drawable.ColorDrawable)?.color == art
            }
            assertNull(icon.colorFilter) // actual installed app art is not theme-tinted.
            @Suppress("UNCHECKED_CAST")
            val oldAction = requireNotNull(content.javaClass.getDeclaredField("callback").apply { isAccessible = true }
                .get(content)) as (String) -> Unit
            method("dismissBrowserModal").invoke(browser)
            settle()
            restoreBrowserFocus()
            assertTrue(browser.goBack())
            assertFalse(screen.acceptsNativeInput)
            assertNull(popupField.get(browser))
            method("showBrowserSettings").invoke(browser)
            settle()
            val replacement = browser.descendants.filterIsInstance<BrowserSettings>().single()
            assertNotSame(screen, replacement)
            // Model Ask is action 0. Deliver a retained old callback only to
            // challenge exact route ownership, not as a real accepted popup input.
            oldAction("0")
            assertTrue(preference.builtIn)
        } finally { preference.ask() }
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
