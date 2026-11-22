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

internal fun browserExternalFallback(address: String?): String? =
    address?.takeIf { it.length <= 16384 }?.let(BrowserAddress::navigationUri)?.toASCIIString()

/** UI-thread state for one tab. Redirects inherit only the exact uncommitted, user-opened HTTPS navigation. */
internal class BrowserExternalNavigation {
    private data class Start(val identity: Any, val address: String, val time: Long)
    private data class Link(val source: String, val address: String, val time: Long, val start: Start?)
    private var start: Start? = null
    private var link: Link? = null
    private var interceptedAddress: String? = null
    var generation = 0L
        private set

    fun start(identity: Any, address: String, pageInitiated: Boolean, now: Long) {
        if (address == interceptedAddress && pageInitiated) {
            interceptedAddress = null
            return
        }
        generation++
        interceptedAddress = null
        val observed = Start(identity, address, now).takeIf { pageInitiated }
        start = observed
        link = link?.takeIf { it.start == null && it.address == address && fresh(it.time, now) }
            ?.let { pending -> observed?.let { pending.copy(start = it) } }
    }

    fun userLink(source: String, address: String, now: Long) {
        generation++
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
        interceptedAddress = address.takeIf { source != null }
        return source
    }

    fun complete(identity: Any, committed: Boolean) {
        if (committed) clear()
        else {
            if (link?.start?.identity == identity) link = null
            if (start?.identity == identity) start = null
        }
    }

    fun clear() {
        generation++
        start = null
        link = null
        interceptedAddress = null
    }

    private fun fresh(started: Long, now: Long) = now - started in 0..10_000
}
