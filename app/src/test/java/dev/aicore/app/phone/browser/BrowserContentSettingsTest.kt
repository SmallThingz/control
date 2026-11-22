package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserContentSettingsTest {
    @Test
    fun missingPreferencesUseBrowserDefaults() {
        val settings = BrowserContentSettings.read(emptyMap<String, Boolean>()::getOrDefault)

        assertTrue(settings.javaScript)
        assertFalse(settings.acceptThirdPartyCookies)
        assertFalse(settings.allowsPageWindow(userGesture = false))
        assertTrue(settings.allowsPageWindow(userGesture = true))
    }

    @Test
    fun applyingAllOptionsUpdatesPreferencesAndPreservesExistingKeys() {
        val preferences = mutableMapOf("block_ads" to false, "cookies_allowed" to false)
        val saved = BrowserContentSettings.read(preferences::getOrDefault)
        val draft = saved.copy(disableThirdPartyCookies = false, javaScript = false, blockPopups = false)

        assertEquals(saved, BrowserContentSettings.read(preferences::getOrDefault))
        assertFalse(saved.blockAds)
        assertFalse(saved.allowCookies)
        draft.write { key, value -> preferences[key] = value }
        assertEquals(draft, BrowserContentSettings.read(preferences::getOrDefault))
        assertTrue(draft.acceptThirdPartyCookies)
        assertFalse(draft.allowsPageWindow(userGesture = false))
        assertTrue(draft.copy(javaScript = true).allowsPageWindow(userGesture = false))
    }
}
