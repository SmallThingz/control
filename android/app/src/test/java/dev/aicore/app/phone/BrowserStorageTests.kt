package dev.aicore.app.phone

import dev.aicore.app.phone.browser.BrowserContentSettings
import dev.aicore.app.phone.browser.BrowserSearchEngine
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

class BrowserExportOriginsTest {
    @Test fun exportsOnlyCanonicalHttpsOriginsInStableOrder() {
        val stored = linkedSetOf(
            "https://z.example:8443",
            "https://a.example",
            "https://a.example/path",
            "https://a.example?q=synthetic",
            "https://a.example#synthetic",
            "https://user@a.example",
            "http://a.example",
            "https://a.example:443",
        )

        assertEquals(listOf("https://a.example", "https://z.example:8443"), browserExportOrigins(stored))
    }

    @Test fun acceptsAnExceptionOnlyWhenItCanRoundTripThroughTheArchive() {
        val stored = (0 until maxBrowserExportOrigins - 1).map { "https://site$it.example" }.toSet()
        val origin = "https://new.example"
        val updated = checkNotNull(browserAdExceptionsAfterChange(stored, origin, blockAds = false))

        assertEquals(maxBrowserExportOrigins, updated.size)
        assertEquals(updated, exportBrowserAdExceptions(updated).toSet())
        assertNull(browserAdExceptionsAfterChange(updated, "https://extra.example", blockAds = false))
        assertEquals(updated, browserAdExceptionsAfterChange(updated, origin, blockAds = false))
        assertNull(browserAdExceptionsAfterChange(emptySet(), "$origin/path", blockAds = false))
    }

    @Test fun legacyExceptionsRemainRemovableAboveTheArchiveLimit() {
        val stored = (0 until maxBrowserExportOrigins + 2).map { "https://site$it.example" }.toSet()

        val updated = checkNotNull(browserAdExceptionsAfterChange(stored, "https://site0.example", blockAds = true))
        assertEquals(maxBrowserExportOrigins + 1, updated.size)
        assertNull(browserAdExceptionsAfterChange(updated, "https://extra.example", blockAds = false))
        assertThrows(IllegalArgumentException::class.java) { exportBrowserAdExceptions(updated) }

        val atLimit = checkNotNull(browserAdExceptionsAfterChange(updated, "https://site1.example", blockAds = true))
        assertEquals(maxBrowserExportOrigins, atLimit.size)
        assertEquals(atLimit, exportBrowserAdExceptions(atLimit).toSet())
    }

    @Test fun boundsOriginsWithOneExtraEntryToDetectTruncation() {
        val stored = (0 until maxBrowserExportOrigins + 10).map { "https://site$it.example" }.toSet()

        assertEquals(maxBrowserExportOrigins + 1, browserExportOrigins(stored).size)
    }
}
