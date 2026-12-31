package dev.aicore.app.phone.browser

import dev.aicore.app.phone.newIdleSerialWorker
import java.io.IOException
import java.net.InetAddress
import java.net.ConnectException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.CancelledKeyException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.RejectedExecutionException

private const val MAX_OAUTH_URL = 16384
private const val OAUTH_RECEIPT_MS = 180_000L
private val oauthStatePattern = Regex("[A-Za-z0-9_-]{16,256}")
private val oauthChallengePattern = Regex("[A-Za-z0-9_-]{43}")
private val queryNamePattern = Regex("[A-Za-z0-9_.-]{1,128}")
private val oauthEndpoints = mapOf(
    "https://accounts.google.com" to "/o/oauth2/v2/auth",
    "https://login.microsoftonline.com" to "/common/oauth2/v2.0/authorize",
)

private fun safeUri(address: String): URI? =
    if (address.length > MAX_OAUTH_URL || address.any { it.isISOControl() }) null
    else try { URI(address) } catch (_: java.net.URISyntaxException) { null }

private fun decode(value: String) = try { URLDecoder.decode(value, Charsets.UTF_8.name()) }
    catch (_: IllegalArgumentException) { null }

/** Decode only needed fields; never retain account/login hints or decode callback codes. */
private fun fields(uri: URI, wanted: Set<String>, rawValues: Set<String> = emptySet()): Map<String, String>? {
    val query = uri.rawQuery ?: return null
    val seen = HashSet<String>()
    val result = HashMap<String, String>()
    for (part in query.split('&', limit = 65)) {
        if (seen.size >= 64) return null
        val equals = part.indexOf('=')
        if (equals <= 0) return null
        val key = decode(part.substring(0, equals))?.takeIf(queryNamePattern::matches) ?: return null
        if (!seen.add(key)) return null
        if (key in wanted) {
            val value = part.substring(equals + 1)
            result[key] = if (key in rawValues) value else decode(value) ?: return null
        }
    }
    return result
}

/** Exact literal RFC 8252 loopback route; never resolve a supplied hostname. */
internal data class OAuthLoopbackEndpoint(val host: String, val port: Int, val path: String) {
    val authority get() = "$host:$port"
    val ipv6 get() = host == "[::1]"
}
private fun localEndpoint(uri: URI): OAuthLoopbackEndpoint? {
    val port = uri.port.takeIf { it in 1024..65535 } ?: return null
    val host = when (uri.host?.lowercase(java.util.Locale.ROOT)) {
        "localhost" -> "localhost"
        "127.0.0.1" -> "127.0.0.1"
        "[::1]" -> "[::1]"
        else -> return null
    }
    if (uri.scheme != "http" || uri.rawUserInfo != null || uri.rawFragment != null ||
        !uri.rawAuthority.equals("$host:$port", ignoreCase = true)) return null
    val path = uri.rawPath?.ifEmpty { "/" } ?: return null
    if (!path.startsWith('/') || path.any { it.code !in 33..126 || it == '\\' } ||
        path.split('/').any { part ->
            val decoded = decode(part) ?: return null
            decoded in listOf(".", "..") || decoded.any { it == '/' || it == '\\' || it.isISOControl() }
        }) return null
    return OAuthLoopbackEndpoint(host, port, path)
}

internal fun genericLoopbackAuthorization(address: String): Boolean {
    val uri = safeUri(address) ?: return false
    if (BrowserAddress.httpsOrigin(address) == null) return false
    val info = fields(uri, setOf("redirect_uri", "response_type", "client_id")) ?: return false
    return !info["client_id"].isNullOrBlank() && info["response_type"] == "code" && info["redirect_uri"]?.let(::safeUri)?.let(::localEndpoint) != null
}

/** Cheap literal authority prefix before any URI/query parsing. Ordinary
 * remote WebView resources never pay for the loopback receipt parser. */
internal fun possibleLoopbackAddress(raw: String): Boolean {
    val start = when {
        raw.startsWith("http://", ignoreCase = true) -> 7
        raw.startsWith("https://", ignoreCase = true) -> 8
        else -> return false
    }
    return raw.regionMatches(start, "localhost", 0, 9, ignoreCase = true) ||
        raw.regionMatches(start, "127.", 0, 4) || raw.getOrNull(start) == '['
}

/** Refusal only, numeric parsing without DNS or socket creation. Native
 * receiver admission remains the separate exact canonical localEndpoint(). */
