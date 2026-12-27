package dev.aicore.app.phone.browser

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URI
import java.util.UUID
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
        headers: List<Pair<String,String>> = emptyList()): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .apply { headers.forEach { (k,v) -> addHeader(k,v) } }
            .body(object : ResponseBody() {
                private val data = Buffer().writeUtf8(bytes)
                override fun source() = data
                override fun contentType(): MediaType = "application/octet-stream".toMediaType()
                override fun contentLength() = length
            }).build()

    private class Journal : BrowserPartialJournal {
        var receipt: BrowserPartialReceipt? = null
        override fun admits(total: Long) = total <= BROWSER_PARTIAL_LIMIT
        override fun contains(receipt: BrowserPartialReceipt) = this.receipt == receipt
        override fun checkpoint(receipt: BrowserPartialReceipt) {
            val old = this.receipt
            check(old == null && receipt.committed == 0L ||
                old != null && old.copy(committed = receipt.committed) == receipt && receipt.committed >= old.committed)
            this.receipt = receipt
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
        var discarded = false
        var published = false
        fun text() = bytes.toString("UTF-8")
        override fun openAt(receipt: BrowserPartialReceipt): BrowserPartialWriter {
            check(receipt.job == job && receipt.mediaId == mediaId && !published && !discarded)
            check(bytes.size().toLong() >= receipt.committed)
            val prefix = bytes.toByteArray().copyOf(receipt.committed.toInt())
            bytes = ByteArrayOutputStream().apply { write(prefix) }
            opened++
            return object : BrowserPartialWriter {
                override val output: OutputStream = bytes
                override fun sync() = Unit
                override fun close() = Unit
            }
        }
        override fun publish(receipt: BrowserPartialReceipt) {
            check(receipt.job == job && bytes.size().toLong() == receipt.total && receipt.committed == receipt.total)
            published = true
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

    private fun receipt(target: Target, committed: Long = 3): BrowserPartialReceipt =
        BrowserPartialReceipt(target.job, target.mediaId, browserDownloadFingerprint(URI(original)),
            browserDownloadFingerprint(URI(effective)), validator, 6, committed, request.name, request.mimeType)

    private fun validRange() = listOf("ETag" to validator, "Content-Range" to "bytes 3-5/6",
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
