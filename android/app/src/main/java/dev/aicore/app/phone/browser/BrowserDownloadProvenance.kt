package dev.aicore.app.phone.browser

/** Binds the method-less download callback to an explicitly initiated, observed GET. */
internal class BrowserDownloadProvenance {
    data class Get(val cookieOrigin: String?)

    private data class Navigation(val owner: Any, val url: String, val cookieOrigin: String?, var observedGet: Boolean = false)

    private var pending: Navigation? = null

    @Synchronized
    fun authorize(owner: Any, url: String, cookieOrigin: String?) {
        pending = if (BrowserAddress.navigationUri(url) != null) Navigation(owner, url, cookieOrigin) else null
    }

    /** Called off the UI thread by WebView for main-frame resource requests only. */
    @Synchronized
    fun observe(owner: Any, url: String, method: String, userGesture: Boolean = false) {
        // Some providers skip shouldOverrideUrlLoading for direct attachment taps.
        // The main-frame resource callback still proves the method and user gesture.
        // Without an independently verified initiator, never replay cookies.
        if (pending == null && userGesture && method == "GET" && BrowserAddress.navigationUri(url) != null) {
            pending = Navigation(owner, url, null, observedGet = true)
            return
        }
        val navigation = pending ?: return
        if (navigation.owner !== owner) return
        if (method != "GET" || !sameBrowserDownloadUrl(navigation.url, url) || navigation.observedGet) {
            pending = null
        } else {
            navigation.observedGet = true
        }
    }

    // WebView only intercepts the first resource request in a redirect chain.
    @Synchronized
    fun redirect(owner: Any, url: String, method: String) {
        val previous = pending ?: return
        if (previous.owner !== owner) return
        pending = if (previous.observedGet && method == "GET" && BrowserAddress.navigationUri(url) != null) {
            val cookies = previous.cookieOrigin?.takeIf { it == BrowserAddress.httpsOrigin(url) }
            Navigation(owner, url, cookies, observedGet = true)
        } else null
    }

    @Synchronized
    fun take(owner: Any, url: String?): Get? {
        val navigation = pending ?: return null
        if (navigation.owner !== owner) return null
        pending = null
        return if (navigation.observedGet && sameBrowserDownloadUrl(navigation.url, url)) Get(navigation.cookieOrigin)
            else null
    }

    @Synchronized
    fun clear() {
        pending = null
    }
}

internal fun sameBrowserDownloadUrl(expected: String, received: String?): Boolean {
    if (received == null || BrowserAddress.httpsOrigin(expected) != BrowserAddress.httpsOrigin(received)) return false
    val expectedUri = BrowserAddress.navigationUri(expected) ?: return false
    val receivedUri = BrowserAddress.navigationUri(received) ?: return false
    return expectedUri.rawPath.ifEmpty { "/" } == receivedUri.rawPath.ifEmpty { "/" } &&
        expectedUri.rawQuery == receivedUri.rawQuery
}

internal fun browserDownloadGenerationAfterNavigationStart(generation: Long, sameDocument: Boolean): Long =
    if (sameDocument) generation else generation + 1

internal data class BrowserDownloadConfirmationDocument(
    val tab: Any,
    val page: Any?,
    val url: String?,
    val address: String?,
    val operation: Long,
    val generation: Long,
) {
    fun matches(current: BrowserDownloadConfirmationDocument): Boolean =
        tab === current.tab && page === current.page && url == current.url && address == current.address &&
            operation == current.operation && generation == current.generation
}

internal data class BrowserDocumentBeforeDownload(val url: String?, val title: String?) {
    fun stillDisplayed(currentUrl: String?, historyUrl: String?, hasCertificate: Boolean): Boolean =
        if (url == null) historyUrl == null else url == currentUrl && url == historyUrl && hasCertificate
}
