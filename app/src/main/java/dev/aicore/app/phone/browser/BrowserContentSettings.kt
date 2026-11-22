package dev.aicore.app.phone.browser

internal data class BrowserContentSettings(
    val disableThirdPartyCookies: Boolean = true,
    val javaScript: Boolean = true,
    val blockPopups: Boolean = true,
    val blockAds: Boolean = true,
    val allowCookies: Boolean = true,
    val searchEngine: BrowserSearchEngine = BrowserSearchEngine.DUCKDUCKGO,
) {
    val acceptThirdPartyCookies: Boolean get() = !disableThirdPartyCookies
    val allowAutomaticWindows: Boolean get() = javaScript && !blockPopups

    fun allowsPageWindow(
        userGesture: Boolean,
        openerIsAutomaticPopup: Boolean = false,
        hasLiveAutomaticChild: Boolean = false,
    ): Boolean = userGesture || allowAutomaticWindows && !openerIsAutomaticPopup && !hasLiveAutomaticChild

    fun write(putBoolean: (String, Boolean) -> Unit, putString: (String, String) -> Unit) {
        putBoolean(THIRD_PARTY_COOKIES, disableThirdPartyCookies)
        putBoolean(JAVASCRIPT, javaScript)
        putBoolean(POPUPS, blockPopups)
        putBoolean(ADS, blockAds)
        putBoolean(COOKIES, allowCookies)
        putString(SEARCH_ENGINE, searchEngine.name)
    }

    companion object {
        private const val THIRD_PARTY_COOKIES = "disable_third_party_cookies"
        private const val JAVASCRIPT = "javascript"
        private const val POPUPS = "block_popups"
        private const val ADS = "block_ads"
        private const val COOKIES = "cookies_allowed"
        private const val SEARCH_ENGINE = "search_engine"

        fun read(getBoolean: (String, Boolean) -> Boolean, getString: (String) -> String?): BrowserContentSettings {
            val storedSearchEngine = getString(SEARCH_ENGINE)
            return BrowserContentSettings(
                disableThirdPartyCookies = getBoolean(THIRD_PARTY_COOKIES, true),
                javaScript = getBoolean(JAVASCRIPT, true),
                blockPopups = getBoolean(POPUPS, true),
                blockAds = getBoolean(ADS, true),
                allowCookies = getBoolean(COOKIES, true),
                searchEngine = BrowserSearchEngine.entries.firstOrNull { it.name == storedSearchEngine }
                    ?: BrowserSearchEngine.DUCKDUCKGO,
            )
        }
    }
}

internal class BrowserContentDraft(saved: BrowserContentSettings) {
    var saved = saved
        private set
    var pending = saved
    val isDirty get() = pending != saved

    fun applied() {
        saved = pending
    }

    fun discard() {
        pending = saved
    }
}
