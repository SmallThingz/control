package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserFilePickerTest {
    @Test fun normalizesAndDeduplicatesAcceptedTypes() {
        val types = browserUploadMimeTypes(listOf(" IMAGE/PNG, image/jpeg", ".PDF", "image/png", "text/*")) {
            mapOf("pdf" to "application/pdf")[it]
        }
        assertEquals(listOf("image/png", "image/jpeg", "application/pdf", "text/*"), types)
    }

    @Test fun ignoresInvalidAcceptTokensAndAllowsExplicitWildcard() {
        val types = browserUploadMimeTypes(listOf("image/png\r\ntext/plain, image, */pdf, .missing, text/html; charset=utf-8")) {
            null
        }
        assertTrue(types.isEmpty())
        assertEquals(listOf("*/*"), browserUploadMimeTypes(listOf("image/png, */*")) { null })
    }

    private class Picker(val web: Any, val url: String)

    @Test fun earlySameUrlNavigationCancelsBeforeTheActivityResultAndLegacyStart() {
        val web = Any()
        val original = Picker(web, "https://example.com/upload")
        val nextDocumentUrl = "https://example.com/upload"
        val delivered = mutableListOf<String?>()
        val pending = PendingBrowserFilePicker(Picker::web) { delivered += null }
        pending.current = original

        assertEquals(original.url, nextDocumentUrl)
        pending.onNavigationStarted(web, sameDocument = false)
        assertEquals(listOf<String?>(null), delivered)
        assertFalse(pending.isCurrent(original))
        // OnActivityResult can run before WebViewClient.onPageStarted.
        if (pending.isCurrent(original)) delivered += "content://fixture/stale"
        pending.cancel() // the legacy start hook
        assertEquals(listOf<String?>(null), delivered)
    }

    @Test fun historyNavigationAndOtherWebViewsDoNotCancelThePendingPicker() {
        val original = Picker(Any(), "https://example.com/upload")
        val delivered = mutableListOf<String?>()
        val pending = PendingBrowserFilePicker(Picker::web) { delivered += null }
        pending.current = original

        pending.onNavigationStarted(original.web, sameDocument = true)
        pending.onNavigationStarted(Any(), sameDocument = false)

        assertSame(original, pending.current)
        assertTrue(delivered.isEmpty())
    }
}
