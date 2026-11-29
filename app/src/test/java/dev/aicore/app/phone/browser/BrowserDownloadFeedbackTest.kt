package dev.aicore.app.phone.browser

import dev.aicore.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDownloadFeedbackTest {
    private class Tab {
        var web: Any? = Any()
        var document = "https://example.org/download"
        var operation = 1L
    }

    // State supplied to the real delivery/lease policy; messages records callback invocations only.
    // Android visibility/focus admission remains a caller responsibility, not simulated UI proof.
    private class Browser(val source: Tab = Tab(), val other: Tab = Tab()) {
        val tabs = mutableListOf(source, other)
        var active = source
        var disposed = false
        var canPresent = true
        var presentation: Any? = null
        var revision = 0L
        val messages = mutableListOf<String>()

        fun liveTabs(): List<Tab> = if (disposed) emptyList() else tabs

        fun lease(tab: Tab = active) = BrowserFeedbackLease(
            tab, tab.web, tab.document, tab.operation, presentation, revision,
        )

        fun startDownload(tab: Tab = active): BrowserDownloadFailureDelivery<Browser, Tab> {
            val lease = lease(tab)
            return BrowserDownloadFailureDelivery(
                this, tab, Browser::liveTabs,
                canDeliver = { browser, _ ->
                    val current = browser.active
                    lease.takeForDownload(current, current.web, current.document, current.operation,
                        browser.presentation, browser.canPresent)
                },
                showFailure = { browser, _, message -> browser.messages += message },
            )
        }

        fun switchTo(tab: Tab) {
            active = tab
            revision++
        }
    }

    @Test
    fun returningBeforeCompletionDeliversOneTransientFailureDespitePresentationRevision() {
        val browser = Browser()
        val download = browser.startDownload()
        browser.switchTo(browser.other)
        browser.switchTo(browser.source)

        download.report("Failed in A")
        download.report("Duplicate")

        assertEquals(listOf("Failed in A"), browser.messages)
    }

    @Test
    fun completionWhileAnotherTabIsVisibleIsDroppedWithoutReplayOnReturn() {
        val browser = Browser()
        val download = browser.startDownload()
        browser.switchTo(browser.other)
        download.report("Failed while B was visible")
        browser.switchTo(browser.source)
        download.report("Late duplicate")

        assertTrue(browser.messages.isEmpty())
    }

    @Test
    fun rejectedVisibilityAdmissionConsumesCompletionWithoutReplay() {
        val browser = Browser()
        val download = browser.startDownload()
        browser.canPresent = false
        download.report("Hidden or obstructed")
        browser.canPresent = true
        download.report("Late duplicate")

        assertTrue(browser.messages.isEmpty())
    }

    @Test
    fun navigationReloadAndRendererReplacementRejectCompletion() {
        val changes: List<(Tab) -> Unit> = listOf(
            { it.document = "https://example.org/other" },
            { it.operation++ }, // A reload of exactly the same URL is still another operation.
            { it.web = Any() },
            { it.web = null },
        )
        changes.forEach { change ->
            val browser = Browser()
            val download = browser.startDownload()
            val web = browser.source.web
            change(browser.source)
            download.report("Obsolete document")
            browser.source.web = web
            browser.source.document = "https://example.org/download"
            browser.source.operation = 1L
            download.report("Late duplicate after original identity returns")
            assertTrue(browser.messages.isEmpty())
        }
    }

    @Test
    fun downloadRequiresNoCapturedOrCurrentSettingsPresentation() {
        val browser = Browser()
        val download = browser.startDownload()
        browser.presentation = Any()
        download.report("Settings is open")
        browser.presentation = null
        download.report("Late duplicate after settings closes")
        assertTrue(browser.messages.isEmpty())

        browser.presentation = Any()
        val capturedSettings = browser.startDownload()
        browser.presentation = null
        capturedSettings.report("Captured settings is not a page lease")
        assertTrue(browser.messages.isEmpty())
    }

    @Test
    fun closedTabsAndDisposedBrowserDropCompletionWithoutReplay() {
        val browser = Browser()
        val closedTabDownload = browser.startDownload()
        browser.tabs.remove(browser.source)
        closedTabDownload.report("Closed tab error")
        browser.tabs.add(browser.source)
        closedTabDownload.report("Late duplicate after tab returns")
        assertTrue(browser.messages.isEmpty())

        val disposedBrowserDownload = browser.startDownload()
        browser.disposed = true
        disposedBrowserDownload.report("Disposed browser error")
        browser.disposed = false
        disposedBrowserDownload.report("Late duplicate after owner returns")
        assertTrue(browser.messages.isEmpty())
    }

    @Test
    fun ordinaryFeedbackStillRejectsChangedRevisionAndConsumesRejectedLease() {
        val browser = Browser()
        val lease = browser.lease()
        browser.switchTo(browser.other)
        browser.switchTo(browser.source)
        val tab = browser.source
        assertFalse(lease.takeIfCurrent(tab, tab.web, tab.document, tab.operation, null, browser.revision))
        assertFalse(lease.takeIfCurrent(tab, tab.web, tab.document, tab.operation, null, 0L))
    }

    @Test
    fun ordinaryFeedbackAcceptsTheUnchangedLeaseOnlyOnce() {
        val browser = Browser()
        val lease = browser.lease()
        val tab = browser.source
        assertTrue(lease.takeIfCurrent(tab, tab.web, tab.document, tab.operation, null, browser.revision))
        assertFalse(lease.takeIfCurrent(tab, tab.web, tab.document, tab.operation, null, browser.revision))
    }

    @Test
    fun savedAndCancelledResultsDoNotRequestFailureFeedback() {
        assertFalse(browserDownloadResultNeedsPageFeedback(R.string.browser_download_saved))
        assertFalse(browserDownloadResultNeedsPageFeedback(R.string.browser_download_cancelled))
    }

    private fun Browser.download(id: Int) = BrowserDownloadService.Download(
        id, requireNotNull(BrowserDownloadRequest.from("https://example.org/file-$id", null, null, null, null)),
        startDownload(), null,
    )

    @Test
    fun timeoutAfterCommitReportsActualPublicationOutcomeWithoutAdvancingOldQueue() {
        for (result in listOf(R.string.browser_download_saved, R.string.browser_download_storage_error)) {
            val download = Browser().download(1)
            download.cancellation.beginCommit()
            assertNull(download.interruptForTimeout())

            var reports = 0
            download.finish(result, report = { reports++ }, advance = { error("Timed-out service advanced queue") })
            assertEquals(1, reports)
        }
    }

    @Test
    fun timeoutDuringTransferReportsTimeoutOnceAndPreservesCleanupError() {
        for (result in listOf(R.string.browser_download_cancelled, R.string.browser_download_cleanup_error)) {
            val download = Browser().download(1)
            assertEquals(R.string.browser_download_background_timeout, download.interruptForTimeout())
            assertTrue(download.cancellation.cancelled)

            var reported = false
            download.finish(result, report = { reported = true }, advance = { error("Timed-out service advanced queue") })
            assertEquals(result == R.string.browser_download_cleanup_error, reported)
        }
    }

    @Test
    fun timeoutAfterUserCancellationKeepsCancellationResult() {
        val download = Browser().download(1)
        assertTrue(download.cancellation.cancel())
        assertEquals(R.string.browser_download_cancelled, download.interruptForTimeout())
        download.finish(R.string.browser_download_cancelled,
            report = { error("Duplicate cancellation") }, advance = { error("Timed-out service advanced queue") })
    }

    @Test
    fun destroyedServiceCanReportCommittedFileWhileOnlyLiveServiceAdvances() {
        val old = Browser().download(1)
        old.cancellation.beginCommit()
        assertFalse(old.detach())
        val live = Browser().download(2)
        live.cancellation.beginCommit()
        val events = mutableListOf<String>()

        old.finish(R.string.browser_download_saved, report = { events += "old saved" },
            advance = { error("Destroyed service advanced queue") })
        live.finish(R.string.browser_download_saved, report = { events += "live saved" },
            advance = { events += "next" })
        assertEquals(listOf("old saved", "live saved", "next"), events)
    }

    @Test
    fun menuCancellationReportsOnlyRemovedDownloadAndLeavesActiveTransferRunning() {
        val browser = Browser()
        val active = browser.download(1)
        val queued = browser.download(2)
        val waiting = ArrayDeque(listOf(queued))
        val reported = mutableListOf<Int>()
        cancelLatestBrowserDownload(waiting, active) { reported += it.id }

        assertEquals(listOf(queued.id), reported)
        assertTrue(waiting.isEmpty())
        assertTrue(queued.cancellation.cancelled)
        assertFalse(active.cancellation.cancelled)
    }

    @Test
    fun terminalFailuresRequestTransientFeedback() {
        assertTrue(browserDownloadResultNeedsPageFeedback(R.string.browser_download_start_error))
        assertTrue(browserDownloadResultNeedsPageFeedback(R.string.browser_download_http_error))
        assertTrue(browserDownloadResultNeedsPageFeedback(R.string.browser_download_cleanup_error))
        assertTrue(browserDownloadResultNeedsPageFeedback(R.string.browser_download_background_timeout))
    }
}
