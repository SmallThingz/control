package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class CatalogAddStateTest {
    @Test fun resizeAndRepeatedSubmitKeepOneRequestAndRestoreFailure() {
        val requests = mutableListOf<String>()
        val completions = mutableListOf<(String?) -> Unit>()
        val state = CatalogAddState { url, done ->
            requests += url
            completions += done
        }
        val url = " https://example.test/catalog.json "
        state.open()
        state.edit(url)
        state.retainSelection(url, 9, 21)
        state.submit()
        assertFalse(state.cancel())
        state.onChanged = { fail("Detached Settings received a request callback") }
        state.onChanged = null
        state.open()
        val restoredOutcomes = mutableListOf<Boolean>()
        state.onChanged = { saved -> restoredOutcomes += saved }
        assertTrue(state.pending)
        assertEquals(url, state.draft)
        assertEquals(9, state.selectionStart)
        assertEquals(21, state.selectionEnd)
        state.edit("different")
        state.retainSelection(url, 12, 12)
        state.submit()
        assertEquals(listOf(url.trim()), requests)

        completions.single().invoke("Invalid catalog JSON.")
        assertFalse(state.pending)
        assertEquals(url, state.draft)
        assertEquals("Invalid catalog JSON.", state.error)
        assertEquals(12, state.selectionStart)
        assertEquals(12, state.selectionEnd)
        assertEquals(listOf(false), restoredOutcomes)
        assertEquals(1, requests.size)

        state.submit()
        assertEquals(2, requests.size)
        completions.last().invoke(null)
        assertNull(state.draft)
        assertNull(state.error)
        assertFalse(state.pending)
        assertEquals(0, state.selectionStart)
        assertEquals(0, state.selectionEnd)
        state.retainSelection(url, 9, 21)
        assertEquals(0, state.selectionStart)
        assertEquals(0, state.selectionEnd)
    }

    @Test fun selectionOnlyChangeSurvivesRecreationWithoutPublishingChange() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        val url = "https://example.test/catalog.json"
        state.open()
        state.edit(url)
        state.onChanged = { fail("Selection retention must not notify a detached UI") }

        state.retainSelection(url, 8, 20)
        state.open()
        state.edit(url)

        assertEquals(url, state.draft)
        assertEquals(8, state.selectionStart)
        assertEquals(20, state.selectionEnd)
    }

    @Test fun caretAndBackwardRangeKeepTheirDirectionAndClampToDraft() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        state.open()
        state.edit("catalog")
        assertEquals(7, state.selectionStart)
        assertEquals(7, state.selectionEnd)

        state.retainSelection("catalog", 3, 3)
        state.open()
        assertEquals(3, state.selectionStart)
        assertEquals(3, state.selectionEnd)

        state.retainSelection("catalog", 99, 2)
        state.open()
        assertEquals(7, state.selectionStart)
        assertEquals(2, state.selectionEnd)
    }

    @Test fun staleOrUnavailableEditorSelectionDoesNotReplaceRetainedRange() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        state.open()
        state.edit("catalog")
        state.retainSelection("catalog", 2, 5)

        state.retainSelection("previous draft", 0, 1)
        state.retainSelection("catalog", -1, 3)
        state.retainSelection("catalog", 3, -1)

        assertEquals(2, state.selectionStart)
        assertEquals(5, state.selectionEnd)
    }

    @Test fun cancelAndReopenDoNotReuseThePreviousDraftSelection() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        state.open()
        state.edit("catalog")
        state.retainSelection("catalog", 2, 5)
        assertTrue(state.cancel())
        state.retainSelection("catalog", 1, 3)
        assertNull(state.draft)

        state.open()
        assertEquals("", state.draft)
        assertEquals(0, state.selectionStart)
        assertEquals(0, state.selectionEnd)
    }

    @Test fun emptyAndCancelledDraftNeverDispatch() {
        val state = CatalogAddState { _, _ -> fail("Unexpected catalog request") }
        state.open()
        state.submit()
        assertNotNull(state.error)
        state.edit("https://example.test/catalog.json")
        assertNull(state.error)
        assertTrue(state.cancel())
        assertNull(state.error)
        state.submit()
        assertNull(state.draft)
    }
}
