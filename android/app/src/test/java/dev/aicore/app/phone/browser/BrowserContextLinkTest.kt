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

    @Test fun cancelledCapturedPressRetiresPendingReplyButPresentedMenuRemainsUsable() {
        val press = BrowserContextLinkPress()
        press.touchDown()
        val cancelled = press.capture(HitTestResult.SRC_IMAGE_ANCHOR_TYPE, image, document)!!
        press.cancel()
        assertFalse(press.current(cancelled, document))
        assertNull(press.resolve(cancelled, document, link, image))
        press.touchDown()
        val released = press.capture(HitTestResult.SRC_IMAGE_ANCHOR_TYPE, image, document)!!
        press.touchUp()
        assertEquals(link, press.resolve(released, document, link, image))
        assertNull(press.resolve(released, document, link, image)) // one renderer reply
        press.cancel() // already presented context menu owns its ticket
        assertTrue(press.current(released, document))
    }

    @Test fun oauth1AndStandaloneProtocolSecretsCannotBeExportedEvenWhenExplicitlyReviewed() {
        val base = "https://fixture.invalid/download"
        val blocked = listOf(
            "oauth_token=synthetic&oauth_verifier=synthetic",
            "oauth_token_secret=synthetic", "OAUTH_TOKEN=synthetic", "OAuth_Verifier=synthetic",
            "code_verifier=synthetic", "%43ODE_VERIFIER=synthetic", "CLIENT_ASSERTION=synthetic"
        )
        for (query in blocked) {
            val url = "$base?$query"
            assertNull(query, browserContextLinkAddress(url))
            val request = BrowserDownloadRequest.from(url, "fixture", null, "application/octet-stream", base)!!
            assertNull(query, BrowserExternalDownloadLink.from(request))
        }
        // Ordinary signed query values and similar, but noncredential names,
        // are unchanged; external handoff still requires explicit exact review.
        val ordinary = "$base?X-Signature=abc%2Fdef&part=1&oauth_token_hint=label&client_assertion_type=example"
        assertEquals(ordinary, browserContextLinkAddress(ordinary))
        val request = BrowserDownloadRequest.from(ordinary, "fixture", null, "application/octet-stream", base)!!
        assertEquals(ordinary, BrowserExternalDownloadLink.from(request)!!.reviewedAddress)
        assertNull(browserContextLinkAddress("$base#oauth_verifier=synthetic"))
    }

    @Test fun inspectRawParameterNamesWithoutDecodingSignedValuesOrEscapedDelimiters() {
        val base = "https://fixture.invalid/download"
        val ordinary = listOf(
            "$base?resource=file%26oauth_token%3Dlabel&part=1",
            "$base?signature=%FF%26access_token%3Dlabel&part=1",
            "$base?resource=example%26client_assertion%3Dname&signature=abc%2Fdef",
        )
        for (url in ordinary) {
            assertEquals(url, browserContextLinkAddress(url))
            val request = BrowserDownloadRequest.from(url, "fixture", null, "application/octet-stream", base)!!
            assertEquals(url, BrowserExternalDownloadLink.from(request)!!.reviewedAddress)
        }
        for (url in listOf("$base?%6fAUTH%5ftoken=synthetic", "$base?%43ODE_VERIFIER=synthetic",
            "$base?%C3%28=malformed-key", "$base?%FF=malformed-key",
            "$base#%63lient_assertion=synthetic", "$base?#%FF=malformed-fragment-key")) {
            assertNull(url, browserContextLinkAddress(url))
        }
        // A decoded delimiter inside a name is not a new name either.
        assertEquals("$base?prefix%26oauth_token=ordinary", browserContextLinkAddress("$base?prefix%26oauth_token=ordinary"))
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