private fun literalLoopbackHost(raw: String?): Boolean {
    val host = raw?.lowercase(java.util.Locale.ROOT) ?: return false
    if (host == "localhost" || host == "localhost.") return true
    fun ipv4(value: String): List<Int>? {
        val parts = value.split('.')
        if (parts.size != 4) return null
        return parts.map { part ->
            if (part.length !in 1..3 || part.any { it !in '0'..'9' }) return null
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        }
    }
    ipv4(host.removeSuffix("."))?.let { return it.first() == 127 }
    if (!host.startsWith('[') || !host.endsWith(']')) return false
    val literal = host.substring(1, host.length - 1)
    val halves = literal.split("::", limit = 3)
    if (halves.size > 2) return false
    fun groups(value: String): List<Int>? {
        if (value.isEmpty()) return emptyList()
        val parts = value.split(':')
        val out = ArrayList<Int>(8)
        for ((i, part) in parts.withIndex()) {
            if ('.' in part) {
                if (i != parts.lastIndex) return null
                val bytes = ipv4(part) ?: return null
                out.add((bytes[0] shl 8) or bytes[1])
                out.add((bytes[2] shl 8) or bytes[3])
            } else {
                if (part.length !in 1..4 || part.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
                out.add(part.toIntOrNull(16) ?: return null)
            }
        }
        return out
    }
    val left = groups(halves[0]) ?: return false
    val words = if (halves.size == 1) left else {
        val right = groups(halves[1]) ?: return false
        val zeros = 8 - left.size - right.size
        if (zeros <= 0 || '.' in halves[0]) return false
        left + List(zeros) { 0 } + right
    }
    if (words.size != 8) return false
    return words.take(7).all { it == 0 } && words[7] == 1 ||
        words.take(5).all { it == 0 } && words[5] in listOf(0, 0xffff) && words[6] ushr 8 == 127
}

/** URI rejects some dotted numeric reg-name spellings (e.g. a
 * trailing dot) as a host. Recognize only the exact raw numeric authority
 * for denial, never turn it into a navigable or socket receiver address. */
private fun refusalLoopbackHost(uri: URI): Boolean {
    uri.host?.let { return literalLoopbackHost(it) }
    val raw = uri.rawAuthority ?: return false
    if (!raw.startsWith("127.") || '@' in raw) return false
    val colon = raw.indexOf(':')
    val host = if (colon < 0) raw else raw.substring(0, colon)
    if (colon >= 0) {
        val port = raw.substring(colon + 1)
        if (port.isEmpty() || port.any { it !in '0'..'9' }) return false
    }
    return literalLoopbackHost(host)
}

private fun hashState(state: String): ByteArray? =
    state.takeIf(oauthStatePattern::matches)?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8)) }

private fun fresh(start: Long, now: Long) = now - start in 0..OAUTH_RECEIPT_MS

internal fun knownOAuthAuthorizationEntry(address: String): Boolean {
    val uri = safeUri(address) ?: return false
    val origin = BrowserAddress.httpsOrigin(address) ?: return false
    return oauthEndpoints[origin] == uri.rawPath && uri.rawFragment == null
}

/** Exact endpoint identity for retirement/redaction, not admission.
 * An oversized or malformed query/fragment cannot preserve old authority;
 * actual admission below must still validate the whole original request. */
private fun explicitOAuthAuthorizationOrigin(address: String): String? {
    val endpoint = address.substringBefore('?').substringBefore('#')
    val uri = safeUri(endpoint) ?: return null
    val origin = BrowserAddress.httpsOrigin(endpoint) ?: return null
    return origin.takeIf { oauthEndpoints[it] == uri.rawPath }
}

internal fun explicitOAuthAuthorizationEndpoint(address: String): Boolean =
    explicitOAuthAuthorizationOrigin(address) != null

/** A raw editor draft or incoming cleartext predecessor can normalize to
 * the exact known HTTPS endpoint. Protect only its identity; never parse,
 * decode, retain or authorize the potentially malformed query/fragment. */
private fun sensitiveOAuthAuthorizationOrigin(address: String): String? {
    val endpoint = address.trim().substringBefore('?').substringBefore('#')
    val normalized = when {
        endpoint.startsWith("http://", ignoreCase = true) -> "https://" + endpoint.substring(7)
        "://" !in endpoint -> "https://$endpoint"
        else -> endpoint
    }
    return explicitOAuthAuthorizationOrigin(normalized) ?: run {
        val full = when {
            address.startsWith("http://", ignoreCase = true) -> "https://" + address.trim().substring(7)
            address.contains("://") -> address.trim()
            else -> "https://${address.trim()}"
        }
        full.takeIf(::genericLoopbackAuthorization)?.let(BrowserAddress::httpsOrigin)
    }
}

/** Entry classification intentionally precedes stricter request validation: an
 * invalid Google authorization request must not fall through to the WebView. */
internal fun googleOAuthAuthorizationEndpoint(address: String?): Boolean {
    val raw = address ?: return false
    val uri = BrowserAddress.navigationUri(raw) ?: return false
    return BrowserAddress.httpsOrigin(raw) == "https://accounts.google.com" &&
        uri.rawPath == "/o/oauth2/v2/auth"
}

/** Classify an insecure predecessor only to refuse it, never to upgrade
 * the authorization request itself. Ordinary cleartext links are separate. */
internal fun incomingGoogleAuthorizationEndpoint(address: String?): Boolean {
    // Classify only the exact endpoint prefix for refusal/redaction; a broken
    // query must not turn an authorization into an ordinary retained URL.
    val endpoint = address?.substringBefore('?')?.substringBefore('#') ?: return false
    return googleOAuthAuthorizationEndpoint(endpoint) ||
        endpoint.takeIf { it.startsWith("http://", ignoreCase = true) }
            ?.let { googleOAuthAuthorizationEndpoint("https://" + it.substring(7)) } == true
}

/** A browser launch is not the OAuth receiver. Refuse callback-shaped
 * localhost entries, including the HTTPS form earlier generic link
 * normalization could have produced. Ordinary localhost pages stay ordinary. */
