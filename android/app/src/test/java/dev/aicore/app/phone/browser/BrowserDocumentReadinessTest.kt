package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserDocumentReadinessTest {
    private class Page(var address: String)

    private val original = "https://example.com/original"
    private val replacement = "https://example.com/replaced"
    private val state = BrowserDocumentReadiness<Any, Page>()

    @Test fun recoversReadinessWhenTheLoadedDocumentChangesItsHistoryAddress() {
        val navigation = Any()
        val page = Page(original)
        state.start(navigation)
        state.complete(navigation, newDocument = true, page, original)
        page.address = replacement

        assertNull(state.sameDocumentAddress(replacement, replacement, Page::address))
        state.load(page)
        assertEquals(replacement, state.sameDocumentAddress(replacement, replacement, Page::address))
        assertNull(state.sameDocumentAddress(replacement, original, Page::address))
        assertNull(state.sameDocumentAddress(original, original, Page::address))
    }

    @Test fun anotherNavigationOrPageCannotCompleteTheCurrentDocument() {
        val first = Any()
        val second = Any()
        val oldPage = Page(replacement)
        val newPage = Page(replacement)
        state.start(first)
        state.complete(first, newDocument = true, oldPage, original)

        state.start(second)
        state.load(oldPage)
        assertNull(state.sameDocumentAddress(replacement, replacement, Page::address))
        state.complete(second, newDocument = true, newPage, original)
        state.complete(first, newDocument = true, oldPage, original)
        state.load(oldPage)
        assertNull(state.sameDocumentAddress(replacement, replacement, Page::address))

        state.load(newPage)
        assertEquals(replacement, state.sameDocumentAddress(replacement, replacement, Page::address))
    }

    @Test fun abortRetainsTheDocumentButAnErrorCommitClearsIt() {
        val first = Any()
        val aborted = Any()
        val error = Any()
        val page = Page(replacement)
        state.start(first)
        state.complete(first, newDocument = true, page, original)
        state.expectNavigation()
        state.start(aborted)
        state.load(page)

        assertNull(state.sameDocumentAddress(replacement, replacement, Page::address))
        state.complete(aborted, newDocument = false, page = null, replacement)
        assertEquals(replacement, state.sameDocumentAddress(replacement, replacement, Page::address))

        state.start(error)
        state.complete(error, newDocument = true, page = null, replacement)
        assertNull(state.sameDocumentAddress(replacement, replacement, Page::address))
    }

    @Test fun explicitSameDocumentNavigationKeepsTheLoadedPage() {
        val first = Any()
        val history = Any()
        val page = Page(original)
        state.start(first)
        state.complete(first, newDocument = true, page, original)
        state.load(page)
        state.expectNavigation()
        state.start(history, sameDocument = true)
        page.address = replacement

        assertNull(state.sameDocumentAddress(replacement, replacement, Page::address))
        state.complete(history, newDocument = false, page = null, replacement)
        assertEquals(replacement, state.sameDocumentAddress(replacement, replacement, Page::address))
    }

    @Test fun rejectsAnUnrelatedSameOriginAddressAndACrossOriginAddress() {
        val navigation = Any()
        val page = Page(original)
        state.start(navigation)
        state.complete(navigation, newDocument = true, page, original)
        state.load(page)

        assertNull(state.sameDocumentAddress(replacement, replacement, Page::address))
        page.address = "https://other.example/replaced"
        assertNull(state.sameDocumentAddress(page.address, page.address, Page::address))
        state.clear()
        assertNull(state.sameDocumentAddress(replacement, replacement, Page::address))
    }
}
