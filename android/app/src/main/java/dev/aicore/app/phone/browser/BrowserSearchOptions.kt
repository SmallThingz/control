package dev.aicore.app.phone.browser

import android.content.Context
import dev.aicore.app.R
import smallthingz.ui.common.DropdownContent

internal fun Context.searchOptions(selected: BrowserSearchEngine) =
    DropdownContent(getString(R.string.browser_search_engine), selected, BrowserSearchEngine.entries) {
        getString(when (it) {
            BrowserSearchEngine.BRAVE -> R.string.browser_search_brave
            BrowserSearchEngine.DUCKDUCKGO -> R.string.browser_search_duckduckgo
            BrowserSearchEngine.GOOGLE -> R.string.browser_search_google
            BrowserSearchEngine.BING -> R.string.browser_search_bing
            BrowserSearchEngine.STARTPAGE -> R.string.browser_search_startpage
            BrowserSearchEngine.ECOSIA -> R.string.browser_search_ecosia
            BrowserSearchEngine.MOJEEK -> R.string.browser_search_mojeek
        })
    }