internal fun incomingLocalOAuthCallback(address: String?): Boolean {
    val raw = address ?: return false
    if (!possibleLoopbackAddress(raw)) return false
    // Parse the endpoint independently of the payload. A malformed unrelated
    // value, or an oversized query/fragment, is not permission to retain a
    // callback draft. Only the names are decoded, never response values.
    val fragment = raw.indexOf('#').takeIf { it >= 0 } ?: raw.length
    val query = raw.indexOf('?').takeIf { it >= 0 && it < fragment } ?: fragment
    if (query == raw.length) return false
    val endpoint = try { URI(raw.substring(0, query)) }
        catch (_: java.net.URISyntaxException) { return false }
    if (!localOAuthCallbackEndpoint(endpoint)) return false
    return (query < fragment && callbackResponseShape(endpoint, raw.substring(query + 1, fragment))) ||
        (fragment < raw.length && callbackResponseShape(endpoint, raw.substring(fragment + 1)))
}

/** Also protect an address draft that would be normalized to HTTPS. */
internal fun incomingLocalOAuthCallbackInput(input: String?): Boolean {
    val raw = input?.trim() ?: return false
    return incomingLocalOAuthCallback(raw) ||
        (raw.startsWith("localhost:", ignoreCase = true) || raw.startsWith("localhost.:", ignoreCase = true) ||
            raw.startsWith("127.0.0.1:") || raw.startsWith("[::1]:")) &&
        incomingLocalOAuthCallback("https://$raw")
}

/** Use the same exact shape when the ordinary navigator has already parsed its URI. */
internal fun localOAuthCallbackShape(uri: URI): Boolean =
    localOAuthCallbackEndpoint(uri) &&
        (callbackResponseShape(uri, uri.rawQuery) || callbackResponseShape(uri, uri.rawFragment))

private fun localOAuthCallbackEndpoint(uri: URI): Boolean {
    if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return false
    val port = uri.port
    // Refusal/redaction recognizes equivalent host/port spellings. This
    // does not relax localPort(), which alone admits the exact HTTP receiver.
    if (port !in 1024..65535 || uri.rawUserInfo != null ||
        uri.host?.lowercase(java.util.Locale.ROOT) !in setOf("localhost", "localhost.", "127.0.0.1", "[::1]")) return false
    return true
}

/** WHATWG special-URL dot segment handling, for refusal/redaction only.
 * Count the normalized segments and whether the bottom is empty; repeated
 * slashes are real empty segments, not something URI.normalize may collapse. */
private fun localOAuthCallbackRootPath(path: String?): Boolean {
    if (path == "" || path == "/") return true
    if (path == null || !path.startsWith('/')) return false
    val parts = path.substring(1).splitToSequence('/').iterator()
    var depth = 0
    var bottomEmpty = false
    fun append(empty: Boolean) {
        if (depth == 0) bottomEmpty = empty
        depth++
    }
    while (parts.hasNext()) {
        val part = parts.next()
        val last = !parts.hasNext()
        when {
            part == "." || part.equals("%2e", ignoreCase = true) -> {
                if (last) append(true)
            }
            part == ".." || part.equals(".%2e", ignoreCase = true) ||
                part.equals("%2e.", ignoreCase = true) || part.equals("%2e%2e", ignoreCase = true) -> {
                if (depth > 0) depth--
                if (last) append(true)
            }
            else -> append(part.isEmpty())
        }
    }
    return depth == 1 && bottomEmpty
}

private fun callbackResponseShape(uri: URI, value: String?): Boolean {
    if (!hasOAuthResponseParameter(value)) return false
    if (localOAuthCallbackRootPath(uri.rawPath)) return true
    // Preserve ordinary health/document query uses of "code" while
    // redacting a non-root authorization response and token fragments.
    val names = value.orEmpty().removePrefix("?").splitToSequence('&').mapNotNull { part ->
        val equal = part.indexOf('=')
        if (equal > 0) decode(part.substring(0, equal)) else null
    }.toSet()
    return "state" in names || names.any { it in setOf("access_token", "id_token", "refresh_token") }
}

private val oauthResponseNames = setOf("code", "error", "access_token", "id_token", "refresh_token")
private fun hasOAuthResponseParameter(value: String?): Boolean =
    value?.removePrefix("?")
        ?.splitToSequence('&')?.any { part ->
            val equal = part.indexOf('=')
            equal > 0 && decode(part.substring(0, equal))?.let(oauthResponseNames::contains) == true
        } == true

/** Only the strict HTTP loopback route can reach the existing receiver
 * admission. HTTPS callback-shaped URLs (and unsupported callback fragments)
 * must never become ordinary page navigations. */
internal fun nonReceiverLocalOAuthCallback(address: String): Boolean =
    incomingLocalOAuthCallback(address) && !localOAuthCallbackAddress(address)

/** External-browser handoff, not callback admission or receiver authority. */
internal fun validGoogleOAuthAuthorizationEntry(address: String): Boolean {
    if (!googleOAuthAuthorizationEndpoint(address) || address.any { it.code !in 33..126 }) return false
    val uri = safeUri(address) ?: return false
    if (uri.rawFragment != null || uri.toASCIIString() != address) return false
    val rejected = setOf("code", "error", "access_token", "id_token", "refresh_token", "client_secret", "code_verifier")
    val info = fields(uri, rejected + setOf("response_type", "client_id", "redirect_uri")) ?: return false
    return rejected.none(info::containsKey) && info["response_type"] == "code" &&
        !info["client_id"].isNullOrBlank() && !info["redirect_uri"].isNullOrBlank()
}

internal fun localOAuthCallbackAddress(address: String): Boolean = safeUri(address)?.let(::localEndpoint) != null

