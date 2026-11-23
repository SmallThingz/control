package dev.aicore.app.phone.browser

import dev.aicore.app.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDownloadFeedbackTest {
    @Test
    fun savingOrCancellingADownloadDoesNotCreatePageStatus() {
        assertFalse(browserDownloadResultNeedsPageFeedback(R.string.browser_download_saved))
        assertFalse(browserDownloadResultNeedsPageFeedback(R.string.browser_download_cancelled))
    }

    @Test
    fun failuresStayVisibleWhenNotificationsMayBeUnavailable() {
        assertTrue(browserDownloadResultNeedsPageFeedback(R.string.browser_download_start_error))
        assertTrue(browserDownloadResultNeedsPageFeedback(R.string.browser_download_http_error))
        assertTrue(browserDownloadResultNeedsPageFeedback(R.string.browser_download_cleanup_error))
        assertTrue(browserDownloadResultNeedsPageFeedback(R.string.browser_download_background_timeout))
    }
}
