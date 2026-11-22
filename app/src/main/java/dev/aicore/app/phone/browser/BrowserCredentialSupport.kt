package dev.aicore.app.phone.browser

import android.view.View
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

internal fun configureBrowserCredentials(web: WebView) {
    web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
    try {
        enableBrowserWebAuthentication(web)
    } catch (_: RuntimeException) {
    } catch (_: LinkageError) {
    }
}

private fun enableBrowserWebAuthentication(web: WebView) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) return
    val settings = web.settings
    // Chromium validates the website's origin. Android providers decide whether to serve it.
    WebSettingsCompat.setWebAuthenticationSupport(
        settings, WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER,
    )
}
