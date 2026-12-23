package dev.aicore.app.phone.browser

import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.util.Locale

internal enum class BrowserSearchEngine(val queryPrefix: String) {
    DUCKDUCKGO("https://duckduckgo.com/?q="),
    GOOGLE("https://www.google.com/search?q="),
}

internal object BrowserAddress {
    const val MAX_RETAINED_ADDRESS_CHARS = 64 * 1024
    private const val MAX_SEARCH_CHARS = 4096
    private const val MAX_HISTORY_URL_CHARS = 2048
    private val UNSAFE_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:.*")
    private val schemePrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")

    fun fromInput(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val address = if (schemePrefix.containsMatchIn(trimmed)) trimmed else "https://$trimmed"
        return navigationUri(address)?.toASCIIString()
    }

    /** Only the local editor can turn arbitrary text into a search. */
    fun fromOmnibox(input: String, searchEngine: BrowserSearchEngine = BrowserSearchEngine.DUCKDUCKGO): String? {
        val text = input.trim()
        if (text.isEmpty() || text.any { it.isISOControl() }) return null
        val first = text.substringBefore('/')
        val hasScheme = schemePrefix.containsMatchIn(text)
        val authority = fromInput(text)?.let(::navigationUri)
        val host = authority?.host.orEmpty()
        val resemblesAddress = hasScheme || !text.any(Char::isWhitespace) &&
            ('.' in first || '/' in text || ':' in first || '@' in first || host.equals("localhost", ignoreCase = true))
        if (resemblesAddress) return authority?.toASCIIString()
        if (text.length > MAX_SEARCH_CHARS || text.substringBefore(' ').matches(UNSAFE_SCHEME)) return null
        return searchEngine.queryPrefix + URLEncoder.encode(text, Charsets.UTF_8.name())
    }

    fun historyUrl(address: String): String? {
        if (address.length > MAX_HISTORY_URL_CHARS) return null
        val uri = navigationUri(address) ?: return null
        // Query strings and fragments can contain search terms or page-session values.
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        return uri.toASCIIString()
    }

    fun navigationUri(address: String): URI? {
        val uri = try {
            URI(address)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || uri.port !in -1..65535) return null
        return uri
    }

    fun httpsOrigin(address: String): String? {
        val uri = navigationUri(address) ?: return null
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        return "https://${uri.host.lowercase(Locale.ROOT)}$port"
    }

    fun restorableUrl(address: String?): String? =
        address?.takeIf { it.length <= MAX_RETAINED_ADDRESS_CHARS && navigationUri(it) != null }
}

/** Tracks the URL written to the editor, which can lag behind the page while editing. */
internal class BrowserAddressBinding {
    private var boundAddress = ""

    fun bind(url: String): String {
        boundAddress = url
        return url
    }

    fun bindFromPage(url: String, text: CharSequence?, focused: Boolean, preserveDraft: Boolean): String? =
        if (focused || isDraft(text, preserveDraft)) null else bind(url)

    fun isDraft(text: CharSequence?, preserveDraft: Boolean): Boolean =
        preserveDraft || !boundAddress.contentEquals(text ?: "")

    fun capture(text: CharSequence?, focused: Boolean, preserveDraft: Boolean, start: Int, end: Int): Snapshot? {
        val current = text ?: ""
        val draft = isDraft(current, preserveDraft)
        if (!focused && !draft) return null
        val retained = current.takeIf { it.length <= BrowserAddress.MAX_RETAINED_ADDRESS_CHARS }?.toString()
        return Snapshot(retained, focused, draft, start, end)
    }

    data class Snapshot(
        val text: String?,
        val focused: Boolean,
        val draft: Boolean,
        private val selectionStart: Int,
        private val selectionEnd: Int,
    ) {
        val tooLong: Boolean get() = text == null
        // Equal text does not submit an edit; discarded oversized text has no draft to restore.
        val restoresDraft: Boolean get() = draft && !tooLong

        fun restoredText(pageUrl: String?): String? {
            val retained = text ?: return null
            return if (draft) retained else pageUrl ?: retained
        }

        fun selectionIn(text: String): Pair<Int, Int>? {
            if (selectionStart < 0 || selectionEnd < 0) return null
            return selectionStart.coerceAtMost(text.length) to selectionEnd.coerceAtMost(text.length)
        }
    }
}

internal class BrowserAdRules(private val domains: Set<String> = builtInDomains) {
    fun matchingDomain(host: String?, isMainFrame: Boolean): String? {
        if (isMainFrame || host.isNullOrEmpty()) return null
        val normalized = host.removeSuffix(".").lowercase(Locale.ROOT)
        return domains.firstOrNull { rule ->
            val start = normalized.length - rule.length
            (start == 0 || start > 0 && normalized[start - 1] == '.') && normalized.startsWith(rule, start)
        }
    }

    private companion object {
        val builtInDomains = setOf(
            "adnxs.com",
            "adsrvr.org",
            "adservice.google.com",
            "amazon-adsystem.com",
            "criteo.com",
            "criteo.net",
            "doubleclick.net",
            "googlesyndication.com",
            "pubmatic.com",
            "rubiconproject.com",
        )
    }
}
