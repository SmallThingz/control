package dev.aicore.app.phone.browser

import android.content.Context
import android.view.View
import android.view.autofill.AutofillManager
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

internal class BrowserCredentialSupport(
    private val enableWebAuthentication: (WebView) -> Boolean = ::enableBrowserWebAuthentication,
) {
    var webAuthenticationAvailable: Boolean? = null
        private set

    fun configure(web: WebView) {
        web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        webAuthenticationAvailable = try {
            enableWebAuthentication(web)
        } catch (_: RuntimeException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    fun hasAutofillService(context: Context) =
        context.getSystemService(AutofillManager::class.java)?.isEnabled == true
}

private fun enableBrowserWebAuthentication(web: WebView): Boolean {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) return false
    val settings = web.settings
    // Chromium validates the website's origin. Android providers decide whether to serve it.
    WebSettingsCompat.setWebAuthenticationSupport(
        settings, WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER,
    )
    return WebSettingsCompat.getWebAuthenticationSupport(settings) ==
        WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
}
