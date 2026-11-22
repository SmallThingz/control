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
    private enum class State { TRANSFERRING, CANCELLED, COMMITTING }
    private val state = AtomicReference(State.TRANSFERRING)
    private val activeCall = AtomicReference<Call?>(null)
    val cancelled get() = state.get() == State.CANCELLED

    fun cancel(): Boolean {
        if (!state.compareAndSet(State.TRANSFERRING, State.CANCELLED)) return false
        activeCall.get()?.cancel()
        return true
    }

    fun attach(call: Call) {
        activeCall.set(call)
        // Cover cancellation racing with the creation of the next call in a redirect chain.
        if (cancelled) call.cancel()
    }

    fun detach(call: Call) {
        activeCall.compareAndSet(call, null)
    }

    fun check() {
        if (cancelled) throw BrowserDownloadCancelled()
    }

    fun beginCommit() {
        if (!state.compareAndSet(State.TRANSFERRING, State.COMMITTING)) throw BrowserDownloadCancelled()
    }
}

internal class BrowserDownloadCancelled : IOException()
internal class BrowserDownloadFailure(val reason: Reason, val code: Int = 0) : IOException() {
    enum class Reason { CLEAR_TEXT, REDIRECT, HTTP, INCOMPLETE, CONTENT, STORAGE, CLEANUP }
}

internal interface BrowserDownloadDestination {
    fun open(): OutputStream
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
                    if (!response.isSuccessful || response.code == 206) {
                        throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.HTTP, response.code)
                    }
                    save(response, request, cancellation, target, progress)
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

    private fun save(
        response: Response,
        request: BrowserDownloadRequest,
        cancellation: BrowserDownloadCancellation,
        target: (String) -> BrowserDownloadDestination,
        progress: (Long, Long) -> Unit,
    ) {
        val contentEncoding = response.header("Content-Encoding")
        val receivedMime = browserDownloadMime(response.header("Content-Type"))
        val isAttachment = response.header("Content-Disposition").orEmpty()
            .substringBefore(';').trim().equals("attachment", true)
        if (contentEncoding != null && !contentEncoding.equals("identity", true) ||
            receivedMime in htmlDownloadTypes && request.mimeType !in htmlDownloadTypes && !isAttachment
        ) {
            throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.CONTENT)
        }
        val mime = receivedMime.takeUnless { it == defaultDownloadMime } ?: request.mimeType
        val expected = response.body.contentLength()
        val destination = target(mime)
        var published = false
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
            destination.publish()
            published = true
        } finally {
            if (!published && !destination.discard()) throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.CLEANUP)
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
