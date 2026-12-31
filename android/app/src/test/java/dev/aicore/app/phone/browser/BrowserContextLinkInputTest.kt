package dev.aicore.app.phone.browser

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView

/** Mounted Android View input wiring; renderer hit values and focus-node replies are synthetic. */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class BrowserContextLinkInputTest {
    private val source = "https://fixture.invalid/page"
    private val link = "https://fixture.invalid/file?part=1"
    private val image = "https://fixture.invalid/image.png"
    private class FixtureWeb(context: Context) : WebView(context) {
        var pending: Message? = null
        override fun requestFocusNodeHref(hrefMsg: Message?) { pending = hrefMsg }
        fun reply(href: String?, imageSrc: String?) {
            val reply = pending ?: error("No actual focus-node request")
            pending = null
            reply.data = Bundle().apply { putString("url", href); putString("src", imageSrc) }
            reply.sendToTarget()
        }
    }

    private fun fixture(block: (FixtureWeb) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val web = FixtureWeb(activity)
        activity.setContentView(web)
        web.layout(0, 0, 480, 800)
        try { block(web) } finally { controller.pause().stop().destroy() }
    }

    private fun event(web: WebView, action: Int) {
        val now = SystemClock.uptimeMillis()
        val touch = MotionEvent.obtain(now, now, action, 40f, 60f, 0)
        // ShadowWebView does not route native renderer gesture input through
        // View.dispatchTouchEvent. Deliver the synthetic MotionEvent through
        // the actual installed listener, then use its renderer long-click callback.
        try {
            assertEquals(action, touch.actionMasked)
            assertFalse(shadowOf(web).onTouchListener!!.onTouch(web, touch))
        }
        finally { touch.recycle() }
    }

    @Test fun mountedNativeLongClickUsesExactHrefAndOrdinaryTextIsNotConsumed() = fixture { web ->
        val tab = Any()
        val document = BrowserDownloadConfirmationDocument(tab, web, source, source, 1, 2)
        val links = mutableListOf<String>()
        val shadow = shadowOf(web)
        shadow.setHitTestResult(ShadowWebView.createHitTestResult(WebView.HitTestResult.SRC_ANCHOR_TYPE, link))
        // Baseline Android WebView has no browser-owned context listener.
        assertNull(shadow.onLongClickListener)
        assertEquals(link, web.hitTestResult.extra)
        assertEquals(WebView.HitTestResult.SRC_ANCHOR_TYPE, web.hitTestResult.type)
        installBrowserContextLinkInput(web, { document }, { 1 }, { true }) { _, ticket, address ->
            assertEquals(40, ticket.screenX)
            assertEquals(60, ticket.screenY)
            links += address
        }
        assertFalse(shadowOf(web).onLongClickListener!!.onLongClick(web)) // not an actual press
        event(web, MotionEvent.ACTION_DOWN)
        assertTrue(shadowOf(web).onLongClickListener!!.onLongClick(web))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(link), links)
        event(web, MotionEvent.ACTION_UP)
        shadow.setHitTestResult(ShadowWebView.createHitTestResult(WebView.HitTestResult.EDIT_TEXT_TYPE, "ignored"))
        event(web, MotionEvent.ACTION_DOWN)
        assertFalse(shadowOf(web).onLongClickListener!!.onLongClick(web))
        event(web, MotionEvent.ACTION_UP)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(link), links)
    }

    @Test fun mountedLinkBuiltInActionDoesNotReopenMethodSelector() = fixture { web ->
        val document = BrowserDownloadConfirmationDocument(Any(), web, source, source, 1, 2)
        var discovery=0;var builtInConfirmations=0;var methodSelectors=0
        var action: (() -> Unit)?=null
        shadowOf(web).setHitTestResult(ShadowWebView.createHitTestResult(WebView.HitTestResult.SRC_ANCHOR_TYPE, link))
        installBrowserContextLinkInput(web, { document }, { 1 }, { true }) { press,ticket,address ->
            assertEquals(link,address)
            // This is the genuine captured link owner. The actual context
            // menu's built-in row calls the same route function.
            action={
                if(press.current(ticket,document,1)) routeBrowserDownloadMenu(BrowserDownloadEntry.CONTEXT_LINK,
                    { discovery++;true }, { builtInConfirmations++ }, { methodSelectors++ })
            }
        }
        event(web, MotionEvent.ACTION_DOWN)
        assertTrue(shadowOf(web).onLongClickListener!!.onLongClick(web))
        shadowOf(Looper.getMainLooper()).idle()
        event(web, MotionEvent.ACTION_UP)
        assertNotNull(action)
        assertEquals(0,builtInConfirmations)
        action!!()
        assertEquals(1,builtInConfirmations)
        assertEquals(0,methodSelectors)
        assertEquals(0,discovery)
        // A successor physical press retires the old captured menu owner.
        event(web, MotionEvent.ACTION_DOWN)
        action!!()
        assertEquals(1,builtInConfirmations)
    }

    @Test fun mountedCancelledImagePressDoesNotPresentAndNextPressStillWorks() = fixture { web ->
        val document = BrowserDownloadConfirmationDocument(Any(), web, source, source, 1, 2)
        val links = mutableListOf<String>()
        installBrowserContextLinkInput(web, { document }, { 1 }, { true }) { _, _, address -> links += address }
        shadowOf(web).setHitTestResult(ShadowWebView.createHitTestResult(WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE, image))
        fun press() {
            event(web, MotionEvent.ACTION_DOWN)
            assertTrue(shadowOf(web).onLongClickListener!!.onLongClick(web))
            assertNotNull(web.pending)
        }
        press(); event(web, MotionEvent.ACTION_CANCEL)
        web.reply(link, image); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(links.isEmpty())
        press(); event(web, MotionEvent.ACTION_UP)
        web.reply(link, image); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(link), links)
    }

    @Test fun mountedImageLinkRequestsActualHrefAndRetiresStaleRendererResponses() = fixture { web ->
        val tab = Any()
        var document = BrowserDownloadConfirmationDocument(tab, web, source, source, 1, 2)
        val links = mutableListOf<String>()
        var navigation = 1L
        var admitted = true
        installBrowserContextLinkInput(web, { document }, { navigation }, { admitted }) { _, _, address -> links += address }
        shadowOf(web).setHitTestResult(ShadowWebView.createHitTestResult(WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE, image))
        fun press() {
            event(web, MotionEvent.ACTION_DOWN)
            assertTrue(shadowOf(web).onLongClickListener!!.onLongClick(web))
            assertNotNull(web.pending)
        }
        press()
        event(web, MotionEvent.ACTION_UP)
        web.reply(link, image)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(link), links)
        press(); navigation++
        web.reply(link, image); shadowOf(Looper.getMainLooper()).idle()
        press(); document = document.copy(generation = 3)
        web.reply(link, image); shadowOf(Looper.getMainLooper()).idle()
        press(); web.reply(link, "https://fixture.invalid/different.png"); shadowOf(Looper.getMainLooper()).idle()
        press(); admitted = false
        web.reply(link, image); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(link), links)
    }
}
