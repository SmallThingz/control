package dev.aicore.app.phone.browser

import dev.aicore.app.R
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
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
    fun retirementRetainsDurablePartialBeforeDashboardAdmissionArrives() {
        val download = Browser().download(1)
        // The worker has published durable receipt admission; deliberately
        // no main-thread snapshot/pause capability has been posted.
        download.markPartialAdmitted()
        assertNull(download.interruptForTimeout(retainPartial = true))
        assertTrue(download.cancellation.paused)
        assertFalse(download.cancellation.cancelled)
        var reports = 0
        download.finish(R.string.browser_download_paused, report = { reports++ },
            advance = { error("Retired service advanced queue") })
        assertEquals(1, reports)
    }

    @Test
    fun retirementDoesNotPreserveUnadmittedOrExplicitlyCancelledAttempt() {
        val ordinary = Browser().download(1)
        assertEquals(R.string.browser_download_background_timeout,
            ordinary.interruptForTimeout(retainPartial = true))
        assertTrue(ordinary.cancellation.cancelled)
        ordinary.markPartialAdmitted() // a late worker callback cannot undo cancellation
        assertFalse(ordinary.cancellation.paused)
        val cancelled = Browser().download(2)
        cancelled.markPartialAdmitted()
        assertTrue(cancelled.cancellation.cancel())
        assertEquals(R.string.browser_download_cancelled,
            cancelled.interruptForTimeout(retainPartial = true))
        assertFalse(cancelled.cancellation.paused)
        val committing = Browser().download(3)
        committing.markPartialAdmitted()
        committing.cancellation.beginCommit()
        assertNull(committing.interruptForTimeout(retainPartial = true))
        assertFalse(committing.cancellation.paused)
        assertFalse(committing.cancellation.cancelled)
    }

    @Test
    fun retirementRetainsResumedReceiptWithoutNewAdmissionCallback() {
        val browser = Browser()
        val request = requireNotNull(BrowserDownloadRequest.from(
            "https://example.org/file-3", null, null, null, null))
        val receipt = BrowserPartialReceipt(
            "01234567-1234-4234-8234-123456789abc", 3,
            browserDownloadFingerprint(request.url), browserDownloadFingerprint(request.url),
            "\"entity\"", 100, 20, request.name, "application/octet-stream")
        val resumed = BrowserDownloadService.Download(3, request, browser.startDownload(), null, receipt)
        assertFalse(resumed.detach(retainPartial = true))
        assertTrue(resumed.cancellation.paused)
        assertFalse(resumed.cancellation.cancelled)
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
    fun soleQueuedCancelBeforeForegroundDeliveryRetainsCancelledPromotionOwner() {
        val browser = Browser()
        val first = browser.download(1)
        val waiting = ArrayDeque(listOf(first))
        assertEquals(BrowserQueuedCancel.RETAINED_FOR_FOREGROUND,
            cancelQueuedBrowserAttempt(waiting, null, first))
        assertSame(first, waiting.single())
        assertTrue(first.cancellation.cancelled)
        // Android delivers the admitted start, and only this cancelled
        // attempt can be promoted. It has no live transfer capability.
        assertSame(first, waiting.removeFirst())
        assertThrows(BrowserDownloadCancelled::class.java) { first.cancellation.check() }
        assertEquals(BrowserQueuedCancel.NOT_QUEUED, cancelQueuedBrowserAttempt(waiting, first, first))

        val next = browser.download(2)
        val last = browser.download(3)
        waiting.addLast(next)
        waiting.addLast(last)
        assertEquals(BrowserQueuedCancel.REMOVED, cancelQueuedBrowserAttempt(waiting, null, next))
        assertTrue(next.cancellation.cancelled)
        assertEquals(BrowserQueuedCancel.RETAINED_FOR_FOREGROUND, cancelQueuedBrowserAttempt(waiting, null, last))
        assertSame(last, waiting.single())
        assertTrue(last.cancellation.cancelled)
    }

    @Test
    fun cancelledFreshAttemptSettlesWithoutErrorWhetherPromotedOrStillQueued() {
        // Both service start failure paths call Download.failBeforeWorker on
        // the exact attempt. Exercise cancellation before/after promotion.
        for (promoted in listOf(false, true)) {
            val browser = Browser()
            val attempt = browser.download(1)
            val waiting = ArrayDeque(listOf(attempt))
            assertEquals(BrowserQueuedCancel.RETAINED_FOR_FOREGROUND,
                cancelQueuedBrowserAttempt(waiting, null, attempt))
            if (promoted) assertSame(attempt, waiting.removeFirst())
            else assertTrue(waiting.remove(attempt))
            val settled = mutableListOf<BrowserPartialResult>()
            attempt.failBeforeWorker({ settled += it }) { error("Cancelled attempt requested start-error feedback") }
            assertEquals(BrowserPartialState.CANCELLED, settled.single().state)
            assertNull(settled.single().receipt)
            assertTrue(browser.messages.isEmpty())
            assertTrue(waiting.isEmpty())
        }
    }

    @Test
    fun rejectedUnstartedAttemptPreservesOwnedReceiptAndReportsRealFailure() {
        for (cancelled in listOf(false, true)) {
            val browser = Browser()
            val request = requireNotNull(BrowserDownloadRequest.from(
                "https://example.org/file", null, null, null, null))
            val receipt = BrowserPartialReceipt(
                "01234567-1234-4234-8234-123456789abc", 3,
                browserDownloadFingerprint(request.url), browserDownloadFingerprint(request.url),
                "\"entity\"", 100, 20, request.name, "application/octet-stream")
            val attempt = BrowserDownloadService.Download(3, request, browser.startDownload(), null, receipt)
            if (cancelled) assertTrue(attempt.cancellation.cancel())
            val settled = mutableListOf<BrowserPartialResult>()
            attempt.failBeforeWorker({ settled += it }) { "Start failed" }
            assertEquals(BrowserPartialState.INTERRUPTED, settled.single().state)
            assertSame(receipt, settled.single().receipt)
            assertEquals(20L, settled.single().receipt!!.committed)
            assertEquals(listOf("Start failed"), browser.messages)
        }
        val browser = Browser()
        val settled = mutableListOf<BrowserPartialResult>()
        browser.download(1).failBeforeWorker({ settled += it }) { "Start failed" }
        assertEquals(BrowserPartialState.RESTART_ONLY, settled.single().state)
        assertNull(settled.single().receipt)
        assertEquals(listOf("Start failed"), browser.messages)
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

class BrowserDownloadProvenanceTest {
    private val owner = Any()
    private val url = "https://fixture.example/attachment"
    private val origin = "https://fixture.example"

    @Test fun consumesOnlyAnObservedApprovedGet() {
        val requests = BrowserDownloadProvenance()
        requests.authorize(owner, url, origin)
        assertNull(requests.take(owner, url))
        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        assertEquals(BrowserDownloadProvenance.Get(origin), requests.take(owner, url))
        assertNull(requests.take(owner, url))
    }

    @Test fun postToSameUrlCannotBeReplayedAsGet() {
        val requests = BrowserDownloadProvenance()
        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "POST")
        assertNull(requests.take(owner, url))

        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        requests.observe(owner, url, "POST")
        assertNull(requests.take(owner, url))
    }

    @Test fun refusesMismatchedOwnerUrlOrCompetingRequests() {
        val requests = BrowserDownloadProvenance()
        requests.authorize(owner, url, origin)
        requests.observe(Any(), url, "GET")
        assertNull(requests.take(owner, url))

        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        requests.observe(owner, "https://fixture.example/other", "GET")
        assertNull(requests.take(owner, url))

        requests.authorize(owner, url, origin)
        requests.observe(owner, url, "GET")
        assertNull(requests.take(owner, "${url}?different=true"))
    }

    @Test fun matchesEquivalentRootAddressesAndRespectsOriginAndQuery() {
        assertTrue(sameBrowserDownloadUrl("https://fixture.example", "https://FIXTURE.example:443/"))
        assertFalse(sameBrowserDownloadUrl(url, "https://fixture.example:8443/attachment"))
        assertFalse(sameBrowserDownloadUrl(url, "${url}?v=2"))
    }

    @Test fun restoresReadinessOnlyForTheCapturedDocument() {
        val saved = BrowserDocumentBeforeDownload("https://fixture.example/previous", "Previous")
        assertTrue(saved.stillDisplayed(saved.url, saved.url, hasCertificate = true))
        assertFalse(saved.stillDisplayed(url, saved.url, hasCertificate = true))
        assertFalse(saved.stillDisplayed(saved.url, url, hasCertificate = true))
        assertFalse(saved.stillDisplayed(saved.url, saved.url, hasCertificate = false))

        val blank = BrowserDocumentBeforeDownload(null, null)
        assertTrue(blank.stillDisplayed(null, null, hasCertificate = false))
        assertFalse(blank.stillDisplayed(url, url, hasCertificate = true))
    }
}

class BrowserDownloadTransferTest {
    @Test
    fun namesRespectExtendedDispositionAndUseOnlyASafeBasename() {
        assertEquals("café+notes.txt", browserDownloadName(
            "attachment; filename=other.txt; filename*=UTF-8''caf%C3%A9+notes.txt", "url.txt",
        ))
        assertEquals("file.txt", browserDownloadName("attachment; filename*=ISO-8859-1''..%2Ffile.txt", "url.txt"))
        assertEquals("a_b.txt", browserDownloadName("attachment; filename=\"..\\..\\a:b.txt\"", "url.txt"))
        assertEquals("plain.txt", browserDownloadName("attachment; filename=\"plain.txt\"; filename*=bad''%GG", "url.txt"))
        assertEquals("part;two.txt", browserDownloadName("attachment; other=\"abc;filename=no\"; filename=\"part;two.txt\"", "url.txt"))
        assertEquals("bidi_file.txt", browserDownloadName(null, "bidi\u202efile.txt"))
        assertEquals("download", browserDownloadName("attachment; filename=\"../..\"", "."))
        val longName = browserDownloadName(null, "🙂".repeat(100) + ".pdf")
        assertTrue(longName.endsWith(".pdf"))
        assertTrue(longName.toByteArray(Charsets.UTF_8).size <= 255)
        assertFalse('\uFFFD' in longName)
    }

    @Test
    fun unsafeSchemesAndCredentialsInUrlsAreRejected() {
        for (url in listOf("data:text/plain,hi", "blob:https://example.com/id", "file:///etc/hosts",
            "content://provider/file", "https://user:secret@example.com/file", "https://example.com:70000/file",
        )) {
            assertNull(BrowserDownloadRequest.from(url, null, null, null, null))
        }
        val request = request("https://Example.com:443/f?signature=fixture#fragment", "https://example.com/page")
        assertEquals("https://example.com", request.sourceOrigin)
        assertEquals("f", request.name)
        assertEquals("https://Example.com:443/f?signature=fixture", request.url.toString())
        assertTrue(request.maySendCookies)
    }

    @Test
    fun cookieIsFetchedPerApprovedSameOriginUrlAndNeverFollowsOriginChanges() {
        val fixture = Fixture(
            "https://files.example.com/a/file" to Response(302, "/b/file"),
            "https://files.example.com/b/file" to Response(302, "?version=2"),
            "https://files.example.com/b/file?version=2" to Response(307, "https://cdn.example.com/file"),
            "https://cdn.example.com/file" to Response(302, "https://files.example.com/c/file"),
            "https://files.example.com/c/file" to Response(),
        )
        fixture.copy(request("https://files.example.com/a/file", "https://files.example.com/approved"))
        assertEquals(listOf(
            "https://files.example.com/a/file",
            "https://files.example.com/b/file",
            "https://files.example.com/b/file?version=2",
        ), fixture.cookieRequests)
        assertEquals(
            listOf("fixture=a", "fixture=b", "fixture=b", null, null),
            fixture.requests.map { it.header("Cookie") },
        )
        assertEquals(fixture.requests.size, fixture.closedResponses)
    }

    @Test
    fun differentSourceHostOrPortDoesNotLookUpCookies() {
        for (source in listOf("https://example.com", "https://files.example.com:444", null)) {
            val url = "https://files.example.com/download"
            val fixture = Fixture(url to Response())
            fixture.copy(request(url, source))
            assertTrue(fixture.cookieRequests.isEmpty())
            assertNull(fixture.requests.single().header("Cookie"))
        }
        val url = "https://files.example.com/download"
        val fixture = Fixture(url to Response(301, "https://files.example.com:444/download"),
            "https://files.example.com:444/download" to Response())
        fixture.copy(request(url, url))
        assertEquals(listOf("fixture=download", null), fixture.requests.map { it.header("Cookie") })
    }

    @Test
    fun sameOriginCookiesAreOmittedWhenDisabledAndPolicyIsCheckedAgainAfterRedirect() {
        val url = "https://files.example.com/download"
        val next = "https://files.example.com/final"
        val request = request(url, url)
        val disabled = Fixture(url to Response(302, next), next to Response(), cookiesEnabled = { false })
        disabled.copy(request)
        assertTrue(disabled.cookieRequests.isEmpty())
        assertEquals(listOf(null, null), disabled.requests.map { it.header("Cookie") })
        var enabled = true
        val disabledMidTransfer = Fixture(url to Response(302, next), next to Response(), cookiesEnabled = {
            enabled.also { enabled = false }
        })
        disabledMidTransfer.copy(request)
        assertEquals(listOf(url), disabledMidTransfer.cookieRequests)
        assertEquals(listOf("fixture=download", null), disabledMidTransfer.requests.map { it.header("Cookie") })
    }

    @Test
    fun insecureRedirectAndCleartextDisallowedByPolicyNeverOpenTransport() {
        val url = "https://files.example.com/download"
        val fixture = Fixture(url to Response(302, "http://files.example.com/file"))
        val redirect = assertThrows(BrowserDownloadFailure::class.java) { fixture.copy(request(url, url)) }
        assertEquals(BrowserDownloadFailure.Reason.REDIRECT, redirect.reason)
        assertEquals(1, fixture.requests.size)
        assertFalse(fixture.destination.created)
        val blocked = Fixture()
        val cleartext = assertThrows(BrowserDownloadFailure::class.java) {
            blocked.copy(request("http://files.example.com/download", null))
        }
        assertEquals(BrowserDownloadFailure.Reason.CLEAR_TEXT, cleartext.reason)
        assertTrue(blocked.requests.isEmpty())
    }

    @Test
    fun filePublishesAfterCloseAndCancellationCannotUndoPublication() {
        val url = "https://files.example.com/file"
        val payload = ByteArray(48 * 1024) { it.toByte() }
        val fixture = Fixture(url to Response(body = payload))
        val progress = mutableListOf<Pair<Long, Long>>()
        fixture.copy(request(url, null)) { copied, length -> progress += copied to length }
        assertArrayEquals(payload, fixture.destination.bytes.toByteArray())
        assertTrue(fixture.destination.published)
        assertFalse(fixture.destination.discarded)
        assertFalse(fixture.cancellation.cancel())
        assertEquals(0L to payload.size.toLong(), progress.first())
        assertEquals(payload.size.toLong() to payload.size.toLong(), progress.last())
    }

    @Test
    fun cancellationAndDiskWriteFailureRemovePartialFile() {
        val url = "https://files.example.com/file"
        val body = ByteArray(48 * 1024)
        val cancelling = Fixture(url to Response(body = body))
        assertThrows(BrowserDownloadCancelled::class.java) {
            cancelling.copy(request(url, null)) { copied, _ -> if (copied > 0) cancelling.cancellation.cancel() }
        }
        assertTrue(cancelling.destination.bytes.size() in 1 until body.size)
        assertTrue(cancelling.destination.discarded)
        assertFalse(cancelling.destination.published)
        val failing = Fixture(url to Response(body = body))
        failing.destination.diskFull = true
        assertThrows(IOException::class.java) { failing.copy(request(url, null)) }
        assertTrue(failing.destination.discarded)
        assertFalse(failing.destination.published)
    }

    @Test
    fun shortAndProvenPrePublicationFailureRemovePartialFile() {
        val url = "https://files.example.com/file"
        val short = Fixture(url to Response(length = 900))
        val incomplete = assertThrows(BrowserDownloadFailure::class.java) { short.copy(request(url, null)) }
        assertEquals(BrowserDownloadFailure.Reason.INCOMPLETE, incomplete.reason)
        assertTrue(short.destination.discarded)
        assertFalse(short.destination.published)
        val failing = Fixture(url to Response())
        failing.destination.publicationFailed = true
        val rejected = assertThrows(BrowserDownloadFailure::class.java) { failing.copy(request(url, null)) }
        assertEquals(BrowserDownloadFailure.Reason.STORAGE, rejected.reason)
        assertTrue(failing.destination.discarded)
        assertFalse(failing.destination.published)
    }

    @Test
    fun publicationCommittedThenFailedPreservesPossiblyVisibleFile() {
        val url = "https://files.example.com/file"
        val payload = byteArrayOf(1, 2, 3, 4)
        val fixture = Fixture(url to Response(body = payload))
        fixture.destination.publicationCommittedThenFailed = true
        val uncertain = assertThrows(BrowserDownloadFailure::class.java) {
            fixture.copy(request(url, null))
        }
        assertEquals(BrowserDownloadFailure.Reason.CLEANUP, uncertain.reason)
        assertTrue(fixture.destination.published)
        assertFalse(fixture.destination.discarded)
        assertArrayEquals(payload, fixture.destination.bytes.toByteArray())
        assertEquals(1, fixture.requests.size)
        assertFalse(fixture.cancellation.cancel())
    }

    @Test
    fun authenticationErrorAndUnexpectedLoginPageDoNotCreateFile() {
        val url = "https://files.example.com/file"
        val unauthorized = Fixture(url to Response(401))
        val status = assertThrows(BrowserDownloadFailure::class.java) { unauthorized.copy(request(url, url)) }
        assertEquals(BrowserDownloadFailure.Reason.HTTP, status.reason)
        assertEquals(401, status.code)
        assertFalse(unauthorized.destination.created)
        val login = Fixture(url to Response(type = "text/html; charset=utf-8"))
        val content = assertThrows(BrowserDownloadFailure::class.java) { login.copy(request(url, url)) }
        assertEquals(BrowserDownloadFailure.Reason.CONTENT, content.reason)
        assertFalse(login.destination.created)
    }

    private fun request(url: String, source: String?) =
        requireNotNull(BrowserDownloadRequest.from(url, "fixture", null, "application/pdf", source))

    private class Fixture(
        vararg responses: Pair<String, Response>,
        private val cookiesEnabled: () -> Boolean = { true },
    ) {
        val cookieRequests = mutableListOf<String>()
        val requests = mutableListOf<Request>()
        var closedResponses = 0
        val destination = Destination()
        val cancellation = BrowserDownloadCancellation()
        private val responses = responses.toMap()

        fun copy(request: BrowserDownloadRequest, progress: (Long, Long) -> Unit = { _, _ -> }) {
            BrowserDownloadTransfer(
                cleartextAllowed = { false },
                cookiesEnabled = cookiesEnabled,
                cookieFor = {
                    cookieRequests += it
                    val path = URI(it).path.trim('/').substringBefore('/')
                    "fixture=$path"
                },
                client = OkHttpClient.Builder().addInterceptor { chain ->
                    val incoming = chain.request().also(requests::add)
                    val response = responses.getValue(incoming.url.toString())
                    okhttp3.Response.Builder()
                        .request(incoming)
                        .protocol(Protocol.HTTP_1_1)
                        .message("fixture")
                        .code(response.status)
                        .header("Content-Type", response.type)
                        .apply { response.redirect?.let { header("Location", it) } }
                        .body(object : ResponseBody() {
                            private val buffer = Buffer().write(response.body)
                            private var closed = false
                            override fun contentLength() = response.length
                            override fun contentType() = response.type.toMediaTypeOrNull()
                            override fun source() = buffer
                            override fun close() {
                                if (!closed) closedResponses++
                                closed = true
                                super.close()
                            }
                        })
                        .build()
                }.build(),
            ).copy(request, cancellation, {
                destination.created = true
                destination
            }, progress)
        }
    }

    private class Destination : BrowserDownloadDestination {
        val bytes = ByteArrayOutputStream()
        var created = false
        var closed = false
        var published = false
        var discarded = false
        var diskFull = false
        var publicationFailed = false
        var publicationCommittedThenFailed = false

        override fun open() = object : OutputStream() {
            override fun write(b: Int) {
                if (diskFull) throw IOException("fixture")
                bytes.write(b)
            }

            override fun close() { closed = true }
        }

        override fun publish() {
            assertTrue(closed)
            if (publicationFailed) throw BrowserDownloadPublicationNotStarted()
            published = true
            if (publicationCommittedThenFailed) throw IOException("fixture acknowledgement lost")
        }

        override fun discard(): Boolean {
            discarded = true
            return true
        }
    }

    private data class Response(
        val status: Int = 200,
        val redirect: String? = null,
        val type: String = "application/pdf",
        val body: ByteArray = byteArrayOf(1, 2, 3),
        val length: Long = body.size.toLong(),
    )
}

class BrowserFilePickerTest {
    @Test fun normalizesAndDeduplicatesAcceptedTypes() {
        val types = browserUploadMimeTypes(listOf(" IMAGE/PNG, image/jpeg", ".PDF", "image/png", "text/*")) {
            mapOf("pdf" to "application/pdf")[it]
        }
        assertEquals(listOf("image/png", "image/jpeg", "application/pdf", "text/*"), types)
    }

    @Test fun ignoresInvalidAcceptTokensAndAllowsExplicitWildcard() {
        val types = browserUploadMimeTypes(listOf("image/png\r\ntext/plain, image, */pdf, .missing, text/html; charset=utf-8")) {
            null
        }
        assertTrue(types.isEmpty())
        assertEquals(listOf("*/*"), browserUploadMimeTypes(listOf("image/png, */*")) { null })
    }

    private class Picker(val web: Any, val url: String)

    @Test fun earlySameUrlNavigationCancelsBeforeTheActivityResultAndLegacyStart() {
        val web = Any()
        val original = Picker(web, "https://example.com/upload")
        val nextDocumentUrl = "https://example.com/upload"
        val delivered = mutableListOf<String?>()
        val pending = PendingBrowserFilePicker(Picker::web) { delivered += null }
        pending.current = original

        assertEquals(original.url, nextDocumentUrl)
        pending.onNavigationStarted(web, sameDocument = false)
        assertEquals(listOf<String?>(null), delivered)
        assertFalse(pending.isCurrent(original))
        // OnActivityResult can run before WebViewClient.onPageStarted.
        if (pending.isCurrent(original)) delivered += "content://fixture/stale"
        pending.cancel() // the legacy start hook
        assertEquals(listOf<String?>(null), delivered)
    }

    @Test fun historyNavigationAndOtherWebViewsDoNotCancelThePendingPicker() {
        val original = Picker(Any(), "https://example.com/upload")
        val delivered = mutableListOf<String?>()
        val pending = PendingBrowserFilePicker(Picker::web) { delivered += null }
        pending.current = original

        pending.onNavigationStarted(original.web, sameDocument = true)
        pending.onNavigationStarted(Any(), sameDocument = false)

        assertSame(original, pending.current)
        assertTrue(delivered.isEmpty())
    }
}
