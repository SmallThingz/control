package dev.aicore.app.phone.browser

import dev.aicore.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDownloadFeedbackTest {
    private class Tab(var status: String? = null)

    private class Browser(val source: Tab = Tab(), val other: Tab = Tab()) {
        val tabs = mutableListOf(source, other)
        var active = source
        var disposed = false
        var renderedStatus: String? = null

        fun liveTabs(): List<Tab> = if (disposed) emptyList() else tabs

        fun showFailure(tab: Tab, message: String) {
            tab.status = message
            if (active === tab) renderedStatus = message
        }

        fun startDownload(tab: Tab) = BrowserDownloadFailureDelivery(
            this, tab, Browser::liveTabs, Browser::showFailure,
        )

        fun switchTo(tab: Tab) {
            active = tab
            renderedStatus = tab.status
        }
    }

    @Test
    fun delayedFailureUpdatesSourceTabWhileAnotherTabIsVisible() {
        val browser = Browser()
        browser.other.status = "Existing status in B"
        val download = browser.startDownload(browser.source)
        browser.switchTo(browser.other)

        download.report("Failed in A")

        assertEquals("Failed in A", browser.source.status)
        assertEquals("Existing status in B", browser.other.status)
        assertEquals("Existing status in B", browser.renderedStatus)
        browser.switchTo(browser.source)
        assertEquals("Failed in A", browser.renderedStatus)
    }

    @Test
    fun delayedFailureIgnoresClosedTabsAndDisposedBrowser() {
        val browser = Browser()
        val closedTabDownload = browser.startDownload(browser.source)
        browser.tabs.remove(browser.source)
        browser.switchTo(browser.other)
        closedTabDownload.report("Closed tab error")
        assertNull(browser.source.status)
        assertNull(browser.renderedStatus)

        val disposedBrowserDownload = browser.startDownload(browser.other)
        browser.disposed = true
        disposedBrowserDownload.report("Disposed browser error")
        assertNull(browser.other.status)
        assertNull(browser.renderedStatus)
    }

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
