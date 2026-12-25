package dev.aicore.app.phone.browser

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.view.ContextThemeWrapper
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import dev.aicore.app.R

/** Follow browser chrome until the user explicitly chooses a website preference. */
internal class BrowserWebsiteDarkMode(private val preferences: SharedPreferences, private val browserDark: () -> Boolean = { false }) {
    val supported: Boolean by lazy {
        Build.VERSION.SDK_INT >= 33 ||
            runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) }.getOrDefault(false)
    }
    val enabled: Boolean get() = preferences.getBoolean(KEY, browserDark())

    fun pageContext(context: Context): Context =
        if (supported) PageTheme(context, enabled) else context

    fun setEnabled(enabled: Boolean) {
        if (supported) preferences.edit().putBoolean(KEY, enabled).apply()
    }

    fun applyTo(web: WebView) {
        val theme = web.context as? PageTheme ?: return
        val dark = enabled
        theme.setTheme(themeFor(dark))
        // The parent window must not override the per-page preference with Android Force Dark.
        if (Build.VERSION.SDK_INT >= 29) web.isForceDarkAllowed = false
        // Change the WebView's native preferences on the existing document. The engine uses
        // the context theme for prefers-color-scheme and handles darkening when the site allows it.
        if (Build.VERSION.SDK_INT >= 33) {
            web.settings.isAlgorithmicDarkeningAllowed = dark
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(web.settings, dark)
        }
    }

    private class PageTheme(context: Context, dark: Boolean) :
        ContextThemeWrapper(context, themeFor(dark))

    private companion object {
        const val KEY = "website_dark_mode"
        fun themeFor(dark: Boolean) =
            if (dark) R.style.BrowserWebsiteDarkTheme else R.style.BrowserWebsiteLightTheme
    }
}
