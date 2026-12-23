package dev.aicore.app.phone.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDownloadConfirmationDocumentTest {
    @Test
    fun confirmationAfterFullscreenExitRequiresTheSameTabPageAndNavigation() {
        data class Owner(val id: Int)
        val url = "https://example.test/player"
        val document = BrowserDownloadConfirmationDocument(Owner(1), Owner(2), url, url, 7L, 3L)

        assertTrue(document.matches(document.copy()))
        assertFalse(document.matches(document.copy(tab = Owner(1))))
        assertFalse(document.matches(document.copy(page = Owner(2))))
        assertFalse(document.matches(document.copy(url = "$url#changed")))
        assertFalse(document.matches(document.copy(address = "$url?changed")))
        assertFalse(document.matches(document.copy(operation = 8L)))
        assertFalse(document.matches(document.copy(generation = 4L)))
    }

    @Test
    fun navigationReportedByTheFullscreenExitCallbackInvalidatesTheConfirmation() {
        val tab = Any()
        val page = Any()
        val address = "https://example.test/player"
        val original = BrowserDownloadConfirmationDocument(tab, page, address, address, 5L, 2L)
        val sameDocument = original.copy(
            generation = browserDownloadGenerationAfterNavigationStart(original.generation, sameDocument = true),
        )
        assertTrue(original.matches(sameDocument))

        var visible = original
        val session = BrowserFullscreenSession<Any> {}
        assertTrue(session.show(page, admitted = true) {
            visible = visible.copy(
                generation = browserDownloadGenerationAfterNavigationStart(visible.generation, sameDocument = false),
            )
        })

        assertTrue(session.dismiss(page))
        assertTrue(original.matches(visible.copy(generation = original.generation)))
        assertFalse(original.matches(visible))
    }
}
