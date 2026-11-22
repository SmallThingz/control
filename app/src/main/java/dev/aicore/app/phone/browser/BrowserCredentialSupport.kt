package dev.aicore.app.phone.browser

import android.content.Context
import android.view.View
import android.view.autofill.AutofillManager
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

internal object BrowserCredentialSupport {
    fun configure(web: WebView) {
        web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
            // Chromium validates the website's origin. Android providers decide whether to serve it.
            WebSettingsCompat.setWebAuthenticationSupport(
                web.settings, WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER,
            )
        }
    }

    fun hasWebAuthentication(web: WebView?): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) return false
        return web == null || WebSettingsCompat.getWebAuthenticationSupport(web.settings) ==
            WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
    }

    fun hasAutofillService(context: Context) =
        context.getSystemService(AutofillManager::class.java)?.isEnabled == true
}
