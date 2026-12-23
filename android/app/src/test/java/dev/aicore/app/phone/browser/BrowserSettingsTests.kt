package dev.aicore.app.phone.browser

import dev.aicore.app.phone.UiActionObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserActionDispatchTest {
    @Test fun stopBeforePageCallbackPreventsTheBrowserEffect() {
        var admitted = true
        lateinit var reply: (String?) -> Unit
        var effects = 0
        var rejected = 0
        dispatchAdmittedBrowserAction<String>(
            admitted = { admitted },
            read = { reply = it },
            valid = { it == "same document" },
            unavailable = { rejected++ },
        ) { effects++ }
        admitted = false
        reply("same document")
        admitted = true
        reply("same document")
        assertEquals(0, effects)
        assertEquals(1, rejected)
    }

    @Test fun anAdmittedStablePageDispatchesOnceWithoutAnotherApproval() {
        lateinit var reply: (String?) -> Unit
        var effects = 0
        var reads = 0
        dispatchAdmittedBrowserAction<String>(
            admitted = { true },
            read = { reads++; reply = it },
            valid = { it == "same document" },
            unavailable = { error("The existing session authorizes this action") },
        ) { effects++ }
        reply("same document")
        reply("same document")
        assertEquals(1, reads)
        assertEquals(1, effects)
    }

    @Test fun preflightCallbackAfterDeadlineCannotDispatchBeforeTimeoutHandler() {
        var now = 19L
        val admitted = browserActionAdmission(deadline = 20L, elapsedRealtime = { now }) { true }
        val observation = UiActionObservation(20L, { now }, cancelled = "cancelled", unknown = "unknown")
        lateinit var reply: (String?) -> Unit
        val receipts = mutableListOf<UiActionObservation.Result<String>>()
        dispatchAdmittedBrowserAction<String>(
            admitted = admitted,
            read = { reply = it },
            valid = { it == "same document" },
            unavailable = { observation.finish("unavailable")?.let(receipts::add) },
        ) { error("An expired request must not dispatch") }
        now = 20L
        reply("same document")
        observation.finish("cancelled", timedOut = true)?.let(receipts::add)
        assertEquals(listOf(UiActionObservation.Result("cancelled", expired = true)), receipts)
    }

    @Test fun lateRendererCompletionAndTimeoutProduceOneUnknownInEitherOrder() {
        for (rendererReplyFirst in listOf(true, false)) {
            var now = 19L
            val observation = UiActionObservation(20L, { now }, cancelled = "cancelled", unknown = "unknown")
            val receipts = mutableListOf<UiActionObservation.Result<String>>()
            assertTrue(observation.tryDispatch())
            now = 20L
            val rendererReply = { observation.finish("completed", acceptLateResultWithoutInput = true)?.let(receipts::add) }
            val timeout = { observation.finish("cancelled", timedOut = true)?.let(receipts::add) }
            if (rendererReplyFirst) {
                rendererReply()
                timeout()
            } else {
                timeout()
                rendererReply()
            }
            assertEquals(listOf(UiActionObservation.Result("unknown", expired = true)), receipts)
        }
    }

    @Test fun rendererCompletionBeforeDeadlineIsPreserved() {
        val observation = UiActionObservation(20L, { 19L }, cancelled = "cancelled", unknown = "unknown")
        assertTrue(observation.tryDispatch())
        assertEquals(UiActionObservation.Result("completed", expired = false), observation.finish("completed"))
    }

    @Test fun staleOrUnavailablePageCannotUseTheExistingSessionGrant() {
        for (page in listOf(null, "replacement document")) {
            var rejected = 0
            dispatchAdmittedBrowserAction<String>(
                admitted = { true },
                read = { it(page) },
                valid = { it == "same document" },
                unavailable = { rejected++ },
            ) { error("A stale page must not receive input") }
            assertEquals(1, rejected)
        }
    }

    @Test fun aRevokedSessionCannotEvenBeginThePageRead() {
        var rejected = 0
        dispatchAdmittedBrowserAction<String>(
            admitted = { false },
            read = { error("Stop must prevent a new read") },
            valid = { true },
            unavailable = { rejected++ },
        ) { error("Stop must prevent dispatch") }
        assertEquals(1, rejected)
    }
}

