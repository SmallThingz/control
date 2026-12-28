package dev.aicore.app.phone.browser

import android.webkit.WebView.HitTestResult
import org.junit.Assert.*
import org.junit.Test

class BrowserContextLinkTest {
    private val page = Any()
    private val tab = Any()
    private val url = "https://fixture.invalid/page"
    private val document = BrowserDownloadConfirmationDocument(tab, page, url, url, 1, 2)
    private val link = "https://fixture.invalid/file.bin?part=1"
    private val image = "https://fixture.invalid/image.png"

    @Test fun textAnchorUsesExactHitHrefAndNeverLaterFocusedNode() {
        val press = BrowserContextLinkPress()
        assertNull(press.capture(HitTestResult.SRC_ANCHOR_TYPE, link, document))
        press.touchDown()
        assertNull(press.capture(HitTestResult.EDIT_TEXT_TYPE, link, document))
        val receipt = press.capture(HitTestResult.SRC_ANCHOR_TYPE, link, document)!!
        assertEquals(link, press.resolve(receipt, document, "https://fixture.invalid/wrong", null))
        assertNull(press.capture(HitTestResult.SRC_ANCHOR_TYPE, link, document))
        press.touchUp()
        assertTrue(press.current(receipt, document))
    }

    @Test fun imageAnchorRequiresActualMatchingImageAndUnderlyingHref() {
        val press = BrowserContextLinkPress()
        press.touchDown()
        val receipt = press.capture(HitTestResult.SRC_IMAGE_ANCHOR_TYPE, image, document)!!
        assertEquals(link, press.resolve(receipt, document, link, image))
        assertNull(press.resolve(receipt, document, null, image))
        assertNull(press.resolve(receipt, document, link, "https://fixture.invalid/other.png"))
        assertNull(press.resolve(receipt, document, "javascript:alert(1)", image))
    }

    @Test fun staleOwnerNavigationAndNewPhysicalPressDenyOldHref() {
        val press = BrowserContextLinkPress()
        press.touchDown()
        val receipt = press.capture(HitTestResult.SRC_IMAGE_ANCHOR_TYPE, image, document)!!
        assertNull(press.resolve(receipt, document.copy(generation = 3), link, image))
        assertNull(press.resolve(receipt, document.copy(tab = Any()), link, image))
        assertNull(press.resolve(receipt, document.copy(page = Any()), link, image))
        assertNull(press.resolve(receipt, document.copy(url = "https://fixture.invalid/other"), link, image))
        assertNull(press.resolve(receipt, document.copy(operation = 2), link, image))
        press.touchDown()
        assertFalse(press.current(receipt, document))
        press.cancel()
        assertNull(press.capture(HitTestResult.SRC_ANCHOR_TYPE, link, document))
    }

    @Test fun unsafeAndCredentialLinksFailClosedButSignedDownloadsKeepExactQuery() {
        for (unsafe in listOf("http://fixture.invalid/file", "file:///tmp/x", "javascript:void(0)",
            "https://user:pass@fixture.invalid/file", "https://fixture.invalid:0/file",
            "https://fixture.invalid/?access_token=secret", "https://fixture.invalid/?code=one&state=two",
            "https://fixture.invalid/#id_token=secret", "https://fixture.invalid/?%72efresh_token=secret")) {
            assertNull(unsafe, browserContextLinkAddress(unsafe))
        }
        val exact = "https://fixture.invalid/file?X-Signature=abc%2Fdef&part=1#position"
        assertEquals(exact, browserContextLinkAddress(exact))
    }
}