internal fun sensitiveOAuthAddress(address: String?): Boolean =
    address != null && (incomingGoogleAuthorizationEndpoint(address) || sensitiveOAuthAuthorizationOrigin(address) != null ||
        localOAuthCallbackAddress(address) || incomingLocalOAuthCallbackInput(address))

internal fun retainedBrowserAddress(address: String?): String? =
    address?.takeUnless(::sensitiveOAuthAddress)?.let(BrowserAddress::restorableUrl)

internal fun sensitiveOAuthHistory(urls: Sequence<Pair<String?, String?>>): Boolean =
    urls.any { (url, originalUrl) -> sensitiveOAuthAddress(url) || sensitiveOAuthAddress(originalUrl) }

/** Sticky per-tab history privacy; observed only at top-level navigation or capture,
 * never in the paint path. Drop transient provider state but keep ordinary safe URL fallback. */
internal class BrowserOAuthPrivacy {
    var historySensitive = false
        private set
    private var activeProvider: String? = null

    fun observe(address: String) {
        val origin = BrowserAddress.httpsOrigin(address)
        val authorizationProvider = sensitiveOAuthAuthorizationOrigin(address)
        if (authorizationProvider != null) {
            historySensitive = true
            activeProvider = authorizationProvider
        } else if (localOAuthCallbackAddress(address) || incomingLocalOAuthCallback(address)) {
            historySensitive = true
        } else if (origin != activeProvider) {
            activeProvider = null
        }
    }

    fun markHistorySensitive() { historySensitive = true }

    fun currentSensitive(address: String?): Boolean = sensitiveOAuthAddress(address) ||
        (address != null && activeProvider != null && BrowserAddress.httpsOrigin(address) == activeProvider)

    fun stableAddress(address: String?): String? {
        if (currentSensitive(address)) return null
        return if (historySensitive) address?.let(BrowserAddress::historyUrl) else retainedBrowserAddress(address)
    }
}

/** One tab, UI thread. No persisted state, requests or authorization code. */
/** A temporary Activity pause is not a new navigation authority. Only the
 * original verified incoming flow may continue on its still-owned renderer. */
internal fun browserPausedIncomingOAuthAllowed(
    browserForeground: Boolean,
    verifiedIncoming: Boolean,
    retainedOwner: Boolean,
    attachedPage: Boolean,
    unobstructedPage: Boolean,
): Boolean = !browserForeground && verifiedIncoming && retainedOwner && attachedPage && unobstructedPage

/** A diagnostic contains only a static reason, never a callback URL or credential. */
internal enum class OAuthAdmissionFailure {
    NO_RECEIPT, EXPIRED, OWNER_CHANGED, NOT_REDIRECT, NOT_MAIN_FRAME, WRONG_METHOD,
    WRONG_PROVIDER, MALFORMED_URL, WRONG_SCHEME, WRONG_HOST, WRONG_PORT, WRONG_PATH, WRONG_ENDPOINT, MALFORMED_RESPONSE, TOKEN_RESPONSE,
    MISSING_STATE, INVALID_STATE, STATE_MISMATCH, INVALID_RESPONSE, WRONG_BASE_QUERY, CHROME_UNAVAILABLE
}

internal sealed interface OAuthAdmission {
    data object NotCallback : OAuthAdmission
    class Rejected(val reason: OAuthAdmissionFailure) : OAuthAdmission
    class Admitted(val ticket: BrowserOAuthLoopback.Ticket) : OAuthAdmission
}

internal class BrowserOAuthLoopback {
    private class Attempt(val initialProvider: String, val endpoint: OAuthLoopbackEndpoint,
        val baseQuery: String?, val hash: ByteArray, val started: Long, val incoming: Boolean) {
        var provider = initialProvider
        val observed = linkedSetOf(initialProvider)
    }
    // Not data classes: never stringify authorization query values.
    internal class Ticket internal constructor(val provider: String, private val endpoint: OAuthLoopbackEndpoint,
        val started: Long, val incoming: Boolean, private var rawTarget: String?) {
        val port get() = endpoint.port
        val authority get() = endpoint.authority
        internal var promptOffered = false
            private set
        internal fun claimPrompt(): Boolean {
            if (promptOffered) return false
            promptOffered = true
            return true
        }
        internal fun retire() { rawTarget = null }
        internal fun take(): BrowserOAuthCallback? {
            val target = rawTarget ?: return null
            rawTarget = null
            return BrowserOAuthCallback(endpoint, target)
        }
        internal fun live(now: Long) = rawTarget != null && fresh(started, now)
        internal fun remaining(now: Long) = (OAUTH_RECEIPT_MS - (now - started)).coerceIn(0L, OAUTH_RECEIPT_MS)
    }

    /** Immutable receipt digest is published only by an admitted original
     * incoming authorization. It grants no transport authority. Retain for
     * the original bounded TTL even after retirement so renderer callbacks
     * arriving late cannot expose the already retired response. */
    private class ResponseRefusal(val endpoint: OAuthLoopbackEndpoint, val hash: ByteArray, val started: Long) {
        fun matches(uri: URI, now: Long): Boolean {
            if (!fresh(started, now) || !refusalLoopbackHost(uri) ||
                !uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return false
            var hasResponse = false
            var hasState = false
            for (query in listOfNotNull(uri.rawQuery, uri.rawFragment)) {
                for (part in query.removePrefix("?").splitToSequence('&')) {
                    val equals = part.indexOf('=')
                    if (equals <= 0) continue
                    val name = decode(part.substring(0, equals)) ?: continue
                    if (name in oauthResponseNames) hasResponse = true
                    if (name == "state") {
                        val candidate = decode(part.substring(equals + 1))?.let(::hashState) ?: continue
                        hasState = MessageDigest.isEqual(hash, candidate) || hasState
                        candidate.fill(0)
                    }
                }
            }
            return hasResponse && hasState
        }
    }
    private val responseRefusal = AtomicReference<ResponseRefusal?>(null)

