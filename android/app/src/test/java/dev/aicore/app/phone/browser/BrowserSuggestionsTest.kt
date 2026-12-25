package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSuggestionsTest {
    private val visits = listOf(
        BrowserHistory.Entry("https://news.example/story", "About Kotlin"),
        BrowserHistory.Entry("https://docs.example/one", "Kotlin coroutines | Guide"),
        BrowserHistory.Entry("https://www.kotlin.example/Guide", "Reference"),
        BrowserHistory.Entry("https://kotlin.example/second", "Reference"),
    )

    private fun suggest(text: String) = browserSuggestions(text, visits, BrowserSearchEngine.GOOGLE)

    @Test fun bestMatchStaysNextToTheEditor() {
        val ranked = suggest("kotlin")
        assertEquals("kotlin", ranked.inDisplayOrder(true).last().text)
        assertEquals(ranked.reversed(), ranked.inDisplayOrder(true))
        assertEquals(ranked, ranked.inDisplayOrder(false))
        assertTrue(suggest(" ").inDisplayOrder(true).isEmpty())
    }

    @Test fun hostPrefixesWinAndTiesStayRecent() {
        assertEquals(listOf(visits[2], visits[3], visits[1]), suggest("KoTl").mapNotNull { it.visit })
        assertEquals(listOf(BrowserSuggestion(visits[2].url, visits[2])), suggest("kotlin.example/g"))
        assertEquals(listOf(BrowserSuggestion(visits[2].url, visits[2])), suggest("https://www.kotlin.ex"))
    }

    @Test fun typedSearchAndLocalPhraseStayDistinctFromVisits() {
        assertEquals(listOf("kotlin", "Kotlin coroutines"), suggest(" kotlin ").filter { it.visit == null }.map { it.text })
        assertEquals(listOf(BrowserSuggestion("unknown")), suggest("unknown"))
        assertEquals(listOf(BrowserSuggestion("Kotlin coroutines")),
            suggest("Kotlin coroutines").filter { it.visit == null })
    }

    @Test fun neverPromoteTitleToNavigationOrOfferInvalidInput() {
        val visit = BrowserHistory.Entry("https://trusted.example/", "deceptive.example")
        assertEquals(listOf(BrowserSuggestion("decep"), BrowserSuggestion(visit.url, visit)),
            browserSuggestions("decep", listOf(visit), BrowserSearchEngine.BRAVE))
        assertTrue(suggest("https://www.google.com/search?q=private").isEmpty())
        assertTrue(suggest(" ").isEmpty())
        assertTrue(suggest("javascript:alert(1)").isEmpty())
    }
}
