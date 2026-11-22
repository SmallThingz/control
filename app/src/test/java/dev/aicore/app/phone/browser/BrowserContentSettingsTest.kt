package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
