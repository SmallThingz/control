package dev.aicore.app.phone.browser

/** Keeps the optional WebView navigation and document identities for load recovery. */
internal class BrowserDocumentReadiness<N : Any, P : Any> {
    private var expectingNavigation = false
    private var navigation: N? = null
    private var page: P? = null
    private var committedOrigin: String? = null
    private var originalAddress: String? = null
    private var loaded = false

    fun expectNavigation() {
        navigation = null
        expectingNavigation = true
    }

    fun start(navigation: N, sameDocument: Boolean = false) {
        if (sameDocument && !expectingNavigation) return
        expectingNavigation = false
        this.navigation = navigation
    }

    fun complete(navigation: N, newDocument: Boolean, page: P?, address: String): Boolean {
        if (navigation != this.navigation) return false
        this.navigation = null
        if (newDocument) {
            this.page = page
            committedOrigin = BrowserAddress.httpsOrigin(address)
            originalAddress = address
            loaded = false
        }
        return true
    }

    fun load(page: P) {
        if (page == this.page) loaded = true
    }

    /** A currently committed renderer Page, not a provisional URL or an
     * address draft. Same-document history may retain the exact origin. */
    fun committedDocumentOrigin(currentAddress: String?, acceptedAddress: String?, pageAddress: (P) -> String): String? {
        val owner = page ?: return null
        val current = currentAddress ?: return null
        val origin = committedOrigin ?: return null
        return origin.takeIf {
            !expectingNavigation && navigation == null && current == acceptedAddress &&
                current == pageAddress(owner) && BrowserAddress.httpsOrigin(current) == origin
        }
    }

    fun sameDocumentAddress(currentAddress: String?, acceptedAddress: String?, pageAddress: (P) -> String): String? {
        val owner = page ?: return null
        val current = currentAddress ?: return null
        val origin = committedOrigin ?: return null
        // The provider's Page retains its identity through a History API update.
        return current.takeIf {
            loaded && !expectingNavigation && navigation == null && current != originalAddress &&
                current == acceptedAddress && current == pageAddress(owner) && BrowserAddress.httpsOrigin(current) == origin
        }
    }

    fun clear() {
        expectingNavigation = false
        navigation = null
        page = null
        committedOrigin = null
        originalAddress = null
        loaded = false
    }
}