    private fun currentRefusal(now: Long): ResponseRefusal? {
        val receipt = responseRefusal.get() ?: return null
        if (fresh(receipt.started, now)) return receipt
        responseRefusal.compareAndSet(receipt, null)
        return null
    }

    /** Worker-safe deny-only observation; never opens a connection. */
    fun refusesRendererResponse(address: String, now: Long): Boolean =
        possibleLoopbackAddress(address) &&
            currentRefusal(now)?.let { receipt -> safeUri(address)?.let { receipt.matches(it, now) } } == true

    /** UI gate for wrong scheme, literal host, port or exact path. A valid
     * original HTTP receiver still takes the pre-existing one-shot admission. */
    fun refusesWrongLoopbackResponse(address: String, now: Long): Boolean =
        possibleLoopbackAddress(address) && currentRefusal(now)?.let { receipt ->
            safeUri(address)?.let { receipt.matches(it, now) && localEndpoint(it) != receipt.endpoint }
        } == true

    /** Called only for an already refused callback, before retirement. */
    fun refusalReason(address: String, now: Long): OAuthAdmissionFailure {
        val uri = safeUri(address) ?: return OAuthAdmissionFailure.MALFORMED_URL
        val endpoint = currentRefusal(now)?.takeIf { it.matches(uri, now) }?.endpoint
        return if (endpoint != null) endpointFailure(uri, endpoint)
            else if (uri.scheme != "http") OAuthAdmissionFailure.WRONG_SCHEME
            else OAuthAdmissionFailure.WRONG_ENDPOINT
    }

    private fun endpointFailure(uri: URI, endpoint: OAuthLoopbackEndpoint): OAuthAdmissionFailure = when {
        uri.scheme != "http" -> OAuthAdmissionFailure.WRONG_SCHEME
        uri.host?.lowercase(java.util.Locale.ROOT) != endpoint.host -> OAuthAdmissionFailure.WRONG_HOST
        uri.port != endpoint.port -> OAuthAdmissionFailure.WRONG_PORT
        uri.rawPath?.ifEmpty { "/" } != endpoint.path -> OAuthAdmissionFailure.WRONG_PATH
        else -> OAuthAdmissionFailure.WRONG_ENDPOINT
    }

    private var attempt: Attempt? = null
    private var pending: Ticket? = null

    /** Call only from the explicit browser navigation boundary. */
    fun arm(address: String, now: Long, incoming: Boolean = false): Boolean {
        val generic = genericLoopbackAuthorization(address)
        if (!explicitOAuthAuthorizationEndpoint(address) && !(incoming && generic)) {
            // A deliberate new generic authorization is not continuation
            // of the original caller's receipt, nor can a page link auto-arm it.
            if (generic) clear()
            return false
        }
        // This is an explicitly offered new provider authorization, even
        // if its receipt is malformed. It cannot inherit an older state's
        // receiver authority. Ordinary same-provider observations never arm.
        clear()
        if (!knownOAuthAuthorizationEntry(address) && !(incoming && genericLoopbackAuthorization(address))) return false
        val uri = safeUri(address)?.takeIf { it.rawFragment == null } ?: return false
        val info = fields(uri, setOf("redirect_uri", "response_type", "state", "code_challenge", "code_challenge_method", "client_id")) ?: return false
        val redirect = info["redirect_uri"]?.let(::safeUri) ?: return false
        val endpoint = localEndpoint(redirect) ?: return false
        val base = redirect.rawQuery
        if (base != null && (base.isEmpty() || base.any { it.code !in 33..126 } ||
                fields(redirect, oauthResponseNames + "state")?.isNotEmpty() != false)) return false
        if (incoming && info["client_id"].isNullOrBlank()) return false
        if (info["response_type"] != "code" ||
            info["code_challenge_method"] != "S256" || info["code_challenge"]?.matches(oauthChallengePattern) != true) return false
        val hash = info["state"]?.let(::hashState) ?: return false
        val provider = BrowserAddress.httpsOrigin(address) ?: return false
        attempt = Attempt(provider, endpoint, base, hash, now, incoming)
        if (incoming) responseRefusal.set(ResponseRefusal(endpoint, hash.copyOf(), now))
        return true
    }

    fun canContinue(address: String, now: Long): Boolean {
        val entry = attempt ?: return false
        return fresh(entry.started, now) && BrowserAddress.httpsOrigin(address) == entry.provider
    }

    fun observeHttps(address: String, now: Long) {
        currentRefusal(now) // reclaim expired deny-only digest on the next main-frame observation
        pending?.let { discard(it) }
        val entry = attempt
        val origin = BrowserAddress.httpsOrigin(address)
        if (entry != null && entry.incoming && fresh(entry.started, now) && origin != null) {
            // Only the owning WebView main-frame observation calls this.
            // Bound the original flow; never re-arm on an intermediate hop.
            if (entry.observed.size >= 32 && origin !in entry.observed) { clear(); return }
            entry.observed.add(origin)
            entry.provider = origin
        } else if (!canContinue(address, now)) clear()
    }

