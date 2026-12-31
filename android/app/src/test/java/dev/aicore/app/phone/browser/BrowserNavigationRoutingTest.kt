package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserNavigationRoutingTest {
    private val url = "https://example.org/file"
    private val owner = Any()

    @Test fun playStoreKeepsListingAndRejectsLookalikes() {
        val listing = "https://play.google.com/store/apps/details?id=org.example&hl=en"
        assertEquals(BrowserExternalTarget(BROWSER_EXTERNAL_VIEW_ACTION, listing, "com.android.vending"),
            playStoreTarget(listing))
        for (host in listOf("play.google.com.fake", "play.google.com:444", "fake@play.google.com")) {
            assertNull(playStoreTarget(listing.replace("play.google.com", host)))
        }
        assertNull(playStoreTarget("https://play.google.com/books"))
    }

    @Test fun marketLinkOffersTheSameListingOnTheWeb() {
        val query = "id=org.example&referrer=a%26b"
        assertEquals("https://play.google.com/store/apps/details?$query",
            playStoreFallback("market://details?$query"))
        assertNull(playStoreFallback("market://details.fake?$query"))
        assertNull(playStoreFallback("market://other@details?$query"))
        assertNull(playStoreFallback("market://details/path?$query"))
    }

    @Test fun redirectConsumesOnceAndDropsCookiesAfterCrossingOrigins() {
        val requests = BrowserDownloadProvenance()
        requests.authorize(owner, url, "https://example.org")
        requests.observe(owner, url, "GET")
        requests.redirect(owner, "https://cdn.example.org/file", "GET")
        requests.redirect(owner, "$url?final", "GET")
        assertEquals(BrowserDownloadProvenance.Get(null), requests.take(owner, "$url?final"))
        assertNull(requests.take(owner, "$url?final"))
    }

    @Test fun redirectRequiresObservedGetAndExactDestination() {
        for ((initial, method, destination) in listOf(
            Triple("POST", "GET", url), Triple("GET", "POST", url),
            Triple("GET", "GET", "http://example.org/file"), Triple("GET", "GET", "$url?other"),
        )) {
            val requests = BrowserDownloadProvenance()
            requests.authorize(owner, url, null)
            requests.observe(owner, url, initial)
            requests.redirect(owner, destination, method)
            assertNull(requests.take(owner, url))
        }
    }

    @Test fun popupTapIsSingleUseAndExpires() {
        val origin = "https://example.org"
        val tap = BrowserPopupTap(origin, 100)
        assertEquals(origin, tap.take(origin, "GET", false, 200))
        assertNull(tap.take(origin, "GET", false, 201))
        assertNull(BrowserPopupTap(origin, 100).take(origin, "GET", false, 10101))
        assertNull(BrowserPopupTap(origin, 100).take("https://other.org", "GET", false, 200))
        assertNull(BrowserPopupTap(origin, 100).take(origin, "GET", true, 200))
        val post = BrowserPopupTap(origin, 100)
        assertNull(post.take(origin, "POST", false, 200))
        assertNull(post.take(origin, "GET", false, 201))
    }

    @Test fun sameOriginRedirectKeepsAuthorizedOrigin() {
        val requests = BrowserDownloadProvenance()
        val origin = "https://example.org"
        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        requests.redirect(owner, "$url?final", "GET")
        assertEquals(BrowserDownloadProvenance.Get(origin), requests.take(owner, "$url?final"))
    }

    @Test fun directAttachmentWithoutOverrideRequiresGestureAndObservedGet() {
        val requests = BrowserDownloadProvenance()
        requests.observe(owner, url, "GET")
        assertNull(requests.take(owner, url))
        requests.observe(owner, url, "POST", userGesture = true)
        assertNull(requests.take(owner, url))
        requests.observe(owner, url, "GET", userGesture = true)
        assertEquals(BrowserDownloadProvenance.Get(null), requests.take(owner, url))
        assertNull(requests.take(owner, url))
        requests.observe(owner, url, "GET", userGesture = true)
        requests.observe(owner, url, "POST", userGesture = true)
        assertNull(requests.take(owner, url))
    }
}
