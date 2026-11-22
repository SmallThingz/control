package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserContentSettings
import dev.aicore.app.phone.browser.BrowserSearchEngine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BrowserContentBackupTest {
    private val changed = BrowserContentSettings(
        disableThirdPartyCookies = false,
        javaScript = false,
        blockPopups = false,
        blockAds = false,
        allowCookies = false,
        searchEngine = BrowserSearchEngine.GOOGLE,
    )

    @Test
    fun browserManifestRoundTripsAllAppliedSettings() {
        val manifest = JSONObject().put("webViewProfilePresent", true)
        writeBrowserContentBackup(manifest, changed)

        val imported = JSONObject(manifest.toString())
        assertEquals(changed, readBrowserContentBackup(imported))
        assertEquals(true, imported.getBoolean("webViewProfilePresent"))
    }

    @Test
    fun appSettingsAcceptAndValidateBrowserContent() {
        val settings = JSONObject().put("format", "control-settings").put("schemaVersion", 1)
            .put("theme", "SYSTEM").put("tunnelProvider", "CHATGPT").put("rootSelected", false)
            .put(BROWSER_CONTENT_SETTINGS_FIELD, writeBrowserContentBackup(JSONObject(), changed))
        val imported = JSONObject(settings.toString())
        validateControlSettings(imported)
        val browser = imported.getJSONObject(BROWSER_CONTENT_SETTINGS_FIELD)
        assertEquals(changed, readBrowserContentBackup(browser))

        browser.put("searchEngine", "UNKNOWN")
        assertThrows(IllegalArgumentException::class.java) { validateControlSettings(imported) }
    }

    @Test
    fun missingNewBrowserManifestFieldsUseBrowserDefaults() {
        val oldManifest = JSONObject().put("blockAds", false).put("cookiesAllowed", false)
        assertEquals(BrowserContentSettings(blockAds = false, allowCookies = false),
            readBrowserContentBackup(oldManifest))
    }
}