    /** Original incoming navigation owns this WebView and bounded chain.
     * A direct server redirect can precede the first document commit. */
    fun incomingSource(pageAddress: String?, rendererAddress: String?, now: Long): String? {
        val entry = attempt ?: return null
        if (!entry.incoming || !fresh(entry.started, now)) return null
        val page = pageAddress?.let(BrowserAddress::httpsOrigin) ?: return null
        val renderer = rendererAddress?.let(BrowserAddress::httpsOrigin)
        if (page !in entry.observed || renderer != null && renderer !in entry.observed) return null
        if (renderer == null && !rendererAddress.isNullOrEmpty() && rendererAddress != "about:blank") return null
        return entry.provider
    }

    /** Classify only callback-shaped responses or the exact already-armed redirect.
     * This observation is diagnostic only and cannot grant new authority. */
    fun isCallbackCandidate(address: String, redirect: Boolean, now: Long): Boolean =
        incomingLocalOAuthCallback(address) || refusesRendererResponse(address, now) ||
            (redirect && attempt?.let { entry -> safeUri(address)?.let(::localEndpoint) == entry.endpoint } == true)

    fun intercept(address: String, providerOrigin: String?, redirect: Boolean, mainFrame: Boolean,
        method: String, now: Long, incomingSourceVerified: Boolean = false): OAuthAdmission {
        val candidate = isCallbackCandidate(address, redirect, now)
        fun rejected(reason: OAuthAdmissionFailure): OAuthAdmission =
            if (candidate) OAuthAdmission.Rejected(reason) else OAuthAdmission.NotCallback
        val entry = attempt ?: return rejected(OAuthAdmissionFailure.NO_RECEIPT)
        if (entry.incoming && !incomingSourceVerified) {
            // Expiry is independently observable even if incomingSource has already declined.
            return rejected(if (!fresh(entry.started, now)) OAuthAdmissionFailure.EXPIRED else OAuthAdmissionFailure.OWNER_CHANGED)
        }
        if (!fresh(entry.started, now)) { clear(); return rejected(OAuthAdmissionFailure.EXPIRED) }
        if (!redirect) return rejected(OAuthAdmissionFailure.NOT_REDIRECT)
        if (!mainFrame) return rejected(OAuthAdmissionFailure.NOT_MAIN_FRAME)
        if (method != "GET") return rejected(OAuthAdmissionFailure.WRONG_METHOD)
        if (providerOrigin != entry.provider) return rejected(OAuthAdmissionFailure.WRONG_PROVIDER)
        val uri = safeUri(address) ?: return rejected(OAuthAdmissionFailure.MALFORMED_URL)
        if (localEndpoint(uri) != entry.endpoint) return rejected(endpointFailure(uri, entry.endpoint))
        val prohibited = setOf("access_token", "id_token", "refresh_token")
        val info = fields(uri, setOf("state", "code", "error") + prohibited, setOf("code", "error"))
            ?: return rejected(OAuthAdmissionFailure.MALFORMED_RESPONSE)
        if (prohibited.any(info::containsKey)) return rejected(OAuthAdmissionFailure.TOKEN_RESPONSE)
        val state = info["state"] ?: return rejected(OAuthAdmissionFailure.MISSING_STATE)
        val hash = hashState(state) ?: return rejected(OAuthAdmissionFailure.INVALID_STATE)
        val matched = MessageDigest.isEqual(entry.hash, hash)
        hash.fill(0)
        if (!matched) return rejected(OAuthAdmissionFailure.STATE_MISMATCH)
        val code = info["code"]
        val error = info["error"]
        if ((code == null) == (error == null) || (code ?: error).isNullOrBlank())
            return rejected(OAuthAdmissionFailure.INVALID_RESPONSE)
        val rawQuery = uri.rawQuery ?: return rejected(OAuthAdmissionFailure.MALFORMED_RESPONSE)
        if (entry.baseQuery != null && !rawQuery.startsWith(entry.baseQuery + "&"))
            return rejected(OAuthAdmissionFailure.WRONG_BASE_QUERY)
        // Keep the exact ASCII query; reject raw Unicode rather than normalizing it.
        if (rawQuery.any { it.code !in 33..126 }) return rejected(OAuthAdmissionFailure.MALFORMED_RESPONSE)
        val target = "${entry.endpoint.path}?$rawQuery"
        clear()
        val ticket = Ticket(entry.provider, entry.endpoint, entry.started, entry.incoming, target).also { pending = it }
        return OAuthAdmission.Admitted(ticket)
    }

    fun owns(ticket: Ticket, now: Long): Boolean {
        if (pending !== ticket) return false
        if (!ticket.live(now)) { discard(ticket); return false }
        return true
    }

    /** Arbitration with a new incoming browser-entry review. This neither
     * offers nor confirms a callback; a stale owner is retired as before. */
    fun hasCurrentPrompt(providerOrigin: () -> String?, ownerVisible: Boolean, now: Long): Boolean {
        val ticket = pending ?: return false
        if (!owns(ticket, now)) return false
        if (!ownerVisible || providerOrigin() != ticket.provider) { discard(ticket); return false }
        return true
    }

