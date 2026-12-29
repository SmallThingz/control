package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserAutofillOriginTest {
    private val document = BrowserAutofillDocument("https://login.example.test:8443",17)
    private fun capture(raw: String?) = BrowserAutofillOriginCapture().apply { record(raw) }

    @Test fun exactFormOriginAndDocumentGeneration() {
        assertEquals(document.origin,capture("${document.origin}/").verified(document,document))
        assertNull(capture("https://login.example.test:9443/").verified(document,document))
        assertNull(capture("https://login.example.test/").verified(document,document))
        assertNull(capture("https://other.example.test:8443/").verified(document,document))
        assertNull(capture("http://login.example.test:8443/").verified(document,document))
        assertNull(capture(null).verified(document,document))
        assertNull(capture("${document.origin}/").verified(document,document.copy(generation=18)))
        assertNull(capture("${document.origin}/").verified(document,null))
        assertNull(capture("${document.origin}/").verified(null,document))
    }

    @Test fun missingOrRepeatedFormOriginCannotEnableHandoff() {
        assertNull(BrowserAutofillOriginCapture().verified(document,document))
        val repeated=capture("${document.origin}/")
        repeated.record("${document.origin}/")
        assertNull(repeated.verified(document,document))
        assertNull(capture("https://user@login.example.test:8443/").verified(document,document))
    }
    @Test fun transactionCancellationMatchesOwnedRendererRetirementOnly() {
        val owner = BrowserAutofillTransaction()
        var cancels = 0
        owner.retire(true) { cancels++ }
        assertEquals(0,cancels)
        owner.offer(); owner.offer()
        owner.retire(true) { cancels++ }
        owner.retire(true) { cancels++ }
        assertEquals(1,cancels)
        owner.offer()
        owner.retire(false) { cancels++ }
        owner.retire(true) { cancels++ }
        assertEquals(1,cancels)
        owner.offer(); owner.retire(true) { cancels++ }
        assertEquals(2,cancels)
    }
}
