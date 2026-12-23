package dev.aicore.app.phone.browser

import android.view.View
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

internal enum class BrowserWebAuthenticationState {
    UNSUPPORTED, BROWSER_MODE_ENABLED, BROWSER_MODE_NOT_ENABLED, ERROR,
}

internal enum class BrowserWebAuthenticationFailure { FEATURE_CHECK, CONFIGURATION, READBACK }

/** A WebView setting readback, never proof of provider trust or a completed credential ceremony. */
internal data class BrowserWebAuthenticationResult(
    val state: BrowserWebAuthenticationState,
    val effectiveSupport: Int? = null,
    val failure: BrowserWebAuthenticationFailure? = null,
)

internal fun configureBrowserCredentials(web: WebView): BrowserWebAuthenticationResult {
    web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
    return configureBrowserWebAuthentication(
        supported = { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION) },
        enable = {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
                WebSettingsCompat.setWebAuthenticationSupport(
                    web.settings, WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER,
                )
            } else throw UnsupportedOperationException("WebAuthn support changed before configuration")
        },
        readback = {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
                WebSettingsCompat.getWebAuthenticationSupport(web.settings)
            } else throw UnsupportedOperationException("WebAuthn support changed before readback")
        },
    )
}

internal fun configureBrowserWebAuthentication(
    supported: () -> Boolean,
    enable: () -> Unit,
    readback: () -> Int,
): BrowserWebAuthenticationResult {
    var step = BrowserWebAuthenticationFailure.FEATURE_CHECK
    return try {
        if (!supported()) return BrowserWebAuthenticationResult(BrowserWebAuthenticationState.UNSUPPORTED)
        step = BrowserWebAuthenticationFailure.CONFIGURATION
        // Keep browser origin semantics. A successful setting does not authorize a credential provider.
        enable()
        step = BrowserWebAuthenticationFailure.READBACK
        val effective = readback()
        BrowserWebAuthenticationResult(
            if (effective == WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER)
                BrowserWebAuthenticationState.BROWSER_MODE_ENABLED else BrowserWebAuthenticationState.BROWSER_MODE_NOT_ENABLED,
            effectiveSupport = effective,
        )
    } catch (_: RuntimeException) {
        BrowserWebAuthenticationResult(BrowserWebAuthenticationState.ERROR, failure = step)
    } catch (_: LinkageError) {
        BrowserWebAuthenticationResult(BrowserWebAuthenticationState.ERROR, failure = step)
    }
}
