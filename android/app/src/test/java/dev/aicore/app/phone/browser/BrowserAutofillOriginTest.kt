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
    @Test fun fullAddressRequiresStableDocumentAndExactSelectedCurrentSigner() {
        val pkg="app.itsmesamey.mypass";val service="dev.mypass.MyPassAutofillService";val digest="a".repeat(64)
        val provider=checkNotNull(trustedAutofillProvider(pkg,service,123,digest,digest))
        assertNull(trustedAutofillProvider("dev.mypass",service,123,digest,digest))
        assertNull(trustedAutofillProvider(pkg,service,123,digest,"b".repeat(64)))
        assertNull(trustedAutofillProvider(pkg,"Other",123,digest,digest))
        assertNull(trustedAutofillProvider("other.provider",service,123,digest,digest))
        val origin="https://login.example.com:8443"
        val raw="$origin/path?a=1#account"
        val before=BrowserAutofillDocument(origin,9,raw)
        assertEquals(raw,autofillDocumentAddress(before,before,provider,provider,origin))
        assertNull(autofillDocumentAddress(before,before.copy(url="$origin/other"),provider,provider,origin))
        assertNull(autofillDocumentAddress(before,before.copy(generation=10),provider,provider,origin))
        assertNull(autofillDocumentAddress(before,before,provider,provider.copy(uid=124),origin))
        assertNull(autofillDocumentAddress(before,before,null,provider,origin))
        for(candidate in listOf("$origin/path?code=secret&state=state","$origin/path#access_token=secret",
            "https://login.example.com:9443/path", "$origin/path?%61ccess_token=secret", "$origin/path?PASSWORD=synthetic",
            "$origin/path?%70asswd=synthetic", "$origin/path#password=synthetic")) {
            val rejected=before.copy(url=candidate)
            assertNull(autofillDocumentAddress(rejected,rejected,provider,provider,origin))
        }
        for (candidate in listOf("$origin/path?password_hint=ordinary", "$origin/path?redirect=a%26password%3Dordinary")) {
            val accepted = before.copy(url=candidate)
            assertEquals(candidate,autofillDocumentAddress(accepted,accepted,provider,provider,origin))
        }
    }

}
