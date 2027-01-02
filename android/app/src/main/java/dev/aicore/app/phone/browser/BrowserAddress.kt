package dev.aicore.app.phone.browser

import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.util.Locale

internal enum class BrowserSearchEngine(val queryPrefix: String) {
    BRAVE("https://search.brave.com/search?q="),
    DUCKDUCKGO("https://duckduckgo.com/?q="),
    GOOGLE("https://www.google.com/search?q="),
    BING("https://www.bing.com/search?q="),
    STARTPAGE("https://www.startpage.com/sp/search?query="),
    ECOSIA("https://www.ecosia.org/search?q="),
    MOJEEK("https://www.mojeek.com/search?q="),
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
    fun fromOmnibox(input: String, searchEngine: BrowserSearchEngine = BrowserSearchEngine.BRAVE): String? {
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
        if (address.length > MAX_HISTORY_URL_CHARS || sensitiveOAuthAddress(address)) return null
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
        if (localOAuthCallbackShape(uri)) return null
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
/** The activity has consumed the incoming receipt; report unavailable rather than silently dropping it. */
internal fun incomingAddressAvailable(text: CharSequence?, unavailable: () -> Unit): Boolean {
    if (text != null) return true
    unavailable()
    return false
}

internal class BrowserAddressBinding {
    private var boundAddress = ""

    fun bind(url: String): String {
        boundAddress = url
        return url
    }

    fun bindFromPage(url: String, text: CharSequence?, focused: Boolean, preserveDraft: Boolean): String? =
        if (focused || isDraft(text, preserveDraft)) null else bind(url)

    fun isDraft(text: CharSequence?, preserveDraft: Boolean): Boolean =
        preserveDraft || text == null || !boundAddress.contentEquals(text)

    fun capture(text: CharSequence?, focused: Boolean, preserveDraft: Boolean, start: Int, end: Int): Snapshot? {
        val current = text ?: return null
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
    // Direct address-bar loads remain available. Page links, redirects and popup
    // targets must not evade filtering just by becoming a top-level document.
    fun matchingDomain(host: String?, isMainFrame: Boolean, pageInitiated: Boolean = false): String? {
        if ((isMainFrame && !pageInitiated) || host.isNullOrEmpty()) return null
        val normalized = host.removeSuffix(".").lowercase(Locale.ROOT)
        var candidate = normalized
        while (true) {
            if (candidate in domains) return candidate
            val dot = candidate.indexOf('.')
            if (dot < 0) return null
            candidate = candidate.substring(dot + 1)
        }
    }

    fun resourceType(path: String?, headers: Map<String, String>): String {
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        when (header("Sec-Fetch-Dest")?.lowercase(Locale.ROOT)) {
            "script", "worker", "sharedworker", "serviceworker" -> return "script"
            "style" -> return "stylesheet"
            "image" -> return "image"
            "iframe", "frame" -> return "subdocument"
            "video", "audio", "track" -> return "media"
            "font" -> return "font"
            "object", "embed" -> return "object"
            "empty" -> return "xmlhttprequest"
        }
        return when (path?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)) {
            "js", "mjs" -> "script"
            "css" -> "stylesheet"
            "gif", "jpg", "jpeg", "webp", "png", "svg", "ico", "avif" -> "image"
            "woff", "woff2", "ttf", "otf" -> "font"
            "mp3", "mp4", "webm", "m3u8", "ogg" -> "media"
            "html", "htm" -> "subdocument"
            else -> when (header("Accept")?.substringBefore('/')) {
                "image" -> "image"
                "video", "audio" -> "media"
                else -> "other"
            }
        }
    }

    // Popunders can consume a real tap, so WebView's userGesture signal alone is insufficient.
    private val popupHosts = Regex("""(?:^|[.])(?:moviesmod[0-9]*|driveseed)[.][a-z0-9-]+(?:[.][a-z]{2})?[.]?$""")

    fun suppressPageWindows(host: String?): Boolean =
        host != null && popupHosts.containsMatchIn(host.lowercase(Locale.ROOT))

    val popupGuard = """
        (() => {
          if (!/${popupHosts.pattern}/i.test(location.hostname)) return;
          function follow(event) {
            if (!event.isTrusted) return;
            const target = event.type === 'submit' ? event.target :
              event.composedPath().find(el => el.matches?.('a[href],area[href]'));
            if (!target) return;
            const name = target.target || document.querySelector('base[target]')?.target;
            if (name && !['_self','_top','_parent'].includes(name.toLowerCase())) target.target = '_self';
          }
          addEventListener('click', follow, true);
          addEventListener('submit', follow, true);
        })();
    """.trimIndent()

    private companion object {
        val builtInDomains = setOf(
            "ad-delivery.net",
            "adcash.com",
            "adform.net",
            "adnxs-simple.com",
            "adnxs.com",
            "adroll.com",
            "ads-twitter.com",
            "ads.linkedin.com",
            "ads.yahoo.com",
            "adsafeprotected.com",
            "adservice.google.co.uk",
            "adservice.google.com",
            "adskeeper.co.uk",
            "adskeeper.com",
            "adsrvr.org",
            "adsterra.com",
            "adsterra.net",
            "advertising.com",
            "adworldmedia.com",
            "adxpansion.com",
            "adzerk.net",
            "amazon-adsystem.com",
            "bidvertiser.com",
            "casalemedia.com",
            "clickadu.com",
            "clickaine.com",
            "cobalten.com",
            "criteo.com",
            "criteo.net",
            "directlinkk.com",
            "doubleclick.com",
            "doubleclick.net",
            "exoclick.com",
            "exosrv.com",
            "googleadservices.com",
            "googlesyndication.com",
            "googletagservices.com",
            "hilltopads.net",
            "indexww.com",
            "inmobi.com",
            "juicyads.com",
            "mgid.com",
            "monetag.com",
            "onclickads.net",
            "onclickalgo.com",
            "onclickperformance.com",
            "onclickpulse.com",
            "onclkds.com",
            "openx.net",
            "outbrain.com",
            "popads.net",
            "popcash.net",
            "popunder.net",
            "propellerads.com",
            "pubmatic.com",
            "pushame.com",
            "revcontent.com",
            "revmob.com",
            "richpush.co",
            "rubiconproject.com",
            "smartadserver.com",
            "syndication.realsrv.com",
            "taboola.com",
            "teads.tv",
            "trafficfactory.biz",
            "trafficjunky.net",
            "unityads.unity3d.com",
            "zedo.com",
        )
    }
}
