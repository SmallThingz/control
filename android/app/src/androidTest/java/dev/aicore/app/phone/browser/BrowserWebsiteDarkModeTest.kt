package dev.aicore.app.phone.browser

import android.content.Context
import android.os.Build
import android.view.ContextThemeWrapper
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebSettingsCompat
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Real WebView, with an offline page that opts into the browser's preferred color scheme. */
class BrowserWebsiteDarkModeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun followsBrowserAtFirstScriptUntilTheUserOverridesIt() {
        val context = instrumentation.targetContext
        val name = "website_initial_scheme_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val mode = BrowserWebsiteDarkMode(prefs) { true }
        val tabs = mutableListOf<WebView>()
        try {
            onMain { assumeTrue(mode.supported) }
            val first = open(context, mode, tabs)
            assertEquals("true", evaluate(first, "window.initialDark"))
            mode.setEnabled(false)
            val second = open(context, mode, tabs)
            assertEquals("false", evaluate(second, "window.initialDark"))
        } finally {
            onMain { tabs.forEach(WebView::destroy) }
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun switchesLiveDocumentsAndKeepsSiteStyleAndFormDrafts() {
        val context = instrumentation.targetContext
        val name = "website_dark_fixture_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val mode = BrowserWebsiteDarkMode(prefs)
        val tabs = mutableListOf<WebView>()
        try {
            onMain { assumeTrue("Provider supports algorithmic darkening", mode.supported) }
            val lightChrome = ContextThemeWrapper(context, android.R.style.Theme_Material_Light)
            val darkChrome = ContextThemeWrapper(context, android.R.style.Theme_Material)
            val first = open(lightChrome, mode, tabs)
            val second = open(darkChrome, mode, tabs)
            listOf(first, second).forEach { assertPage(it, dark = false) }
            evaluate(first, "document.querySelector('input').value = 'first draft'; true")
            evaluate(second, "document.querySelector('input').value = 'second draft'; true")

            onMain {
                mode.setEnabled(true)
                tabs.forEach(mode::applyTo)
            }
            assertPage(first, dark = true, draft = "first draft")
            assertPage(second, dark = true, draft = "second draft")

            val restored = BrowserWebsiteDarkMode(context.getSharedPreferences(name, Context.MODE_PRIVATE))
            assertTrue(restored.enabled)
            val newTab = open(lightChrome, restored, tabs)
            assertPage(newTab, dark = true)

            onMain {
                restored.setEnabled(false)
                tabs.forEach(restored::applyTo)
            }
            assertPage(first, dark = false, draft = "first draft")
            assertPage(second, dark = false, draft = "second draft")
            assertPage(newTab, dark = false)
        } finally {
            onMain { tabs.forEach(WebView::destroy) }
            context.deleteSharedPreferences(name)
        }
    }

    private fun open(context: Context, mode: BrowserWebsiteDarkMode, tabs: MutableList<WebView>): WebView {
        val loaded = CountDownLatch(1)
        val web = onMain {
            WebView(mode.pageContext(context)).also {
                tabs.add(it)
                it.settings.javaScriptEnabled = true // Only this synthetic fixture uses script to observe the renderer.
                mode.applyTo(it)
                it.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
                }
                it.loadDataWithBaseURL("https://dark-mode.example.invalid/", HTML, "text/html", "UTF-8", null)
            }
        }
        assertTrue("Synthetic WebView document loaded", loaded.await(10, TimeUnit.SECONDS))
        return web
    }

    private fun assertPage(web: WebView, dark: Boolean, draft: String = "") {
        assertEquals(dark, onMain {
            if (Build.VERSION.SDK_INT >= 33) web.settings.isAlgorithmicDarkeningAllowed
            else WebSettingsCompat.isAlgorithmicDarkeningAllowed(web.settings)
        })
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (true) {
            val state = JSONArray(evaluate(web, STATE))
            assertEquals("The document must stay at its original URL", "https://dark-mode.example.invalid/", state.getString(0))
            assertEquals(draft, state.getString(1))
            if (state.getBoolean(2) == dark || System.nanoTime() >= deadline) {
                assertEquals("The site receives the website preference", dark, state.getBoolean(2))
                assertEquals(if (dark) "rgb(17, 34, 51)" else "rgb(250, 250, 250)", state.getString(3))
                assertEquals("rgb(255, 0, 0)", state.getString(4)) // The site's SVG fill is retained.
                assertFalse(state.getBoolean(5)) // Production does not add a blanket invert filter.
                return
            }
            Thread.sleep(50)
        }
    }

    private fun evaluate(web: WebView, script: String): String {
        val completed = CountDownLatch(1)
        var result: String? = null
        onMain {
            web.evaluateJavascript(script) {
                result = it
                completed.countDown()
            }
        }
        assertTrue("WebView answered the synthetic fixture", completed.await(5, TimeUnit.SECONDS))
        return checkNotNull(result)
    }

    private fun <T : Any> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        val HTML = """
            <!doctype html><meta name="color-scheme" content="light dark">
            <script>window.initialDark = matchMedia('(prefers-color-scheme: dark)').matches;</script>
            <style>
            :root { background: rgb(250,250,250); }
            @media (prefers-color-scheme: dark) { :root { background: rgb(17,34,51); } }
            </style>
            <input aria-label="Fixture draft">
            <svg width="20" height="20"><rect width="20" height="20" fill="red"/></svg>
        """.trimIndent()

        val STATE = """
            [location.href, document.querySelector('input').value, matchMedia('(prefers-color-scheme: dark)').matches,
             getComputedStyle(document.documentElement).backgroundColor,
             getComputedStyle(document.querySelector('rect')).fill,
             getComputedStyle(document.documentElement).filter !== 'none']
        """.trimIndent()
    }
}
