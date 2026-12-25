package dev.aicore.app.phone.browser

internal data class BrowserSuggestion(val text: String, val visit: BrowserHistory.Entry? = null)

/** Visits arrive newest first. Never reconstruct queries from URLs or persist what the user types. */
internal fun browserSuggestions(
    input: String, visits: List<BrowserHistory.Entry>, engine: BrowserSearchEngine,
): List<BrowserSuggestion> {
    val query = input.trim()
    val destination = BrowserAddress.fromOmnibox(query, engine) ?: return emptyList()
    fun isSearch(text: String, url: String?) = url?.startsWith(engine.queryPrefix) == true &&
        url != BrowserAddress.fromInput(text)
    val search = isSearch(query, destination)
    val matches = visits.mapNotNull { entry ->
        val address = entry.url.substringAfter("://")
        val rank = when {
            address.startsWith(query, true) || address.removePrefix("www.").startsWith(query, true) ||
                (query.contains("://") && entry.url.startsWith(query, true)) -> 0
            entry.title.startsWith(query, true) -> 1
            address.contains(query, true) || entry.title.contains(query, true) -> 2
            else -> return@mapNotNull null
        }
        rank to entry
    }.sortedBy { it.first }.map { it.second }

    return buildList {
        if (search) add(BrowserSuggestion(query))
        matches.take(3).forEach { add(BrowserSuggestion(it.url, it)) }
        // A title can be untrusted address-like text. Only suggest phrases the editor will search.
        if (search) {
            val phrase = matches.asSequence().map { it.title.substringBefore(" | ").substringBefore(" - ").trim() }
                .firstOrNull { it.length > query.length && it.startsWith(query, true) &&
                    isSearch(it, BrowserAddress.fromOmnibox(it, engine)) }
            if (phrase != null) add(1, BrowserSuggestion(phrase))
        }
    }
}

/** Keep the highest-ranked result adjacent to the editor on either edge. */
internal fun List<BrowserSuggestion>.inDisplayOrder(atBottom: Boolean): List<BrowserSuggestion> =
    if (atBottom) asReversed() else this