class BrowserContentSettingsTest {
    @Test
    fun missingPreferencesUseBrowserDefaults() {
        val settings = BrowserContentSettings.read({ _, default -> default }) { null }

        assertTrue(settings.javaScript)
        assertEquals(BrowserSearchEngine.DUCKDUCKGO, settings.searchEngine)
        assertFalse(settings.acceptThirdPartyCookies)
        assertFalse(settings.allowsPageWindow(userGesture = false))
        assertTrue(settings.allowsPageWindow(userGesture = true))
    }

    @Test
    fun applyingAllOptionsUpdatesPreferencesAndPreservesExistingKeys() {
        val preferences = mutableMapOf("block_ads" to false, "cookies_allowed" to false)
        val strings = mutableMapOf<String, String>()
        val saved = BrowserContentSettings.read(preferences::getOrDefault, strings::get)
        val draft = saved.copy(disableThirdPartyCookies = false, javaScript = false, blockPopups = false)

        assertEquals(saved, BrowserContentSettings.read(preferences::getOrDefault, strings::get))
        assertFalse(saved.blockAds)
        assertFalse(saved.allowCookies)
        draft.write(
            putBoolean = { key, value -> preferences[key] = value },
            putString = { key, value -> strings[key] = value },
        )
        assertEquals(draft, BrowserContentSettings.read(preferences::getOrDefault, strings::get))
        assertTrue(draft.acceptThirdPartyCookies)
        assertFalse(draft.allowsPageWindow(userGesture = false))
        assertTrue(draft.copy(javaScript = true).allowsPageWindow(userGesture = false))
    }

    @Test
    fun searchEngineDraftDiscardsEditsAndRetainsAppliedSelection() {
        val strings = mutableMapOf("search_engine" to "UNKNOWN")
        val draft = BrowserContentDraft(BrowserContentSettings.read({ _, default -> default }, strings::get))
        assertEquals(BrowserSearchEngine.DUCKDUCKGO, draft.saved.searchEngine)

        draft.pending = draft.saved.copy(searchEngine = BrowserSearchEngine.GOOGLE)
        assertTrue(draft.isDirty)
        assertEquals(BrowserSearchEngine.DUCKDUCKGO, draft.saved.searchEngine)
        draft.discard()
        assertFalse(draft.isDirty)
        assertEquals(BrowserSearchEngine.DUCKDUCKGO, draft.pending.searchEngine)

        draft.pending = draft.saved.copy(searchEngine = BrowserSearchEngine.GOOGLE)
        draft.pending.write(putBoolean = { _, _ -> }, putString = { key, value -> strings[key] = value })
        draft.applied()
        draft.pending = draft.saved.copy(searchEngine = BrowserSearchEngine.DUCKDUCKGO)
        draft.discard()
        assertEquals(BrowserSearchEngine.GOOGLE, draft.pending.searchEngine)
        assertEquals(BrowserSearchEngine.GOOGLE,
            BrowserContentSettings.read({ _, default -> default }, strings::get).searchEngine)
    }

    @Test
    fun automaticPopupsCannotChainOrOpenMultipleLiveChildrenFromTheSameDocument() {
        val settings = BrowserContentSettings(blockPopups = false)

        assertTrue(settings.allowsPageWindow(userGesture = false))
        assertFalse(settings.allowsPageWindow(userGesture = false, openerIsAutomaticPopup = true))
        assertFalse(settings.allowsPageWindow(userGesture = false, hasLiveAutomaticChild = true))
        assertTrue(settings.allowsPageWindow(
            userGesture = true, openerIsAutomaticPopup = true, hasLiveAutomaticChild = true,
        ))
    }
}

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
