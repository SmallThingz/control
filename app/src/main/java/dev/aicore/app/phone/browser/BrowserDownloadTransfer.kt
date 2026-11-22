package dev.aicore.app.phone.browser

import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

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
    val cancelled get() = state.get() == State.CANCELLED

    fun cancel(): Boolean = state.compareAndSet(State.TRANSFERRING, State.CANCELLED)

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

internal class BrowserDownloadTransfer(
    private val cleartextAllowed: (String) -> Boolean,
    private val cookieFor: (String) -> String?,
    private val openConnection: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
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
            val connection = openConnection(url)
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("Accept-Encoding", "identity")
                request.userAgent?.let { connection.setRequestProperty("User-Agent", it) }
                if (cookiesAllowed) {
                    val cookie = cookieFor(url.toASCIIString())
                    if (!cookie.isNullOrBlank() && cookie.none(Char::isISOControl)) {
                        connection.setRequestProperty("Cookie", cookie)
                    }
                }
                val status = connection.responseCode
                cancellation.check()
                if (status in downloadRedirectStatuses) {
                    val next = resolveBrowserDownloadRedirect(url, connection.getHeaderField("Location"))
                    if (++redirects > MAX_DOWNLOAD_REDIRECTS || next == null) {
                        throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.REDIRECT)
                    }
                    cookiesAllowed = cookiesAllowed && browserDownloadOrigin(next) == request.sourceOrigin
                    url = next
                    continue
                }
                if (status !in 200..299 || status == 206) {
                    throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.HTTP, status)
                }
                save(connection, request, cancellation, target, progress)
                return
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun save(
        connection: HttpURLConnection,
        request: BrowserDownloadRequest,
        cancellation: BrowserDownloadCancellation,
        target: (String) -> BrowserDownloadDestination,
        progress: (Long, Long) -> Unit,
    ) {
        val contentEncoding = connection.getHeaderField("Content-Encoding")
        val receivedMime = browserDownloadMime(connection.contentType)
        val isAttachment = connection.getHeaderField("Content-Disposition").orEmpty()
            .substringBefore(';').trim().equals("attachment", true)
        if (contentEncoding != null && !contentEncoding.equals("identity", true) ||
            receivedMime in htmlDownloadTypes && request.mimeType !in htmlDownloadTypes && !isAttachment
        ) {
            throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.CONTENT)
        }
        val mime = receivedMime.takeUnless { it == defaultDownloadMime } ?: request.mimeType
        val expected = connection.contentLengthLong
        val destination = target(mime)
        var published = false
        try {
            connection.inputStream.use { input ->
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
