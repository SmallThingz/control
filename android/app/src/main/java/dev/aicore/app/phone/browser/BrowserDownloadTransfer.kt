package dev.aicore.app.phone.browser

import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class BrowserDownloadRequest private constructor(
    val url: URI,
    val sourceOrigin: String,
    val name: String,
    val mimeType: String,
    val userAgent: String?,
    val maySendCookies: Boolean,
) {
    companion object {
        fun from(
            url: String?, userAgent: String?, disposition: String?, mime: String?, cookieOrigin: String?,
        ): BrowserDownloadRequest? {
            val uri = browserDownloadUri(url) ?: return null
            val origin = browserDownloadOrigin(uri)
            val fallback = uri.path?.substringAfterLast('/').orEmpty()
            return BrowserDownloadRequest(
                uri, origin, browserDownloadName(disposition, fallback), browserDownloadMime(mime),
                userAgent?.takeIf { agent -> agent.none(Char::isISOControl) },
                browserDownloadUri(cookieOrigin)?.let(::browserDownloadOrigin) == origin,
            )
        }
    }
}

internal fun browserDownloadUri(value: String?): URI? {
    val uri = value?.let { runCatching { URI(it) }.getOrNull() } ?: return null
    if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) return null
    if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || uri.port !in -1..65535 || uri.port == 0) return null
    return URI(uri.toASCIIString().substringBefore('#'))
}

private fun browserDownloadOrigin(uri: URI): String {
    val scheme = uri.scheme.lowercase(Locale.ROOT)
    val host = uri.host.lowercase(Locale.ROOT)
    val port = uri.port.takeUnless { it == -1 || it == if (scheme == "https") 443 else 80 }
    return "$scheme://$host" + (port?.let { ":$it" } ?: "")
}

private val mimeTypePattern = Regex("[a-z0-9!#$%&'+.^_\u0060|~-]+/[a-z0-9!#$%&'+.^_\u0060|~-]+")
private const val defaultDownloadMime = "application/octet-stream"
private val htmlDownloadTypes = setOf("text/html", "application/xhtml+xml")
private val downloadRedirectStatuses = setOf(301, 302, 303, 307, 308)
private val retryableResumeStatuses = setOf(408, 429, 500, 502, 503, 504)
private const val MAX_DOWNLOAD_REDIRECTS = 20 // Fetch standard redirect limit.

private fun browserDownloadMime(value: String?): String =
    value?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        ?.takeIf(mimeTypePattern::matches) ?: defaultDownloadMime

private val dispositionParameter = Regex(
    """(?:^|;)\s*([^=;]+?)\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^;]*))""",
)
private val quotedPair = Regex("""\\(["\\])""")
private val unsafeNameCharacters = Regex("""[\p{Cc}\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069<>:"|?*]""")

internal fun browserDownloadName(disposition: String?, fallback: String): String {
    val names = dispositionParameter.findAll(disposition.orEmpty()).associate {
        val value = it.groups[2]?.value?.replace(quotedPair, "$1") ?: it.groupValues[3].trim()
        it.groupValues[1].lowercase(Locale.ROOT) to value
    }
    val extended = names["filename*"]?.split('\'', limit = 3)?.takeIf { it.size == 3 }?.let {
        val charset = when {
            it[0].equals("utf-8", true) -> "UTF-8"
            it[0].equals("iso-8859-1", true) -> "ISO-8859-1"
            else -> return@let null
        }
        runCatching { URLDecoder.decode(it[2].replace("+", "%2B"), charset) }.getOrNull()
    }
    return sequenceOf(extended, names["filename"], fallback)
        .filterNotNull()
        .map {
            it.substringAfterLast('/').substringAfterLast('\\')
                .replace(unsafeNameCharacters, "_")
                .trim { char -> char == '.' || char.isWhitespace() }
        }
        .firstOrNull { it.isNotBlank() }?.let(::fitDownloadName) ?: "download"
}

