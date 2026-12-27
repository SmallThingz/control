package dev.aicore.app.phone.browser

import dev.aicore.app.phone.newIdleSerialWorker
import java.io.IOException
import java.net.InetAddress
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

private fun localPort(uri: URI): Int? {
    val port = uri.port.takeIf { it in 1024..65535 } ?: return null
    if (uri.scheme != "http" || uri.rawUserInfo != null || uri.rawFragment != null ||
        !uri.rawAuthority.equals("localhost:$port", ignoreCase = true) ||
        uri.rawPath !in listOf("", "/")) return null
    return port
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
    return explicitOAuthAuthorizationOrigin(normalized)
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
    if (!raw.startsWith("http://localhost", ignoreCase = true) &&
        !raw.startsWith("https://localhost", ignoreCase = true)) return false
    // Parse the endpoint independently of the payload. A malformed unrelated
    // value, or an oversized query/fragment, is not permission to retain a
    // callback draft. Only the names are decoded, never response values.
    val fragment = raw.indexOf('#').takeIf { it >= 0 } ?: raw.length
    val query = raw.indexOf('?').takeIf { it >= 0 && it < fragment } ?: fragment
    if (query == raw.length) return false
    val endpoint = try { URI(raw.substring(0, query)) }
        catch (_: java.net.URISyntaxException) { return false }
    if (!localOAuthCallbackEndpoint(endpoint)) return false
    return (query < fragment && hasOAuthResponseParameter(raw.substring(query + 1, fragment))) ||
        (fragment < raw.length && hasOAuthResponseParameter(raw.substring(fragment + 1)))
}

/** Also protect an address draft that would be normalized to HTTPS. */
internal fun incomingLocalOAuthCallbackInput(input: String?): Boolean {
    val raw = input?.trim() ?: return false
    return incomingLocalOAuthCallback(raw) ||
        (raw.startsWith("localhost:", ignoreCase = true) || raw.startsWith("localhost.:", ignoreCase = true)) &&
        incomingLocalOAuthCallback("https://$raw")
}

/** Use the same exact shape when the ordinary navigator has already parsed its URI. */
internal fun localOAuthCallbackShape(uri: URI): Boolean =
    localOAuthCallbackEndpoint(uri) &&
        (hasOAuthResponseParameter(uri.rawQuery) || hasOAuthResponseParameter(uri.rawFragment))

