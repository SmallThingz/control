package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserExternalNavigationTest {
    private val origin = "https://www.google.com"
    private val link = "https://search.app.goo.gl/?ofl=https://lens.google"
    private val intent = "intent://search.app.goo.gl/#Intent;scheme=https;end"

    @Test fun admitsSingleRedirectInEitherStartCallbackOrder() {
        for (startFirst in listOf(false, true)) {
            val state = BrowserExternalNavigation()
            if (startFirst) state.start(Any(), link, pageInitiated = true, 10)
            state.userLink(origin, link, 11)
            if (!startFirst) state.start(Any(), link, pageInitiated = true, 12)
            assertEquals(origin, state.intercept(intent, null, redirect = true, 13))
            assertNull(state.intercept(intent, null, redirect = true, 14))
        }
    }

    @Test fun redirectCannotBorrowDirectGestureWithoutTrustedLink() {
        val state = BrowserExternalNavigation()
        state.start(Any(), link, pageInitiated = false, 10)
        assertNull(state.intercept(intent, origin, redirect = true, 11))
        assertEquals(origin, state.intercept(intent, origin, redirect = false, 12))
    }

    @Test fun unfinishedUnrelatedReplacedCommittedAndExpiredNavigationsAreRejected() {
        val navigation = Any()
        val competing = Any()
        val clearCases = listOf<(BrowserExternalNavigation) -> Unit>(
            { it.start(competing, link, pageInitiated = true, 30) },
            { it.start(competing, "https://other.example", pageInitiated = true, 30) },
            { it.start(competing, link, pageInitiated = false, 30) },
            { it.complete(navigation, committed = true) },
            { it.complete(navigation, committed = false) },
            { it.clear() },
        )
        for (clear in clearCases) {
            val state = BrowserExternalNavigation()
            state.userLink(origin, link, 10)
            state.start(navigation, link, pageInitiated = true, 11)
            clear(state)
            assertNull(state.intercept(intent, null, redirect = true, 40))
        }
        val state = BrowserExternalNavigation()
        state.userLink(origin, link, 10)
        assertNull(state.intercept(intent, null, redirect = true, 11))
        state.userLink(origin, link, 10)
        state.start(navigation, link, pageInitiated = true, 12)
        assertNull(state.intercept(intent, null, redirect = true, 10_011))
    }

    @Test fun confirmationGenerationCannotSurviveAnotherNavigation() {
        val state = BrowserExternalNavigation()
        assertEquals(origin, state.intercept(intent, origin, redirect = false, 10))
        val captured = state.generation
        state.start(Any(), intent, pageInitiated = true, 11)
        assertEquals(captured, state.generation)
        state.start(Any(), "https://other.example", pageInitiated = true, 12)
        assertTrue(state.generation > captured)
    }

    @Test fun validatesLensCustomActionAndDeniesUnsafeSchemesAndActions() {
        val action = "com.google.firebase.dynamiclinks.VIEW_DYNAMIC_LINK"
        assertEquals(
            BrowserExternalTarget(action, link, "com.google.android.gms"),
            browserExternalTarget(action, link, "com.google.android.gms"),
        )
        assertNotNull(browserExternalTarget(BROWSER_EXTERNAL_VIEW_ACTION, "mailto:qa@example.test", null))
        assertNull(browserExternalTarget(BROWSER_EXTERNAL_VIEW_ACTION, link, null))
        assertNull(browserExternalTarget("android.intent.action.CALL", "tel:123", "example.app"))
        assertNull(browserExternalTarget(action, "https://user@example.test/", "example.app"))
        assertNull(browserExternalTarget(action, link, "invalid/package"))
        for (url in listOf("file:///tmp/x", "content://provider/x", "javascript:alert(1)", "data:text/html,test",
            "blob:https://example.test/x", "http://example.test/", "intent://test", "about:blank", "app://user@example.test")) {
            assertNull(browserExternalTarget(BROWSER_EXTERNAL_VIEW_ACTION, url, "example.app"))
        }
    }

    @Test fun fallbackRequiresCleanHttps() {
        assertEquals("https://lens.google", browserExternalFallback("https://lens.google"))
        for (url in listOf("http://lens.google", "file:///tmp/x", "https://user@lens.google", "//lens.google")) {
            assertNull(browserExternalFallback(url))
        }
    }
}