    /** Yield one prompt only while its exact validated provider document still owns the
     * foreground browser. Native window focus can return after an Android provider UI
     * closes; retain the bounded in-memory ticket, but never dispatch without consent. */
    fun nextPrompt(expected: Ticket?, providerOrigin: () -> String?, ownerVisible: Boolean,
        focused: Boolean, chromeAvailable: Boolean, now: Long): Ticket? {
        val ticket = pending ?: return null
        if (expected != null && expected !== ticket) return null
        if (!owns(ticket, now)) return null
        if (!ownerVisible || providerOrigin() != ticket.provider) { discard(ticket); return null }
        // Our own displayed popup changes focus/chrome availability. It may
        // complete its action or retire, but cannot be offered a second time.
        if (ticket.promptOffered) return null
        if (!chromeAvailable) { discard(ticket); return null }
        if (!focused || !ticket.claimPrompt()) return null
        return ticket
    }

    fun takeIncoming(ticket: Ticket, now: Long): BrowserOAuthCallback? {
        if (!ticket.incoming || !owns(ticket, now)) return null
        pending = null
        return ticket.take()
    }

    fun confirm(ticket: Ticket, now: Long): BrowserOAuthCallback? {
        if (!owns(ticket, now) || !ticket.promptOffered) return null
        pending = null
        return ticket.take()
    }

    fun discard(ticket: Ticket) {
        ticket.retire()
        if (pending === ticket) pending = null
    }

    fun cancelPrompt() { pending?.let(::discard) }

    fun clear() {
        attempt?.hash?.fill(0)
        attempt = null
        cancelPrompt()
    }
}

/** Only the one-shot local HTTP request, not an externally launchable URL. */
internal class BrowserOAuthCallback internal constructor(private val endpoint: OAuthLoopbackEndpoint, target: String) {
    val port get() = endpoint.port
    private fun literalSocketAddress(ipv6: Boolean) = InetSocketAddress(InetAddress.getByAddress(
        if (ipv6) ByteArray(16).also { it[15] = 1 } else byteArrayOf(127, 0, 0, 1)), port)
    internal fun socketAddress() = literalSocketAddress(endpoint.ipv6)
    // Only the exact admitted hostname has two local address families.
    // Explicit numeric receivers must never change their literal endpoint.
    internal fun alternateSocketAddress(): InetSocketAddress? =
        if (endpoint.host == "localhost") literalSocketAddress(true) else null
    private var target: String? = target
    @Synchronized internal fun takeRequestBytes(): ByteArray? {
        val path = target ?: return null
        target = null
        return ("GET $path HTTP/1.1\r\nHost: ${endpoint.authority}\r\nConnection: close\r\nAccept: text/plain\r\n\r\n").toByteArray(Charsets.US_ASCII)
    }
}

/** Cancellation owns exactly one private channel and wakes only its selector. */
internal class BrowserOAuthCancellation {
    private class Owned(val channel: SocketChannel, val selector: Selector) {
        fun cancel() {
            try { channel.close() } catch (_: IOException) { }
            selector.wakeup()
        }
    }

    private val cancelled = AtomicBoolean()
    private val owned = AtomicReference<Owned?>()
    internal val active get() = !cancelled.get()

    internal fun bind(channel: SocketChannel, selector: Selector): Boolean {
        if (!active) return false
        val link = Owned(channel, selector)
        check(owned.compareAndSet(null, link))
        if (!active) {
            owned.getAndSet(null)?.cancel()
            return false
        }
        return true
    }

    internal fun unbind(channel: SocketChannel) {
        val link = owned.get()
        if (link?.channel === channel) owned.compareAndSet(link, null)
    }

    fun cancel() {
        cancelled.set(true)
        owned.getAndSet(null)?.cancel()
    }
}

private fun withinDeadline(deadline: Long, cancel: BrowserOAuthCancellation) =
    cancel.active && deadline - System.nanoTime() > 0

private fun ready(selector: Selector, key: SelectionKey, operation: Int, deadline: Long,
    cancel: BrowserOAuthCancellation): Boolean {
    key.interestOps(operation)
    while (withinDeadline(deadline, cancel)) {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) return false
        // Selector.select(0) means indefinite wait, never round down to zero.
        selector.select((remaining + 999_999L) / 1_000_000L)
        val admitted = key.isValid && key.readyOps() and operation != 0
        selector.selectedKeys().clear()
        if (admitted && withinDeadline(deadline, cancel)) return true
    }
    return false
}

internal enum class OAuthTransportStage { CONNECT, WRITE, READ }

internal sealed interface OAuthDeliveryResult {
    data object Delivered : OAuthDeliveryResult
    data object Consumed : OAuthDeliveryResult
    data object Cancelled : OAuthDeliveryResult
    data object ReceiverClosed : OAuthDeliveryResult
    data object InvalidStatus : OAuthDeliveryResult
    data object PermissionDenied : OAuthDeliveryResult
    data class Timeout(val stage: OAuthTransportStage) : OAuthDeliveryResult
    data class IoFailure(val stage: OAuthTransportStage) : OAuthDeliveryResult
    data class HttpFailure(val status: Int) : OAuthDeliveryResult
}

/** One HTTP request under one monotonic deadline. Only an admitted localhost
 * may try its other literal family after a refused TCP connect, before any
 * request byte was written. No DNS, response rendering, redirects or replay. */
