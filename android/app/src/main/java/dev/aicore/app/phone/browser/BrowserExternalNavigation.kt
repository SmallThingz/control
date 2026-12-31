package dev.aicore.app.phone.browser

import java.net.URI

internal data class BrowserExternalTarget(val action: String, val address: String, val packageName: String?) {
    val label: String get() = packageName ?: URI(address).scheme
}

private val externalScheme = Regex("[a-zA-Z][a-zA-Z0-9+.-]*")
private val qualifiedName = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")
private val blockedExternalSchemes = setOf(
    "about", "android-app", "android.resource", "blob", "chrome", "chrome-extension", "content",
    "data", "file", "http", "intent", "jar", "javascript", "resource", "view-source",
)

internal const val BROWSER_EXTERNAL_VIEW_ACTION = "android.intent.action.VIEW"

internal data class BrowserExternalLink(val target: BrowserExternalTarget?, val fallback: String?)

internal fun browserExternalTarget(action: String, address: String?, packageName: String?): BrowserExternalTarget? {
    if (address == null || address.length > 16384 || address.any(Char::isISOControl)) return null
    if (action != BROWSER_EXTERNAL_VIEW_ACTION &&
        (action.length > 255 || !qualifiedName.matches(action) || action.startsWith("android.", ignoreCase = true))) return null
    if (packageName != null && (packageName.length > 255 || !qualifiedName.matches(packageName))) return null
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    val scheme = uri.scheme?.takeIf { it.length <= 64 && externalScheme.matches(it) }?.lowercase() ?: return null
    if (scheme in blockedExternalSchemes) return null
    if (scheme == "https" && (packageName == null || BrowserAddress.navigationUri(address) == null)) return null
    // Custom web schemes may be opaque (mailto, tel) or hierarchical. Don't hand off userinfo.
    if (uri.rawUserInfo != null || uri.rawSchemeSpecificPart.isNullOrBlank()) return null
    return BrowserExternalTarget(action, uri.toASCIIString(), packageName)
}

internal fun playStoreTarget(address: String): BrowserExternalTarget? {
    val uri = BrowserAddress.navigationUri(address) ?: return null
    if (!uri.host.equals("play.google.com", ignoreCase = true) || (uri.port != -1 && uri.port != 443) ||
        !uri.rawPath.startsWith("/store/")) return null
    return browserExternalTarget(BROWSER_EXTERNAL_VIEW_ACTION, address, "com.android.vending")
}

internal fun playStoreFallback(address: String?): String? {
    if (address == null || !address.startsWith("market://", ignoreCase = true)) return null
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    if (!uri.rawAuthority.equals("details", ignoreCase = true) || uri.rawPath.isNotEmpty()) return null
    val query = uri.rawQuery?.takeIf { it.isNotBlank() } ?: return null
    return browserExternalFallback("https://play.google.com/store/apps/details?$query")
}

internal fun browserExternalFallback(address: String?): String? =
    address?.takeIf { it.length <= 16384 }?.let(BrowserAddress::navigationUri)?.toASCIIString()

/** UI-thread state for one tab. Redirects inherit only the exact uncommitted, user-opened HTTPS navigation. */
internal class BrowserExternalNavigation {
    private data class Start(val identity: Any, val address: String, val time: Long)
    private data class Link(val source: String, val address: String, val time: Long, val start: Start?)
    private var start: Start? = null
    private var completionOwner: Any? = null
    private var link: Link? = null
    private var interceptedAddress: String? = null
    /** In-memory, already admitted source/link only; never dispatch without a focused choice. */
    internal class Prompt internal constructor(val source: String, val generation: Long,
        val started: Long, private var link: BrowserExternalLink?) {
        internal var offered = false
            private set
        internal fun offer(): Boolean {
            if (offered) return false
            offered = true
            return true
        }
        internal fun contents(): BrowserExternalLink? = link
        internal fun retire() { link = null }
        internal fun remaining(now: Long) = (10_000L - (now - started)).coerceIn(0L, 10_000L)
    }
    private var prompt: Prompt? = null
    var generation = 0L
        private set