private fun fitDownloadName(name: String): String {
    // Android's Downloads provider may write to a filesystem with a 255-byte name limit.
    val maxBytes = 255
    if (name.toByteArray(Charsets.UTF_8).size <= maxBytes) return name
    val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        .takeIf { it.toByteArray(Charsets.UTF_8).size <= maxBytes / 2 }.orEmpty()
    val stem = name.removeSuffix(extension)
    val limit = maxBytes - extension.toByteArray(Charsets.UTF_8).size
    var end = 0
    var remaining = limit
    while (end < stem.length) {
        val next = end + Character.charCount(stem.codePointAt(end))
        remaining -= stem.substring(end, next).toByteArray(Charsets.UTF_8).size
        if (remaining < 0) break
        end = next
    }
    return stem.substring(0, end) + extension
}

internal class BrowserDownloadCancellation {
    private enum class State { TRANSFERRING, CANCELLED, PAUSED, COMMITTING }
    private val state = AtomicReference(State.TRANSFERRING)
    private val activeCall = AtomicReference<Call?>(null)
    val cancelled get() = state.get() == State.CANCELLED
    val paused get() = state.get() == State.PAUSED
    fun pause(): Boolean {
        if (!state.compareAndSet(State.TRANSFERRING, State.PAUSED)) return false
        activeCall.get()?.cancel()
        return true
    }

    fun cancel(): Boolean {
        if (!state.compareAndSet(State.TRANSFERRING, State.CANCELLED)) return false
        activeCall.get()?.cancel()
        return true
    }

    fun attach(call: Call) {
        activeCall.set(call)
        // Cover cancellation racing with the creation of the next call in a redirect chain.
        if (cancelled || paused) call.cancel()
    }

    fun detach(call: Call) {
        activeCall.compareAndSet(call, null)
    }

    fun check() {
        if (cancelled) throw BrowserDownloadCancelled()
        if (paused) throw BrowserDownloadPaused()
    }

    fun beginCommit() {
        if (!state.compareAndSet(State.TRANSFERRING, State.COMMITTING)) {
            check()
            throw BrowserDownloadCancelled()
        }
    }
}

internal class BrowserDownloadCancelled : IOException()
// A destination may signal this only when it proves publication did not begin
// and its exact unpublished destination is still safe to discard.
internal class BrowserDownloadPublicationNotStarted : IOException()
internal class BrowserDownloadFailure(val reason: Reason, val code: Int = 0) : IOException() {
    enum class Reason { CLEAR_TEXT, REDIRECT, HTTP, INCOMPLETE, CONTENT, STORAGE, CLEANUP }
}

internal interface BrowserDownloadDestination {
    fun open(): OutputStream
    // Exceptions after a publication attempt are ambiguous unless the
    // implementation proves publication never began.
    fun publish()
    fun discard(): Boolean
}

private val browserDownloadClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
}

