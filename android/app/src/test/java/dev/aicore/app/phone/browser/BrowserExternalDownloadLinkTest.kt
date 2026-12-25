package dev.aicore.app.phone.browser

import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class BrowserExternalDownloadLinkTest {
    private fun request(address: String) = BrowserDownloadRequest.from(
        address, "synthetic-user-agent", null, "application/octet-stream", "https://fixture.invalid/page")!!

    @Test fun reviewedIntentContainsOnlyExactLinkAndConsumesOwnerBoundConfirmation() {
        val url = "https://fixture.invalid/file.bin"
        val review = BrowserExternalDownloadLink.from(request(url))!!
        assertTrue(review.reviewDetail("No login/session data").contains(url))
        assertNull(review.reviewedIntent(url + "x") { true })
        val intent = review.reviewedIntent(url) { true }!!
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/plain", intent.type)
        assertEquals(url, intent.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(setOf(Intent.EXTRA_TEXT), intent.extras!!.keySet())
        assertNull(intent.data); assertNull(intent.clipData); assertEquals(0, intent.flags)
        assertNull(review.reviewedIntent(url) { true })

        val stale = BrowserExternalDownloadLink.from(request(url))!!
        assertNull(stale.reviewedIntent(url) { false })
        assertNull(stale.reviewedIntent(url) { true })
    }

    @Test fun queryBearingAndCleartextLinksAreNotExported() {
        assertNull(BrowserExternalDownloadLink.from(request("https://fixture.invalid/file?synthetic-secret=1")))
        assertNull(BrowserExternalDownloadLink.from(request("http://fixture.invalid/file")))
    }
}