private fun localOAuthCallbackEndpoint(uri: URI): Boolean {
    if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return false
    val port = uri.port
    // Refusal/redaction recognizes equivalent host/port spellings. This
    // does not relax localPort(), which alone admits the exact HTTP receiver.
    if (port !in 1024..65535 || uri.rawUserInfo != null ||
        !(uri.host.equals("localhost", ignoreCase = true) || uri.host.equals("localhost.", ignoreCase = true)) ||
        !localOAuthCallbackRootPath(uri.rawPath)) return false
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

internal fun localOAuthCallbackAddress(address: String): Boolean = safeUri(address)?.let(::localPort) != null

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
internal class BrowserOAuthLoopback {
    private class Attempt(val provider: String, val port: Int, val hash: ByteArray, val started: Long)
    // Not data classes: never stringify authorization query values.
    internal class Ticket internal constructor(val provider: String, val port: Int, val started: Long,
        private var rawTarget: String?) {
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
            return BrowserOAuthCallback(port, target)
        }
        internal fun live(now: Long) = rawTarget != null && fresh(started, now)
        internal fun remaining(now: Long) = (OAUTH_RECEIPT_MS - (now - started)).coerceIn(0L, OAUTH_RECEIPT_MS)
    }

    private var attempt: Attempt? = null
    private var pending: Ticket? = null

    /** Call only from the explicit browser navigation boundary. */
    fun arm(address: String, now: Long): Boolean {
        if (!explicitOAuthAuthorizationEndpoint(address)) return false
        // This is an explicitly offered new provider authorization, even
        // if its receipt is malformed. It cannot inherit an older state's
        // receiver authority. Ordinary same-provider observations never arm.
        clear()
        if (!knownOAuthAuthorizationEntry(address)) return false
        val uri = safeUri(address) ?: return false
        val info = fields(uri, setOf("redirect_uri", "response_type", "state", "code_challenge", "code_challenge_method")) ?: return false
        val redirect = info["redirect_uri"]?.let(::safeUri) ?: return false
        val port = localPort(redirect) ?: return false
        if (redirect.rawQuery != null || info["response_type"] != "code" ||
            info["code_challenge_method"] != "S256" || info["code_challenge"]?.matches(oauthChallengePattern) != true) return false
        val hash = info["state"]?.let(::hashState) ?: return false
        val provider = BrowserAddress.httpsOrigin(address) ?: return false
        attempt = Attempt(provider, port, hash, now)
        return true
    }

    fun canContinue(address: String, now: Long): Boolean {
        val entry = attempt ?: return false
        return fresh(entry.started, now) && BrowserAddress.httpsOrigin(address) == entry.provider
    }

    fun observeHttps(address: String, now: Long) {
        pending?.let { discard(it) }
        if (!canContinue(address, now)) clear()
    }

    fun intercept(address: String, providerOrigin: String?, redirect: Boolean, mainFrame: Boolean,
        method: String, now: Long): Ticket? {
        val entry = attempt ?: return null
        if (!fresh(entry.started, now)) { clear(); return null }
        if (!redirect || !mainFrame || method != "GET" || providerOrigin != entry.provider) return null
        val uri = safeUri(address) ?: return null
        if (localPort(uri) != entry.port) return null
        val info = fields(uri, setOf("state", "code", "error"), setOf("code", "error")) ?: return null
        val hash = info["state"]?.let(::hashState) ?: return null
        val matched = MessageDigest.isEqual(entry.hash, hash)
        hash.fill(0)
        if (!matched) return null
        val code = info["code"]
        val error = info["error"]
        if ((code == null) == (error == null) || (code ?: error).isNullOrBlank()) return null
        val rawQuery = uri.rawQuery ?: return null
        // Keep the exact ASCII query; reject raw Unicode rather than normalizing it.
        if (rawQuery.any { it.code !in 33..126 }) return null
        val target = "/?$rawQuery"
        clear()
        return Ticket(entry.provider, entry.port, entry.started, target).also { pending = it }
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
internal class BrowserOAuthCallback internal constructor(val port: Int, target: String) {
    private var target: String? = target
    @Synchronized internal fun takeRequestBytes(): ByteArray? {
        val path = target ?: return null
        target = null
        return ("GET $path HTTP/1.1\r\nHost: localhost:$port\r\nConnection: close\r\nAccept: text/plain\r\n\r\n").toByteArray(Charsets.US_ASCII)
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

/** One nonblocking connection with a shared monotonic deadline for connect,
 * write and read. No DNS, response rendering, redirects or retry. */
internal fun deliverOAuthLoopback(callback: BrowserOAuthCallback,
    cancel: BrowserOAuthCancellation = BrowserOAuthCancellation()): Boolean {
    val request = callback.takeRequestBytes() ?: return false
    val deadline = System.nanoTime() + 4_000_000_000L
    return try {
        Selector.open().use { selector ->
            SocketChannel.open().use { channel ->
                if (!cancel.bind(channel, selector)) return false
                try {
                    channel.configureBlocking(false)
                    val key = channel.register(selector, SelectionKey.OP_CONNECT)
                    val endpoint = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), callback.port)
                    if (!withinDeadline(deadline, cancel)) return false
                    if (!channel.connect(endpoint)) {
                        do {
                            if (!ready(selector, key, SelectionKey.OP_CONNECT, deadline, cancel)) return false
                        } while (!channel.finishConnect())
                    }
                    val outbound = ByteBuffer.wrap(request)
                    while (outbound.hasRemaining()) {
                        if (!withinDeadline(deadline, cancel)) return false
                        if (channel.write(outbound) == 0 &&
                            !ready(selector, key, SelectionKey.OP_WRITE, deadline, cancel)) return false
                    }
                    // Read only a capped status line. No response body is processed.
                    val inbound = ByteBuffer.allocate(128)
                    val line = StringBuilder(96)
                    while (withinDeadline(deadline, cancel) && line.length < 128) {
                        inbound.clear()
                        val count = channel.read(inbound)
                        if (count < 0) return false
                        if (count == 0) {
                            if (!ready(selector, key, SelectionKey.OP_READ, deadline, cancel)) return false
                            continue
                        }
                        inbound.flip()
                        while (inbound.hasRemaining() && line.length < 128) {
                            val b = inbound.get().toInt() and 0xff
                            if (b == 10) return withinDeadline(deadline, cancel) &&
                                Regex("HTTP/1\\.[01] 2[0-9]{2}(?: .*)?").matches(line.toString().trimEnd('\r'))
                            if (b !in 32..126 && b != 13) return false
                            line.append(b.toChar())
                        }
                    }
                    false
                } finally {
                    cancel.unbind(channel)
                }
            }
        }
    } catch (_: IOException) {
        false
    } catch (_: CancelledKeyException) {
        false
    } catch (_: SecurityException) {
        false
    } finally {
        request.fill(0)
    }
}

/** One outstanding user-confirmed callback, no idle polling or resident worker. */
internal object BrowserOAuthLoopbackWorker {
    private val busy = AtomicBoolean()
    private val worker by lazy { newIdleSerialWorker() }

    fun submit(callback: BrowserOAuthCallback,
        finished: (BrowserOAuthCancellation, Boolean) -> Unit): BrowserOAuthCancellation? {
        if (!busy.compareAndSet(false, true)) return null
        val cancellation = BrowserOAuthCancellation()
        return try {
            worker.execute {
                val ok = try { deliverOAuthLoopback(callback, cancellation) } finally { busy.set(false) }
                finished(cancellation, ok)
            }
            cancellation
        } catch (_: RejectedExecutionException) {
            busy.set(false)
            null
        }
    }
}