internal fun deliverOAuthLoopback(callback: BrowserOAuthCallback,
    cancel: BrowserOAuthCancellation = BrowserOAuthCancellation()): OAuthDeliveryResult {
    val request = callback.takeRequestBytes() ?: return OAuthDeliveryResult.Consumed
    val deadline = System.nanoTime() + 4_000_000_000L
    return try {
        val alternate = callback.alternateSocketAddress()
        deliverOAuthConnection(callback.socketAddress(), request, deadline, cancel, alternate != null)
            ?: deliverOAuthConnection(checkNotNull(alternate), request, deadline, cancel, false)
            ?: error("Unexpected second connection fallback")
    } finally {
        request.fill(0)
    }
}

/** Null means only a refused initial connect with no HTTP bytes sent and
 * the original deadline/owner still active. The first channel is closed
 * and unbound before the caller can try the other localhost family. */
private fun deliverOAuthConnection(endpoint: InetSocketAddress, request: ByteArray, deadline: Long,
    cancel: BrowserOAuthCancellation, alternateAllowed: Boolean): OAuthDeliveryResult? {
    var stage = OAuthTransportStage.CONNECT
    fun stopped(): OAuthDeliveryResult =
        if (!cancel.active) OAuthDeliveryResult.Cancelled else OAuthDeliveryResult.Timeout(stage)
    fun ioFailure(): OAuthDeliveryResult =
        if (!cancel.active) OAuthDeliveryResult.Cancelled else OAuthDeliveryResult.IoFailure(stage)
    return try {
        Selector.open().use { selector ->
            SocketChannel.open().use { channel ->
                if (!cancel.bind(channel, selector)) return OAuthDeliveryResult.Cancelled
                try {
                    channel.configureBlocking(false)
                    val key = channel.register(selector, SelectionKey.OP_CONNECT)
                    if (!withinDeadline(deadline, cancel)) return stopped()
                    if (!channel.connect(endpoint)) {
                        do {
                            if (!ready(selector, key, SelectionKey.OP_CONNECT, deadline, cancel)) return stopped()
                        } while (!channel.finishConnect())
                    }
                    stage = OAuthTransportStage.WRITE
                    val outbound = ByteBuffer.wrap(request)
                    while (outbound.hasRemaining()) {
                        if (!withinDeadline(deadline, cancel)) return stopped()
                        if (channel.write(outbound) == 0 &&
                            !ready(selector, key, SelectionKey.OP_WRITE, deadline, cancel)) return stopped()
                    }
                    // Read only a capped status line. No response body is processed.
                    stage = OAuthTransportStage.READ
                    val inbound = ByteBuffer.allocate(128)
                    val line = StringBuilder(96)
                    while (withinDeadline(deadline, cancel) && line.length < 128) {
                        inbound.clear()
                        val count = channel.read(inbound)
                        if (count < 0) return if (!cancel.active) OAuthDeliveryResult.Cancelled else OAuthDeliveryResult.ReceiverClosed
                        if (count == 0) {
                            if (!ready(selector, key, SelectionKey.OP_READ, deadline, cancel)) return stopped()
                            continue
                        }
                        inbound.flip()
                        while (inbound.hasRemaining() && line.length < 128) {
                            val b = inbound.get().toInt() and 0xff
                            if (b == 10) {
                                if (!withinDeadline(deadline, cancel)) return stopped()
                                val status = Regex("HTTP/1\\.[01] ([0-9]{3})(?: .*)?")
                                    .matchEntire(line.toString().trimEnd('\r'))?.groupValues?.get(1)?.toIntOrNull()
                                    ?: return OAuthDeliveryResult.InvalidStatus
                                return when (status) {
                                    in 200..299 -> OAuthDeliveryResult.Delivered
                                    in 100..599 -> OAuthDeliveryResult.HttpFailure(status)
                                    else -> OAuthDeliveryResult.InvalidStatus
                                }
                            }
                            if (b !in 32..126 && b != 13) return OAuthDeliveryResult.InvalidStatus
                            line.append(b.toChar())
                        }
                    }
                    if (line.length >= 128) OAuthDeliveryResult.InvalidStatus else stopped()
                } finally {
                    cancel.unbind(channel)
                }
            }
        }
    } catch (_: ConnectException) {
        if (alternateAllowed && stage == OAuthTransportStage.CONNECT && withinDeadline(deadline, cancel)) null
        else ioFailure()
    } catch (_: IOException) {
        ioFailure()
    } catch (_: CancelledKeyException) {
        ioFailure()
    } catch (_: SecurityException) {
        if (!cancel.active) OAuthDeliveryResult.Cancelled else OAuthDeliveryResult.PermissionDenied
    }
}

internal sealed interface OAuthSubmission {
    class Started(val owner: BrowserOAuthCancellation) : OAuthSubmission
    data object Busy : OAuthSubmission
    data object WorkerUnavailable : OAuthSubmission
}

/** One outstanding user-confirmed callback, no idle polling or resident worker. */
internal object BrowserOAuthLoopbackWorker {
    private val busy = AtomicBoolean()
    private val worker by lazy { newIdleSerialWorker() }

    fun submit(callback: BrowserOAuthCallback,
        finished: (BrowserOAuthCancellation, OAuthDeliveryResult) -> Unit): OAuthSubmission {
        if (!busy.compareAndSet(false, true)) return OAuthSubmission.Busy
        val cancellation = BrowserOAuthCancellation()
        return try {
            worker.execute {
                val ok = try { deliverOAuthLoopback(callback, cancellation) } finally { busy.set(false) }
                finished(cancellation, ok)
            }
            OAuthSubmission.Started(cancellation)
        } catch (_: RejectedExecutionException) {
            busy.set(false)
            OAuthSubmission.WorkerUnavailable
        }
    }
}
