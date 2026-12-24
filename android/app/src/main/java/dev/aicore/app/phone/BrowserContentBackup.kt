package dev.aicore.app.phone

import android.content.Context
import android.content.SharedPreferences
import dev.aicore.app.phone.browser.BrowserContentSettings
import dev.aicore.app.phone.browser.BrowserSearchEngine
import org.json.JSONObject

internal const val BROWSER_CONTENT_SETTINGS_FIELD = "browserContentSettings"

internal fun browserContentPreferences(context: Context): SharedPreferences =
    context.getSharedPreferences("phone_browser", Context.MODE_PRIVATE)

internal fun readBrowserContentPreferences(preferences: SharedPreferences): BrowserContentSettings =
    BrowserContentSettings.read(preferences::getBoolean) { preferences.getString(it, null) }

internal fun SharedPreferences.Editor.putBrowserContentSettings(settings: BrowserContentSettings) = apply {
    settings.write(
        putBoolean = { key, enabled -> putBoolean(key, enabled) },
        putString = { key, value -> putString(key, value) },
    )
}

internal fun writeBrowserContentBackup(value: JSONObject, settings: BrowserContentSettings): JSONObject =
    value.put("blockAds", settings.blockAds)
        .put("cookiesAllowed", settings.allowCookies)
        .put("disableThirdPartyCookies", settings.disableThirdPartyCookies)
        .put("javaScript", settings.javaScript)
        .put("blockPopups", settings.blockPopups)
        .put("searchEngine", settings.searchEngine.name)

internal fun readBrowserContentBackup(value: JSONObject): BrowserContentSettings {
    fun optionalFlag(key: String) = if (value.has(key)) value.get(key) as Boolean else true
    return BrowserContentSettings(
        blockAds = value.get("blockAds") as Boolean,
        allowCookies = value.get("cookiesAllowed") as Boolean,
        disableThirdPartyCookies = optionalFlag("disableThirdPartyCookies"),
        javaScript = optionalFlag("javaScript"),
        blockPopups = optionalFlag("blockPopups"),
        searchEngine = if (value.has("searchEngine")) BrowserSearchEngine.valueOf(value.get("searchEngine") as String)
            else BrowserContentSettings().searchEngine,
    )
}