    fun start(identity: Any, address: String, pageInitiated: Boolean, now: Long) {
        completionOwner = identity
        if (address == interceptedAddress && pageInitiated) {
            interceptedAddress = null
            return
        }
        generation++
        cancelPrompt()
        interceptedAddress = null
        val observed = Start(identity, address, now).takeIf { pageInitiated }
        start = observed
        link = link?.takeIf { it.start == null && it.address == address && fresh(it.time, now) }
            ?.let { pending -> observed?.let { pending.copy(start = it) } }
    }

    fun userLink(source: String, address: String, now: Long) {
        generation++
        cancelPrompt()
        interceptedAddress = null
        val observed = start?.takeIf { it.address == address && fresh(it.time, now) }
        link = Link(source, address, now, observed)
    }

    fun intercept(address: String, directSource: String?, redirect: Boolean, now: Long): String? {
        val pending = link
        link = null
        start = null
        val source = if (redirect) {
            pending?.takeIf { it.start != null && fresh(it.time, now) }?.source
        } else directSource
        generation++
        cancelPrompt()
        interceptedAddress = address.takeIf { source != null }
        return source
    }

    fun complete(identity: Any, committed: Boolean) {
        if (completionOwner != identity) return
        completionOwner = null
        if (committed) clear()
        else {
            if (link?.start?.identity == identity) link = null
            if (start?.identity == identity) start = null
        }
    }

    fun clear() {
        completionOwner = null
        generation++
        start = null
        link = null
        interceptedAddress = null
        cancelPrompt()
    }

    /** Only the caller's existing exact gesture/redirect admission may call this. */
    fun stagePrompt(source: String, link: BrowserExternalLink, now: Long): Prompt {
        cancelPrompt()
        return Prompt(source, generation, now, link).also { prompt = it }
    }

    fun ownsPrompt(ticket: Prompt, currentSource: () -> String?, ownerVisible: Boolean, now: Long): Boolean {
        if (prompt !== ticket) return false
        if (ticket.generation != generation || ticket.contents() == null || !fresh(ticket.started, now) ||
            !ownerVisible || currentSource() != ticket.source) {
            discardPrompt(ticket)
            return false
        }
        return true
    }

    /** Arbitration only: do not offer, consume, or grant a second prompt. */
    fun hasCurrentPrompt(currentSource: () -> String?, ownerVisible: Boolean, now: Long): Boolean =
        prompt?.let { ownsPrompt(it, currentSource, ownerVisible, now) } == true

    /** Retain only the transient window-focus gap; real hiding/route/modal change retires. */
    fun nextPrompt(expected: Prompt?, currentSource: () -> String?, ownerVisible: Boolean,
        focused: Boolean, chromeAvailable: Boolean, now: Long): Prompt? {
        val ticket = prompt ?: return null
        if (expected != null && expected !== ticket) return null
        if (!ownsPrompt(ticket, currentSource, ownerVisible, now)) return null
        if (ticket.offered) return null
        if (!chromeAvailable) { discardPrompt(ticket); return null }
        if (!focused || !ticket.offer()) return null
        return ticket
    }

    fun confirmPrompt(ticket: Prompt, currentSource: () -> String?, ownerVisible: Boolean,
        focused: Boolean, now: Long): BrowserExternalLink? {
        if (!ownsPrompt(ticket, currentSource, ownerVisible, now) || !ticket.offered || !focused) return null
        val result = ticket.contents()
        discardPrompt(ticket)
        return result
    }

    fun discardPrompt(ticket: Prompt) {
        ticket.retire()
        if (prompt === ticket) prompt = null
    }

    private fun cancelPrompt() { prompt?.let(::discardPrompt) }

    private fun fresh(started: Long, now: Long) = now - started in 0..10_000
}
