package dev.aicore.app.phone.browser

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URI
import java.util.UUID
import java.util.Collections
import java.util.IdentityHashMap
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class BrowserDownloadResumeTest {
    private val original = "https://origin.invalid/fixture?link=synthetic"
    private val effective = "https://cdn.invalid/file"
    private val request = BrowserDownloadRequest.from(original, "fixture-agent", "attachment; filename=fixture.bin",
        "application/octet-stream", "https://origin.invalid/page")!!
    private val validator = "\"entity-one\""

    private fun response(request: Request, code: Int, bytes: String, length: Long = bytes.length.toLong(),
        headers: List<Pair<String,String>> = emptyList(), beforeSource: () -> Unit = {}): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .apply { headers.forEach { (k,v) -> addHeader(k,v) } }
            .body(object : ResponseBody() {
                private val data = Buffer().writeUtf8(bytes)
                override fun source() = data.also { beforeSource() }
                override fun contentType(): MediaType = "application/octet-stream".toMediaType()
                override fun contentLength() = length
            }).build()

    private class Journal : BrowserPartialJournal {
        var receipt: BrowserPartialReceipt? = null
        var checkpoints = 0
        override fun admits(total: Long) = total <= BROWSER_PARTIAL_LIMIT
        override fun contains(receipt: BrowserPartialReceipt) = this.receipt == receipt
        override fun checkpoint(receipt: BrowserPartialReceipt) {
            val old = this.receipt
            check(old == null && receipt.committed == 0L ||
                old != null && old.copy(committed = receipt.committed) == receipt && receipt.committed >= old.committed)
            this.receipt = receipt
            checkpoints++
        }
        override fun remove(receipt: BrowserPartialReceipt) {
            check(this.receipt == receipt)
            this.receipt = null
        }
    }

    private class Target(override val job: String, initial: String = "") : BrowserOwnedPartial {
        override val mediaId = 42L
        private var bytes = ByteArrayOutputStream().apply { write(initial.toByteArray()) }
        var visibility = BrowserPartialPresence.OWNED
        var nextVisibility: BrowserPartialPresence? = null
        override fun presence(receipt: BrowserPartialReceipt): BrowserPartialPresence =
            visibility.also { nextVisibility?.let { next -> visibility = next; nextVisibility = null } }
        var opened = 0
        val copyBuffers = Collections.newSetFromMap(IdentityHashMap<ByteArray, Boolean>())
        var discarded = false
        var published = false
        var losePublicationAcknowledgement = false
        fun text() = bytes.toString("UTF-8")
        override fun openAt(receipt: BrowserPartialReceipt): BrowserPartialWriter {
            check(receipt.job == job && receipt.mediaId == mediaId && !published && !discarded)
            check(bytes.size().toLong() >= receipt.committed)
            val prefix = bytes.toByteArray().copyOf(receipt.committed.toInt())
            bytes = ByteArrayOutputStream().apply { write(prefix) }
            opened++
            return object : BrowserPartialWriter {
                override val output: OutputStream = object : OutputStream() {
                    override fun write(value: Int) = bytes.write(value)
                    override fun write(buffer: ByteArray, offset: Int, count: Int) {
                        copyBuffers.add(buffer)
                        bytes.write(buffer, offset, count)
                    }
                }
                override fun sync() = Unit
                override fun close() = Unit
            }
        }
        override fun publish(receipt: BrowserPartialReceipt) {
            check(receipt.job == job && bytes.size().toLong() == receipt.total && receipt.committed == receipt.total)
            published = true
            if (losePublicationAcknowledgement) throw java.io.IOException("fixture publication acknowledgement lost")
        }
        override fun discard(receipt: BrowserPartialReceipt): Boolean {
            if (receipt.job != job || published) return false
            discarded = true
            return true
        }
    }

    private fun transfer(handler: (Request) -> Response) = BrowserDownloadTransfer(
        cleartextAllowed = { false }, cookiesEnabled = { true }, cookieFor = { "fixture-only" },
        client = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain -> handler(chain.request()) }.build())

    private fun receipt(target: Target, committed: Long = 3, total: Long = 6): BrowserPartialReceipt =
        BrowserPartialReceipt(target.job, target.mediaId, browserDownloadFingerprint(URI(original)),
            browserDownloadFingerprint(URI(effective)), validator, total, committed, request.name, request.mimeType)

    private fun validRange(start: Long = 3, end: Long = 5, total: Long = 6) =
        listOf("ETag" to validator, "Content-Range" to "bytes $start-$end/$total",
        "Content-Type" to "application/octet-stream")

    @Test fun interruptedTransferReopensExactOwnedPrefixAcrossRedirectWithoutCookieLeak() {
        val journal = Journal()
        lateinit var target: Target
        val events = mutableListOf<Request>()
        var retry = false
        val engine = transfer { req ->
            events += req
            if (req.url.host == "origin.invalid") {
                assertEquals("fixture-only", req.header("Cookie"))
                assertNull(req.header("Range")); assertNull(req.header("If-Range"))
                response(req, 302, "", headers = listOf("Location" to effective))
            } else {
                assertEquals("cdn.invalid", req.url.host)
                assertNull(req.header("Cookie"))
                if (!retry) response(req, 200, "abc", 6, listOf("ETag" to validator))
                else {
                    assertEquals("bytes=3-", req.header("Range"))
                    assertEquals(validator, req.header("If-Range"))
                    response(req, 206, "def", headers = validRange())
                }
            }
        }
        val first = engine.startPartial(request, BrowserDownloadCancellation(),
            { job, _, _, _ -> Target(job).also { target = it } }, journal) { _, _ -> }
        assertEquals(BrowserPartialState.INTERRUPTED, first.state)
        val saved = first.receipt!!
        assertEquals(3L, saved.committed)
        assertEquals(saved, journal.receipt)
        assertEquals("abc", target.text())
        assertFalse(target.published); assertFalse(target.discarded)
        retry = true
        val next = engine.resume(request, saved, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.COMPLETE, next.state)
        assertEquals("abcdef", target.text())
        assertTrue(target.published); assertNull(journal.receipt)
        assertEquals(4, events.size)
    }

    @Test fun rejectedRangesAndChangedEffectiveUrlNeverOpenOrMutateOwnedPartial() {
        val malformed = listOf(
            200 to emptyList(), 416 to emptyList(),
            206 to listOf("ETag" to validator, "Content-Range" to "bytes 2-5/6"),
            206 to listOf("ETag" to "\"different\"", "Content-Range" to "bytes 3-5/6"),
            206 to listOf("ETag" to "W/$validator", "Content-Range" to "bytes 3-5/6"),
            206 to validRange() + ("Content-Encoding" to "gzip"),
            206 to validRange() + ("Content-Range" to "bytes 3-5/6"),
            206 to validRange() + ("ETag" to validator),
        )
        for ((code, headers) in malformed) {
            val target = Target(UUID.randomUUID().toString(), "abc")
            val receipt = receipt(target)
            val journal = Journal().apply { this.receipt = receipt }
            val engine = transfer { req ->
                if (req.url.host == "origin.invalid") response(req, 302, "", headers = listOf("Location" to effective))
                else response(req, code, "def", headers = headers)
            }
            val result = engine.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
            assertEquals(BrowserPartialState.RESTART_REQUIRED, result.state)
            assertEquals(receipt, journal.receipt)
            assertEquals(0, target.opened); assertEquals("abc", target.text())
            assertFalse(target.discarded)
        }
        val target = Target(UUID.randomUUID().toString(), "abc")
        val receipt = receipt(target)
        val journal = Journal().apply { this.receipt = receipt }
        val engine = transfer { req ->
            assertNull(req.header("If-Range"))
            if (req.url.host == "origin.invalid") response(req, 302, "", headers = listOf("Location" to "https://changed.invalid/file"))
            else response(req, 206, "def", headers = validRange())
        }
        assertEquals(BrowserPartialState.RESTART_REQUIRED,
            engine.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }.state)
        assertEquals(0, target.opened)
        assertEquals(BrowserPartialState.CANCELLED, engine.discardPartial(receipt, target, journal).state)
        assertTrue(target.discarded); assertNull(journal.receipt)
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN, engine.discardPartial(receipt, target, journal).state)
    }

    @Test fun transientResumeErrorsKeepExactReceiptWithoutReadingOrWritingBodyAndRequireExplicitRetry() {
        for (status in listOf(408, 429, 500, 502, 503, 504)) {
            val target = Target(UUID.randomUUID().toString(), "abc")
            val saved = receipt(target)
            val journal = Journal().apply { receipt = saved }
            var rangeRequests = 0
            val ignored = Buffer().writeUtf8("not the representation")
            val ignoredSize = ignored.size
            val engine = transfer { req ->
                if (req.url.host == "origin.invalid") {
                    assertNull(req.header("Range")); assertNull(req.header("If-Range"))
                    response(req, 302, "", headers = listOf("Location" to effective))
                } else {
                    assertEquals("bytes=3-", req.header("Range"))
                    assertEquals(validator, req.header("If-Range"))
                    assertNull(req.header("Cookie"))
                    if (rangeRequests++ == 0)
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                            .header("Retry-After", "60")
                            .body(object : ResponseBody() {
                                override fun source() = ignored
                                override fun contentType(): MediaType = "text/html".toMediaType()
                                override fun contentLength() = ignoredSize
                            }).build()
                    else response(req, 206, "def", headers = validRange())
                }
            }
            val interrupted = engine.resume(request, saved, BrowserDownloadCancellation(), target, journal) { _, _ ->
                error("error response must not report transfer progress")
            }
            assertEquals(status.toString(), BrowserPartialState.INTERRUPTED, interrupted.state)
            assertEquals(saved, interrupted.receipt); assertEquals(saved, journal.receipt)
            assertFalse(interrupted.segmentComplete); assertFalse(interrupted.absentOnly)
            assertEquals(1, rangeRequests); assertEquals(ignoredSize, ignored.size)
            assertEquals(0, journal.checkpoints); assertEquals(0, target.opened)
            assertEquals("abc", target.text()); assertFalse(target.published); assertFalse(target.discarded)
            val completed = engine.resume(request, interrupted.receipt!!, BrowserDownloadCancellation(), target, journal) { _, _ -> }
            assertEquals(BrowserPartialState.COMPLETE, completed.state)
            assertEquals(2, rangeRequests); assertEquals(1, target.opened)
            assertEquals("abcdef", target.text()); assertTrue(target.published); assertNull(journal.receipt)
        }
    }

    @Test fun transientErrorAfterCappedRangeRetainsNewSyncedCheckpointForExplicitRetry() {
        val target = Target(UUID.randomUUID().toString(), "abc")
        val saved = receipt(target, total = 9)
        val journal = Journal().apply { receipt = saved }
        var ranges = 0
        val engine = transfer { req ->
            if (req.url.host == "origin.invalid") response(req, 302, "", headers = listOf("Location" to effective))
            else {
                assertEquals(validator, req.header("If-Range"))
                when (ranges++) {
                    0 -> {
                        assertEquals("bytes=3-", req.header("Range"))
                        response(req, 206, "de", headers = validRange(3, 4, 9))
                    }
                    1 -> {
                        assertEquals("bytes=5-", req.header("Range"))
                        response(req, 503, "temporary error", headers = listOf("Retry-After" to "60"))
                    }
                    else -> {
                        assertEquals("bytes=5-", req.header("Range"))
                        response(req, 206, "fghi", headers = validRange(5, 8, 9))
                    }
                }
            }
        }
        val interrupted = engine.resume(request, saved, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.INTERRUPTED, interrupted.state)
        assertFalse(interrupted.segmentComplete)
        assertEquals(saved.advanced(5), interrupted.receipt)
        assertEquals(interrupted.receipt, journal.receipt)
        assertEquals(2, ranges); assertEquals(1, journal.checkpoints); assertEquals(1, target.opened)
        assertEquals("abcde", target.text()); assertFalse(target.published); assertFalse(target.discarded)
        val completed = engine.resume(request, interrupted.receipt!!, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.COMPLETE, completed.state)
        assertEquals(3, ranges); assertEquals(2, target.opened)
        assertEquals("abcdefghi", target.text()); assertTrue(target.published); assertNull(journal.receipt)
    }

    @Test fun transientStatusAtChangedDestinationStillRequiresRestartAndDoesNotLeakValidator() {
        for (status in listOf(408, 429, 500, 502, 503, 504)) {
            val target = Target(UUID.randomUUID().toString(), "abc")
            val saved = receipt(target)
            val journal = Journal().apply { receipt = saved }
            var requests = 0
            val engine = transfer { req ->
                requests++
                assertNull(req.header("Range")); assertNull(req.header("If-Range"))
                if (req.url.host == "origin.invalid")
                    response(req, 302, "", headers = listOf("Location" to "https://changed.invalid/file"))
                else {
                    assertNull(req.header("Cookie"))
                    response(req, status, "temporary error")
                }
            }
            val result = engine.resume(request, saved, BrowserDownloadCancellation(), target, journal) { _, _ -> }
            assertEquals(BrowserPartialState.RESTART_REQUIRED, result.state)
            assertEquals(saved, result.receipt); assertEquals(saved, journal.receipt)
            assertEquals(2, requests); assertEquals(0, journal.checkpoints); assertEquals(0, target.opened)
            assertEquals("abc", target.text()); assertFalse(target.published); assertFalse(target.discarded)
        }
    }

    @Test fun cappedRangesCheckpointBeforeNextRequestAndPublishOnlyOnceAtExactEnd() {
        val target = Target(UUID.randomUUID().toString(), "abc")
        val receipt = receipt(target, total = 9)
        val journal = Journal().apply { this.receipt = receipt }
        var originRequests = 0
        var rangeRequests = 0
        val engine = transfer { req ->
            val offset = 3L + 2 * rangeRequests
            assertEquals(offset, journal.receipt!!.committed)
            assertFalse(target.published)
            if (req.url.host == "origin.invalid") {
                originRequests++
                assertEquals("fixture-only", req.header("Cookie"))
                assertNull(req.header("Range")); assertNull(req.header("If-Range"))
                response(req, 302, "", headers = listOf("Location" to effective))
            } else {
                assertEquals("cdn.invalid", req.url.host)
                assertNull(req.header("Cookie"))
                assertEquals("bytes=$offset-", req.header("Range"))
                assertEquals(validator, req.header("If-Range"))
                val bytes = "defghi".substring(rangeRequests * 2, rangeRequests * 2 + 2)
                rangeRequests++
                response(req, 206, bytes, headers = validRange(offset, offset + 1, 9))
            }
        }
        val result = engine.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.COMPLETE, result.state)
        assertFalse(result.segmentComplete)
        assertTrue(target.published); assertNull(journal.receipt)
        assertEquals("abcdefghi", target.text())
        assertEquals(3, target.opened)
        // Actual OutputStream writes across all three distinct HTTP bodies
        // see the same transfer-owned scratch, not three 8KiB allocations.
        assertEquals(1, target.copyBuffers.size)
        assertEquals(3, originRequests); assertEquals(3, rangeRequests)
    }

    @Test fun cappedResumeRetainsLastCheckpointWhenLaterEntityOrRangeChanges() {
        val badHeaders = listOf(
            listOf("ETag" to "\"changed\"", "Content-Range" to "bytes 5-6/9", "Content-Type" to request.mimeType),
            validRange(4, 5, 9), validRange(5, 6, 10), validRange(5, 9, 9),
            validRange(5, 6, 9) + ("Content-Length" to "3"),
            validRange(5, 6, 9) + ("Content-Encoding" to "gzip"),
        )
        for (headers in badHeaders) {
            val target = Target(UUID.randomUUID().toString(), "abc")
            val receipt = receipt(target, total = 9)
            val journal = Journal().apply { this.receipt = receipt }
            var ranges = 0
            val engine = transfer { req ->
                if (req.url.host == "origin.invalid") response(req, 302, "", headers = listOf("Location" to effective))
                else if (ranges++ == 0) response(req, 206, "de", headers = validRange(3, 4, 9))
                else response(req, 206, "fg", headers = headers)
            }
            val result = engine.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
            assertEquals(BrowserPartialState.RESTART_REQUIRED, result.state)
            assertEquals(receipt.advanced(5), result.receipt)
            assertEquals(result.receipt, journal.receipt)
            assertEquals("abcde", target.text()); assertEquals(1, target.opened)
            assertFalse(target.published); assertFalse(target.discarded)
        }
    }

    @Test fun cappedResumeNeverSendsValidatorsToChangedEffectiveDestination() {
        val target = Target(UUID.randomUUID().toString(), "abc")
        val receipt = receipt(target, total = 9)
        val journal = Journal().apply { this.receipt = receipt }
        var origins = 0
        val engine = transfer { req ->
            when (req.url.host) {
                "origin.invalid" -> response(req, 302, "", headers = listOf("Location" to
                    if (origins++ == 0) effective else "https://changed.invalid/file"))
                "cdn.invalid" -> response(req, 206, "de", headers = validRange(3, 4, 9))
                else -> {
                    assertNull(req.header("If-Range")); assertNull(req.header("Range")); assertNull(req.header("Cookie"))
                    response(req, 206, "fg", headers = validRange(5, 6, 9))
                }
            }
        }
        val result = engine.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.RESTART_REQUIRED, result.state)
        assertEquals(receipt.advanced(5), journal.receipt); assertEquals(journal.receipt, result.receipt)
        assertEquals("abcde", target.text()); assertEquals(1, target.opened)
        assertFalse(target.published); assertFalse(target.discarded)
    }

    @Test fun pauseAndCancelBetweenCappedRangesUseTheNewlyCommittedReceipt() {
        for (pause in listOf(true, false)) {
            val target = Target(UUID.randomUUID().toString(), "abc")
            val receipt = receipt(target, total = 9)
            val journal = Journal().apply { this.receipt = receipt }
            val cancellation = BrowserDownloadCancellation()
            var origins = 0
            val engine = transfer { req ->
                if (req.url.host == "origin.invalid") {
                    if (origins++ > 0) {
                        assertEquals(receipt.advanced(5), journal.receipt)
                        if (pause) assertTrue(cancellation.pause()) else assertTrue(cancellation.cancel())
                    }
                    response(req, 302, "", headers = listOf("Location" to effective))
                } else response(req, 206, "de", headers = validRange(3, 4, 9))
            }
            val result = engine.resume(request, receipt, cancellation, target, journal) { _, _ -> }
            assertEquals(if (pause) BrowserPartialState.PAUSED else BrowserPartialState.CANCELLED, result.state)
            assertEquals(if (pause) receipt.advanced(5) else null, result.receipt)
            assertEquals(result.receipt, journal.receipt)
            assertEquals(1, target.opened); assertFalse(target.published)
            assertEquals(!pause, target.discarded)
        }
    }

    @Test fun truncatedOrOverlongCappedSegmentCannotAdvancePastVerifiedBytesOrPublish() {
        for (body in listOf("d", "def")) {
            val target = Target(UUID.randomUUID().toString(), "abc")
            val receipt = receipt(target, total = 9)
            val journal = Journal().apply { this.receipt = receipt }
            val engine = transfer { req ->
                if (req.url.host == "origin.invalid") response(req, 302, "", headers = listOf("Location" to effective))
                else response(req, 206, body, length = 2, headers = validRange(3, 4, 9))
            }
            val result = engine.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
            val short = body.length == 1
            assertEquals(if (short) BrowserPartialState.INTERRUPTED else BrowserPartialState.RESTART_REQUIRED, result.state)
            assertEquals(receipt.advanced(if (short) 4 else 3), result.receipt)
            assertEquals(result.receipt, journal.receipt); assertFalse(result.segmentComplete)
            assertFalse(target.published); assertFalse(target.discarded)
            assertEquals(if (short) "abcd" else "abc", target.text())
        }
    }

    @Test fun tinyCappedRangesBoundOneResumeAndRetainProgressForAnotherExplicitAttempt() {
        val target = Target(UUID.randomUUID().toString(), "abc")
        val receipt = receipt(target, total = 300)
        val journal = Journal().apply { this.receipt = receipt }
        var ranges = 0
        val engine = transfer { req ->
            if (req.url.host == "origin.invalid") response(req, 302, "", headers = listOf("Location" to effective))
            else {
                val offset = 3L + ranges++
                assertEquals("bytes=$offset-", req.header("Range"))
                response(req, 206, "x", headers = validRange(offset, offset, 300))
            }
        }
        val stopped = engine.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.INTERRUPTED, stopped.state)
        assertEquals(128, ranges); assertEquals(131L, stopped.receipt!!.committed)
        assertEquals(stopped.receipt, journal.receipt); assertFalse(stopped.segmentComplete)
        assertFalse(target.published)
        val again = engine.resume(request, stopped.receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.INTERRUPTED, again.state)
        assertEquals(256, ranges); assertEquals(259L, again.receipt!!.committed)
        val final = engine.resume(request, again.receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.COMPLETE, final.state)
        assertTrue(target.published); assertNull(journal.receipt)
        assertEquals(300, target.text().length)
    }

    @Test fun resumeBudgetAllowsMeaningfulWindowsButBoundsTinyProgressAndTotalSegments() {
        val enough = BrowserResumeBudget(windowSegments = 3, minWindowBytes = 6, maxSegments = 8)
        repeat(7) { assertTrue(enough.continueAfter(2)) }
        assertFalse(enough.continueAfter(2))
        val tiny = BrowserResumeBudget(windowSegments = 3, minWindowBytes = 6, maxSegments = 8)
        assertTrue(tiny.continueAfter(1))
        assertTrue(tiny.continueAfter(1))
        assertFalse(tiny.continueAfter(1))
        // The actual default permits ordinary high-volume capped servers
        // without allocating a large synthetic file or doing network I/O.
        val typical = BrowserResumeBudget()
        repeat(8191) { assertTrue(typical.continueAfter(1024L * 1024)) }
        assertFalse(typical.continueAfter(1024L * 1024))
    }

    @Test fun lateResponseTeardownCannotDowngradeKnownTerminalOutcome() {
        for (expected in listOf(BrowserPartialState.COMPLETE, BrowserPartialState.CANCELLED,
                BrowserPartialState.STORAGE_UNCERTAIN)) {
            val target = Target(UUID.randomUUID().toString(), "abc").apply {
                losePublicationAcknowledgement = expected == BrowserPartialState.STORAGE_UNCERTAIN
            }
            val receipt = receipt(target)
            val journal = Journal().apply { this.receipt = receipt }
            val cancellation = BrowserDownloadCancellation()
            var teardownFailures = 0
            val engine = transfer { req ->
                if (req.url.host == "origin.invalid") response(req, 302, "", headers = listOf("Location" to effective))
                else response(req, 206, "def", headers = validRange(), beforeSource = {
                    if (target.published || target.discarded) {
                        teardownFailures++
                        throw IllegalStateException("fixture response teardown failure")
                    }
                })
            }
            val result = engine.resume(request, receipt, cancellation, target, journal) { _, _ ->
                if (expected == BrowserPartialState.CANCELLED) cancellation.cancel()
            }
            assertEquals(1, teardownFailures)
            assertEquals(expected, result.state)
            assertEquals(expected != BrowserPartialState.CANCELLED, target.published)
            assertEquals(expected == BrowserPartialState.CANCELLED, target.discarded)
            assertEquals(if (expected == BrowserPartialState.STORAGE_UNCERTAIN) receipt else null, journal.receipt)
            assertEquals(journal.receipt, result.receipt)
        }
    }

    @Test fun pauseKeepsReceiptCancelDiscardsAndStaleReceiptCannotMakeRequest() {
        val target = Target(UUID.randomUUID().toString(), "abc")
        val receipt = receipt(target)
        val journal = Journal().apply { this.receipt = receipt }
        val engine = transfer { req ->
            if (req.url.host == "origin.invalid") response(req, 302, "", headers = listOf("Location" to effective))
            else response(req, 206, "def", headers = validRange())
        }
        val pause = BrowserDownloadCancellation()
        val paused = engine.resume(request, receipt, pause, target, journal) { _, _ -> pause.pause() }
        assertEquals(BrowserPartialState.PAUSED, paused.state)
        assertEquals(receipt, journal.receipt)
        assertFalse(target.discarded)
        val cancel = BrowserDownloadCancellation().also { it.cancel() }
        assertEquals(BrowserPartialState.CANCELLED, engine.resume(request, receipt, cancel, target, journal) { _, _ -> }.state)
        assertTrue(target.discarded); assertNull(journal.receipt)
        val forbidden = transfer { error("stale receipt must not make network request") }
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN,
            forbidden.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }.state)
    }

    @Test fun inaccessiblePartialNeverRequestsRangeAndExplicitDiscardRetiresOnlyReceipt() {
        val target = Target(UUID.randomUUID().toString(), "abc")
        val receipt = receipt(target)
        val journal = Journal().apply { this.receipt = receipt }
        val forbidden = transfer { error("no network before exact accessible pending ownership") }
        target.visibility = BrowserPartialPresence.NOT_VISIBLE
        val absent = forbidden.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }
        assertEquals(BrowserPartialState.RESTART_REQUIRED, absent.state)
        assertTrue(absent.absentOnly)
        assertEquals(receipt, journal.receipt)
        assertEquals(0, target.opened)
        assertFalse(target.discarded)
        // A first probe already seeing the previously invisible row may
        // not delete it. Preserve the exact absent-only receipt reason.
        target.visibility = BrowserPartialPresence.OWNED
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN,
            forbidden.discardPartial(receipt, target, journal, absentOnly = absent.absentOnly).state)
        assertEquals(receipt, journal.receipt)
        assertFalse(target.discarded)
        target.visibility = BrowserPartialPresence.NOT_VISIBLE
        // Only an explicit discard/restart retires this private receipt.
        assertEquals(BrowserPartialState.CANCELLED,
            forbidden.discardPartial(receipt, target, journal, absentOnly = absent.absentOnly).state)
        assertNull(journal.receipt)
        assertFalse(target.discarded)
        assertEquals("abc", target.text())
        journal.receipt = receipt
        target.visibility = BrowserPartialPresence.UNCERTAIN
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN,
            forbidden.resume(request, receipt, BrowserDownloadCancellation(), target, journal) { _, _ -> }.state)
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN, forbidden.discardPartial(receipt, target, journal).state)
        assertEquals(receipt, journal.receipt)
        assertFalse(target.discarded)
        // A row that reappears between confirmation probes is not deleted
        // and must remain review-only.
        target.visibility = BrowserPartialPresence.NOT_VISIBLE
        target.nextVisibility = BrowserPartialPresence.OWNED
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN,
            forbidden.discardPartial(receipt, target, journal, absentOnly = absent.absentOnly).state)
        assertEquals(receipt, journal.receipt)
        assertFalse(target.discarded)
    }

    @Test fun weakOrUnknownInitialEntityNeverCreatesPartial() {
        val journal = Journal()
        val engine = transfer { req -> response(req, 200, "abc", headers = listOf("ETag" to "W/$validator")) }
        assertEquals(BrowserPartialState.RESTART_ONLY, engine.startPartial(request, BrowserDownloadCancellation(),
            { _, _, _, _ -> error("unsupported entity must not create partial") }, journal) { _, _ -> }.state)
        assertNull(journal.receipt)
    }

    @Test fun ordinaryFallbackConsumesSameResponseWithoutSecondRequest() {
        val journal = Journal()
        var calls = 0
        var publication = 0
        val saved = ByteArrayOutputStream()
        val engine = transfer { req ->
            calls++
            response(req, 200, "fixture", headers = listOf("ETag" to "W/$validator"))
        }
        val result = engine.startPartial(request, BrowserDownloadCancellation(),
            { _, _, _, _ -> error("unsupported entity must not allocate a partial") }, journal,
            ordinaryTarget = {
                object : BrowserDownloadDestination {
                    override fun open(): OutputStream = saved
                    override fun publish() { publication++ }
                    override fun discard(): Boolean = error("published bytes must not be discarded")
                }
            }, onPartialAdmitted = { error("ordinary transfer must not expose Pause") }) { _, _ -> }
        assertEquals(BrowserPartialState.COMPLETE, result.state)
        assertEquals(1, calls)
        assertEquals(1, publication)
        assertEquals("fixture", saved.toString("UTF-8"))
        assertNull(journal.receipt)
    }


    @Test fun ordinaryFallbackPublicationUncertaintyNeverDeletesOrRetries() {
        val journal = Journal()
        var calls = 0
        var publication = 0
        val saved = ByteArrayOutputStream()
        val cancellation = BrowserDownloadCancellation()
        val engine = transfer { req ->
            calls++
            response(req, 200, "fixture", headers = listOf("ETag" to "W/$validator"))
        }
        val uncertain = assertThrows(BrowserDownloadFailure::class.java) {
            engine.startPartial(request, cancellation,
                { _, _, _, _ -> error("unsupported entity must not allocate a partial") }, journal,
                ordinaryTarget = {
                    object : BrowserDownloadDestination {
                        override fun open(): OutputStream = saved
                        override fun publish() {
                            publication++
                            throw java.io.IOException("fixture acknowledgement lost")
                        }
                        override fun discard(): Boolean = error("possibly published bytes must not be discarded")
                    }
                }, onPartialAdmitted = { error("ordinary transfer must not expose Pause") }) { _, _ -> }
        }
        assertEquals(BrowserDownloadFailure.Reason.CLEANUP, uncertain.reason)
        assertEquals(1, calls)
        assertEquals(1, publication)
        assertEquals("fixture", saved.toString("UTF-8"))
        assertNull(journal.receipt)
        assertFalse(cancellation.cancel())
    }

    @Test fun validLongMimeConsumesOnlyOrdinaryResponseWithoutAccessingPartialJournal() {
        // RFC media subtype length remains below 127; the total exceeds the
        // intentionally smaller 128-character persistent receipt format.
        val mime = "application/vnd." + "a".repeat(115)
        assertTrue(mime.length > 128)
        assertTrue(mime.substringAfter('/').length <= 127)
        var calls = 0
        var publication = 0
        val saved = ByteArrayOutputStream()
        val engine = transfer { req ->
            calls++
            response(req, 200, "fixture", headers = listOf("ETag" to validator, "Content-Type" to mime))
        }
        val journal = object : BrowserPartialJournal {
            override fun admits(total: Long): Boolean = error("nonresumable MIME must not query the journal")
            override fun contains(receipt: BrowserPartialReceipt): Boolean = error("no receipt")
            override fun checkpoint(receipt: BrowserPartialReceipt): Unit = error("no receipt")
            override fun remove(receipt: BrowserPartialReceipt): Unit = error("no receipt")
        }
        val noPartial: (String, String, String, Long) -> BrowserOwnedPartial = { _, _, _, _ ->
            error("nonresumable MIME must not allocate a partial")
        }
        val result = engine.startPartial(request, BrowserDownloadCancellation(), noPartial, journal,
            ordinaryTarget = { exactMime ->
                assertEquals(mime, exactMime)
                object : BrowserDownloadDestination {
                    override fun open(): OutputStream = saved
                    override fun publish() { publication++ }
                    override fun discard(): Boolean = error("published bytes must not be discarded")
                }
            }, onPartialAdmitted = { error("ordinary transfer must not expose Pause") }) { _, _ -> }
        assertEquals(BrowserPartialState.COMPLETE, result.state)
        assertNull(result.receipt)
        assertEquals(1, calls)
        assertEquals(1, publication)
        assertEquals("fixture", saved.toString("UTF-8"))
        // A separate explicit resumable-only request needs restart, not
        // storage recovery, and still does not create or touch a receipt.
        val noOrdinary = engine.startPartial(request, BrowserDownloadCancellation(), noPartial, journal) { _, _ -> }
        assertEquals(BrowserPartialState.RESTART_ONLY, noOrdinary.state)
        assertNull(noOrdinary.receipt)
        assertEquals(2, calls)
        assertEquals(1, publication)
    }

    @Test fun boundedMimeAndInvalidHeaderKeepExistingPartialAdmission() {
        val boundary = "application/vnd." + "a".repeat(112)
        assertEquals(128, boundary.length)
        val invalidLong = "application/vnd." + "a".repeat(60) + " " + "a".repeat(60)
        assertTrue(invalidLong.length > 128)
        for ((header, expected) in listOf(boundary to boundary, invalidLong to request.mimeType)) {
            var calls = 0
            var admitted = 0
            var chosen: Target? = null
            val journal = Journal()
            val engine = transfer { req ->
                calls++
                response(req, 200, "fixture", headers = listOf("ETag" to validator, "Content-Type" to header))
            }
            val result = engine.startPartial(request, BrowserDownloadCancellation(),
                { job, _, mime, _ ->
                    assertEquals(expected, mime)
                    Target(job).also { chosen = it }
                }, journal, ordinaryTarget = { error("admitted MIME must retain the partial route") },
                onPartialAdmitted = { admitted++ }) { _, _ -> }
            assertEquals(BrowserPartialState.COMPLETE, result.state)
            assertEquals(1, calls)
            assertEquals(1, admitted)
            assertNull(result.receipt)
            assertNull(journal.receipt)
            assertTrue(requireNotNull(chosen).published)
            assertEquals("fixture", requireNotNull(chosen).text())
        }
    }

    @Test fun uncertainUnrelatedJournalAllowsOnlyIndependentOrdinarySave() {
        var calls = 0
        var publication = 0
        val saved = ByteArrayOutputStream()
        val engine = transfer { req ->
            calls++
            response(req, 200, "fixture", headers = listOf("ETag" to validator))
        }
        val journal = object : BrowserPartialJournal {
            override fun admits(total: Long): Boolean = throw BrowserPartialStorageUncertain()
            override fun contains(receipt: BrowserPartialReceipt): Boolean = error("unknown receipts must not be touched")
            override fun checkpoint(receipt: BrowserPartialReceipt): Unit = error("must not checkpoint")
            override fun remove(receipt: BrowserPartialReceipt): Unit = error("must not remove")
        }
        val noPartial: (String, String, String, Long) -> BrowserOwnedPartial = { _, _, _, _ ->
            error("uncertain journal must not create a partial")
        }
        val result = engine.startPartial(request, BrowserDownloadCancellation(), noPartial, journal,
            ordinaryTarget = {
                object : BrowserDownloadDestination {
                    override fun open(): OutputStream = saved
                    override fun publish() { publication++ }
                    override fun discard(): Boolean = error("published bytes must not be discarded")
                }
            }, onPartialAdmitted = { error("ordinary transfer must not expose Pause") }) { _, _ -> }
        assertEquals(BrowserPartialState.COMPLETE, result.state)
        assertNull(result.receipt)
        assertEquals(1, calls)
        assertEquals(1, publication)
        assertEquals("fixture", saved.toString("UTF-8"))
        // A caller requiring a resumable partial still sees uncertainty.
        val noOrdinary = engine.startPartial(request, BrowserDownloadCancellation(), noPartial, journal) { _, _ -> }
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN, noOrdinary.state)
        assertNull(noOrdinary.receipt)
        assertEquals(2, calls)
        assertEquals(1, publication)
    }

    @Test fun uncertaintyAfterPartialOwnershipNeverFallsBackToOrdinarySave() {
        var calls = 0
        var owned: Target? = null
        val engine = transfer { req ->
            calls++
            response(req, 200, "fixture", headers = listOf("ETag" to validator))
        }
        val journal = object : BrowserPartialJournal {
            override fun admits(total: Long) = true
            override fun contains(receipt: BrowserPartialReceipt): Boolean = error("unadmitted receipt must not be resumed")
            override fun checkpoint(receipt: BrowserPartialReceipt): Unit = throw BrowserPartialStorageUncertain()
            override fun remove(receipt: BrowserPartialReceipt): Unit = error("unknown receipt must not be removed")
        }
        val result = engine.startPartial(request, BrowserDownloadCancellation(),
            { job, _, _, _ -> Target(job).also { owned = it } }, journal,
            ordinaryTarget = { error("after creating a partial owner we must not fallback") },
            onPartialAdmitted = { error("failed journal must not expose Pause") }) { _, _ -> }
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN, result.state)
        val target = requireNotNull(owned)
        assertEquals(0, target.opened)
        assertTrue(target.discarded)
        assertFalse(target.published)
        assertEquals(1, calls)
    }

    @Test fun preAdmissionFailuresKeepSpecificReasonWithoutStorageOrRetryReceipt() {
        val journal = Journal()
        fun transferFailure(engine: BrowserDownloadTransfer, candidate: BrowserDownloadRequest = request) =
            assertThrows(BrowserDownloadFailure::class.java) {
                engine.startPartial(candidate, BrowserDownloadCancellation(),
                    { _, _, _, _ -> error("pre-admission failure must not insert a row") }, journal) { _, _ -> }
            }
        val denied = transferFailure(transfer { req -> response(req, 403, "denied") })
        assertEquals(BrowserDownloadFailure.Reason.HTTP, denied.reason)
        assertEquals(403, denied.code)
        val content = transferFailure(transfer { req -> response(req, 200, "login",
            headers = listOf("ETag" to validator, "Content-Type" to "text/html")) })
        assertEquals(BrowserDownloadFailure.Reason.CONTENT, content.reason)
        val clear = BrowserDownloadRequest.from("http://fixture.invalid/file", null, null, null, null)!!
        assertEquals(BrowserDownloadFailure.Reason.CLEAR_TEXT,
            transferFailure(transfer { error("cleartext must not open a connection") }, clear).reason)
        val offline = java.net.UnknownHostException("synthetic")
        assertSame(offline, assertThrows(java.net.UnknownHostException::class.java) {
            transfer { throw offline }.startPartial(request, BrowserDownloadCancellation(),
                { _, _, _, _ -> error("no storage on unreachable host") }, journal) { _, _ -> }
        })
        assertNull(journal.receipt)
    }

    @Test fun ambiguousProviderInsertionDoesNotClaimCleanRestart() {
        val journal = Journal()
        val engine = transfer { req -> response(req, 200, "abc", headers = listOf("ETag" to validator)) }
        val result = engine.startPartial(request, BrowserDownloadCancellation(),
            { _, _, _, _ -> throw BrowserPartialStorageUncertain() }, journal) { _, _ -> }
        assertEquals(BrowserPartialState.STORAGE_UNCERTAIN, result.state)
        assertNull(result.receipt)
        assertNull(journal.receipt)
    }

}
