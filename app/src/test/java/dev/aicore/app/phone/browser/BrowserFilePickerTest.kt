package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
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
}
