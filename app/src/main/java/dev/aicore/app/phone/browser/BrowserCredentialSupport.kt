package dev.aicore.app.phone.browser

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.view.autofill.AutofillManager
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.util.WeakHashMap

internal enum class BrowserAutofillStatus { ACTIVE, SERVICE_NEEDED, UNAVAILABLE }

internal class BrowserCredentialSupport(
    private val enableWebAuthentication: (WebView) -> Boolean = ::enableBrowserWebAuthentication,
) {
    private val webAuthentication = WeakHashMap<WebView, Boolean>()

    fun webAuthenticationAvailable(web: WebView?): Boolean? = web?.let(webAuthentication::get)

    fun configure(web: WebView) {
        web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        webAuthentication[web] = try {
            enableWebAuthentication(web)
        } catch (_: RuntimeException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    fun autofillStatus(context: Context): BrowserAutofillStatus {
        val manager = context.getSystemService(AutofillManager::class.java)
        return when {
            manager?.isAutofillSupported != true -> BrowserAutofillStatus.UNAVAILABLE
            manager.isEnabled -> BrowserAutofillStatus.ACTIVE
            else -> BrowserAutofillStatus.SERVICE_NEEDED
        }
    }

    fun openAutofillSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE,
            Uri.fromParts("package", context.packageName, null))
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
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