internal class BrowserDownloadTransfer(
    private val cleartextAllowed: (String) -> Boolean,
    private val cookiesEnabled: () -> Boolean,
    private val cookieFor: (String) -> String?,
    private val client: Call.Factory = browserDownloadClient,
) {
    fun copy(
        request: BrowserDownloadRequest,
        cancellation: BrowserDownloadCancellation,
        target: (String) -> BrowserDownloadDestination,
        progress: (Long, Long) -> Unit,
    ) {
        receive(request, cancellation, null) { response, _ ->
            if (!response.isSuccessful || response.code == 206) {
                throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.HTTP, response.code)
            }
            save(response, request, cancellation, target, progress)
        }
    }

    // Opt-in resumable route. Unsupported validators/length are reported as
    // restart-only before creating a destination (ordinary copy remains
    // available). The service manager decides whether to offer ordinary save.
    fun startPartial(
        request: BrowserDownloadRequest, cancellation: BrowserDownloadCancellation,
        target: (job: String, name: String, mime: String, total: Long) -> BrowserOwnedPartial,
        journal: BrowserPartialJournal,
        ordinaryTarget: ((String) -> BrowserDownloadDestination)? = null,
        onPartialAdmitted: () -> Unit = {},
        progress: (Long, Long) -> Unit,
    ): BrowserPartialResult {
        val lease = BrowserPartialTransferGate.enter()
            ?: return BrowserPartialResult(BrowserPartialState.BUSY, null)
        var result = BrowserPartialResult(BrowserPartialState.INTERRUPTED, null)
        var ordinary = false
        var ownerAttempted = false
        var knownReceipt: BrowserPartialReceipt? = null
        try {
            receive(request, cancellation, null) { response, uri ->
                if (!response.isSuccessful || response.code == 206)
                    throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.HTTP, response.code)
                val admission = browserPartialAdmission(response)
                // A valid MIME can exceed the bounded partial receipt format.
                // Decide before even querying the journal or attempting a row;
                // the exact already-admitted response is still an ordinary save.
                val resumableMime = admission?.let {
                    admittedDownloadMime(response, request).takeIf { mime -> mime.length <= 128 }
                }
                val journalAdmits = admission?.takeIf { resumableMime != null }?.let {
                    try {
                        journal.admits(it.total)
                    } catch (failure: BrowserPartialStorageUncertain) {
                        // No new partial or owned row exists yet. An unrelated
                        // uncertain journal must stay untouched, but need not
                        // block an independent, ordinary one-shot destination.
                        if (ordinaryTarget == null) throw failure
                        false
                    }
                } ?: false
                if (admission == null || resumableMime == null || !journalAdmits) {
                    if (ordinaryTarget == null) result = BrowserPartialResult(BrowserPartialState.RESTART_ONLY, null)
                    else {
                        // The ordinary path consumes the already admitted response.
                        // A nonresumable or one-shot URL is never fetched twice.
                        ordinary = true
                        save(response, request, cancellation, ordinaryTarget, progress)
                        result = BrowserPartialResult(BrowserPartialState.COMPLETE, null)
                    }
                } else {
                    val mime = resumableMime
                    val job = java.util.UUID.randomUUID().toString()
                    // Once insertion may have happened we cannot infer clean
                    // storage even if provider verification or journal creation fails.
                    ownerAttempted = true
                    val owned = target(job, request.name, mime, admission.total)
                    val receipt = BrowserPartialReceipt(job, owned.mediaId, browserDownloadFingerprint(request.url),
                        browserDownloadFingerprint(uri), admission.validator, admission.total, 0, request.name, mime)
                    if (owned.job != job) throw BrowserPartialStorageUncertain()
                    knownReceipt = receipt
                    try {
                        journal.checkpoint(receipt)
                    } catch (_: Exception) {
                        val discarded = runCatching { owned.discard(receipt) }.getOrDefault(false)
                        // Journal commit failed or is uncertain. Even after
                        // removing the new item, never claim a clean receipt.
                        result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN,
                            receipt.takeUnless { discarded })
                        return@receive
                    }
                    onPartialAdmitted()
                    result = copyBrowserPartial(response, receipt, owned, journal, cancellation, progress)
                }
            }
        } catch (_: BrowserDownloadCancelled) {
            if (!ownerAttempted) result = BrowserPartialResult(BrowserPartialState.CANCELLED, null)
            else if (result.state == BrowserPartialState.INTERRUPTED && result.receipt == null)
                result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, knownReceipt)
        } catch (_: BrowserDownloadPaused) {
            if (!ownerAttempted) result = BrowserPartialResult(BrowserPartialState.PAUSED, null)
            else if (result.state == BrowserPartialState.INTERRUPTED && result.receipt == null)
                result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, knownReceipt)
        } catch (_: BrowserPartialStorageUncertain) {
            result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, knownReceipt)
        } catch (failure: BrowserDownloadFailure) {
            if (ordinary || !ownerAttempted && failure.reason != BrowserDownloadFailure.Reason.CLEANUP)
                throw failure
            if (result.state == BrowserPartialState.INTERRUPTED && result.receipt == null)
                result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, knownReceipt)
        } catch (failure: IOException) {
            if (ordinary || !ownerAttempted) throw failure
            if (result.state == BrowserPartialState.INTERRUPTED && result.receipt == null)
                result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, knownReceipt)
        }
        catch (failure: Exception) {
            if (ordinary) throw failure
            if (ownerAttempted || failure is SecurityException)
                result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, knownReceipt)
            else throw failure
        }
        finally { lease.close() }
        return result
    }

    // Resume never forwards validators to unadmitted redirect targets. A
    // freshly confirmed original link must match the persistent fingerprint;
    // full raw URLs and WebView cookies are not part of the receipt.
    fun resume(
        request: BrowserDownloadRequest, receipt: BrowserPartialReceipt,
        cancellation: BrowserDownloadCancellation, target: BrowserOwnedPartial,
        journal: BrowserPartialJournal, progress: (Long, Long) -> Unit,
    ): BrowserPartialResult {
        if (!receipt.admits(request) || target.job != receipt.job || target.mediaId != receipt.mediaId)
            return BrowserPartialResult(BrowserPartialState.RESTART_REQUIRED, receipt)
        val lease = BrowserPartialTransferGate.enter()
            ?: return BrowserPartialResult(BrowserPartialState.BUSY, receipt)
        var current = receipt
        var result = BrowserPartialResult(BrowserPartialState.INTERRUPTED, receipt)
        val budget = BrowserResumeBudget()
        var scratch: ByteArray? = null
        fun terminal() = result.state == BrowserPartialState.COMPLETE ||
            result.state == BrowserPartialState.CANCELLED || result.state == BrowserPartialState.STORAGE_UNCERTAIN
        try {
            while (true) {
                if (!journal.contains(current)) return BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, current)
                when (target.presence(current)) {
                    BrowserPartialPresence.OWNED -> Unit
                    BrowserPartialPresence.NOT_VISIBLE ->
                        return BrowserPartialResult(BrowserPartialState.RESTART_REQUIRED, current, absentOnly = true)
                    BrowserPartialPresence.UNCERTAIN ->
                        return BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, current)
                }
                val start = current.committed
                receive(request, cancellation, current) { response, uri ->
                    // A temporary error at the exact range destination proves
                    // neither a changed entity nor an admitted representation.
                    // Keep the last durable checkpoint for an explicit retry.
                    if (current.committed < current.total && current.matchesEffective(uri) &&
                        response.code in retryableResumeStatuses)
                        throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.HTTP, response.code)
                    val endExclusive = current.validateResume(uri, response)
                    if (runCatching { admittedDownloadMime(response, request) }.getOrNull() != current.mime)
                        throw BrowserDownloadRestartRequired()
                    val buffer = scratch ?: ByteArray(DEFAULT_BUFFER_SIZE).also { scratch = it }
                    result = copyBrowserPartial(response, current, target, journal, cancellation, progress, endExclusive, buffer)
                    // Adopt a synced checkpoint even if response teardown
                    // subsequently throws before receive() returns.
                    if (result.state != BrowserPartialState.STORAGE_UNCERTAIN)
                        result.receipt?.let { current = it }
                }
                if (!result.segmentComplete) return result
                result = result.copy(segmentComplete = false)
                cancellation.check()
                if (!budget.continueAfter(current.committed - start)) return result
            }
        } catch (_: BrowserDownloadRestartRequired) {
            if (!terminal()) result = BrowserPartialResult(BrowserPartialState.RESTART_REQUIRED, current)
        } catch (_: BrowserDownloadPaused) {
            if (!terminal()) result = BrowserPartialResult(BrowserPartialState.PAUSED, current)
        } catch (_: BrowserDownloadCancelled) {
            if (!terminal()) result = discardBrowserPartial(current, target, journal)
        } catch (_: BrowserPartialStorageUncertain) {
            if (!terminal()) result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, current)
        } catch (_: IOException) {
            // An admitted, durable partial remains available for explicit retry.
        } catch (_: Exception) {
            if (!terminal()) result = BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, current)
        } finally { lease.close() }
        return if (result.segmentComplete) result.copy(segmentComplete = false) else result
    }

    // The manager invokes this only for an explicit cancel/discard or
    // restart confirmation. It never truncates/reuses a visible file or a
    // stale receipt. A subsequent fresh start gets a new job/MediaStore row.
    fun discardPartial(receipt: BrowserPartialReceipt, target: BrowserOwnedPartial,
        journal: BrowserPartialJournal, absentOnly: Boolean = false): BrowserPartialResult {
        val lease = BrowserPartialTransferGate.enter()
            ?: return BrowserPartialResult(BrowserPartialState.BUSY, receipt)
        return try { discardBrowserPartial(receipt, target, journal, absentOnly) }
        finally { lease.close() }
    }

    private fun receive(
        request: BrowserDownloadRequest, cancellation: BrowserDownloadCancellation,
        resume: BrowserPartialReceipt?, accepted: (Response, URI) -> Unit,
    ) {
        var url = request.url
        var cookiesAllowed = request.maySendCookies
        var redirects = 0
        while (true) {
            cancellation.check()
            if (url.scheme.equals("http", true) && !cleartextAllowed(url.host)) {
                throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.CLEAR_TEXT)
            }
            val address = url.toASCIIString()
            val headers = Request.Builder().url(address).get().header("Accept-Encoding", "identity")
            if (resume != null && resume.matchesEffective(url)) {
                headers.header("Range", "bytes=${resume.committed}-")
                headers.header("If-Range", resume.validator)
            }
            request.userAgent?.takeIf(::validDownloadHeader)?.let { headers.header("User-Agent", it) }
            if (cookiesAllowed && cookiesEnabled()) {
                cookieFor(address)?.takeIf(::validDownloadHeader)?.let { headers.header("Cookie", it) }
            }
            val call = client.newCall(headers.build())
            cancellation.attach(call)
            val next = try {
                cancellation.check()
                call.execute().use { response ->
                    cancellation.check()
                    if (response.code in downloadRedirectStatuses) {
                        val destination = resolveBrowserDownloadRedirect(url, response.header("Location"))
                        if (++redirects > MAX_DOWNLOAD_REDIRECTS || destination == null) {
                            throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.REDIRECT)
                        }
                        return@use destination
                    }
                    accepted(response, url)
                    null
                }
            } catch (failure: IOException) {
                if (failure !is BrowserDownloadFailure || failure.reason != BrowserDownloadFailure.Reason.CLEANUP) {
                    cancellation.check()
                }
                throw failure
            } finally {
                cancellation.detach(call)
            }
            if (next == null) return
            cookiesAllowed = cookiesAllowed && browserDownloadOrigin(next) == request.sourceOrigin
            url = next
        }
    }

    private fun admittedDownloadMime(response: Response, request: BrowserDownloadRequest): String {
        val contentEncoding = response.header("Content-Encoding")
        val receivedMime = browserDownloadMime(response.header("Content-Type"))
        val isAttachment = response.header("Content-Disposition").orEmpty()
            .substringBefore(';').trim().equals("attachment", true)
        if (contentEncoding != null && !contentEncoding.equals("identity", true) ||
            receivedMime in htmlDownloadTypes && request.mimeType !in htmlDownloadTypes && !isAttachment
        ) {
            throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.CONTENT)
        }
        return receivedMime.takeUnless { it == defaultDownloadMime } ?: request.mimeType
    }

    private fun save(
        response: Response,
        request: BrowserDownloadRequest,
        cancellation: BrowserDownloadCancellation,
        target: (String) -> BrowserDownloadDestination,
        progress: (Long, Long) -> Unit,
    ) {
        val mime = admittedDownloadMime(response, request)
        val expected = response.body.contentLength()
        val destination = target(mime)
        var discardAllowed = true
        try {
            response.body.byteStream().use { input ->
                destination.open().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    progress(copied, expected)
                    while (true) {
                        cancellation.check()
                        val count = input.read(buffer)
                        cancellation.check()
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        progress(copied, expected)
                    }
                    if (expected >= 0 && copied != expected) {
                        throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.INCOMPLETE)
                    }
                }
            }
            cancellation.beginCommit()
            // Publication can make a MediaStore row visible before IPC
            // returns. Never delete that possibly published file just because
            // the caller did not receive successful acknowledgement.
            discardAllowed = false
            try {
                destination.publish()
            } catch (_: BrowserDownloadPublicationNotStarted) {
                discardAllowed = true
                throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.STORAGE)
            } catch (_: Exception) {
                throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.CLEANUP)
            }
        } finally {
            if (discardAllowed && !destination.discard()) throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.CLEANUP)
        }
    }
}

private fun validDownloadHeader(value: String) = value.isNotBlank() && value.all { it in ' '..'~' }

private fun resolveBrowserDownloadRedirect(current: URI, location: String?): URI? {
    if (location.isNullOrBlank()) return null
    val resolved = runCatching {
        val reference = URI(location.trim())
        if (reference.rawAuthority == null && reference.scheme == null && reference.rawPath.isNullOrEmpty() &&
            reference.rawQuery != null
        ) URI(current.toASCIIString().substringBefore('?') + "?" + reference.rawQuery)
        else current.resolve(reference)
    }.getOrNull() ?: return null
    val next = browserDownloadUri(resolved.toString()) ?: return null
    if (current.scheme.equals("https", true) && next.scheme.equals("http", true)) return null
    return next
}
