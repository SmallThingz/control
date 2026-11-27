package dev.aicore.app.phone.browser

import androidx.webkit.WebSettingsCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserCredentialSupportTest {
    @Test fun unsupportedProviderDoesNotConfigureOrReadUnsupportedApi() {
        val result = configureBrowserWebAuthentication({ false },
            { error("must not configure") }, { error("must not read") })
        assertEquals(BrowserWebAuthenticationState.UNSUPPORTED, result.state)
        assertNull(result.effectiveSupport)
        assertNull(result.failure)
    }

    @Test fun browserModeRequiresSuccessfulReadbackAfterConfiguration() {
        val calls = mutableListOf<String>()
        val result = configureBrowserWebAuthentication(
            { calls += "feature"; true }, { calls += "configure" },
            { calls += "readback"; WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER })
        assertEquals(listOf("feature", "configure", "readback"), calls)
        assertEquals(BrowserWebAuthenticationState.BROWSER_MODE_ENABLED, result.state)
        assertEquals(WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER, result.effectiveSupport)
        assertNull(result.failure)
    }

    @Test fun disabledAppAndUnknownModesAreNotReportedAsBrowserEnabled() {
        for (mode in listOf(WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_NONE,
            WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_APP, 999)) {
            val result = configureBrowserWebAuthentication({ true }, {}, { mode })
            assertEquals(BrowserWebAuthenticationState.BROWSER_MODE_NOT_ENABLED, result.state)
            assertEquals(mode, result.effectiveSupport)
        }
    }

    @Test fun featureFailureIsReportedWithoutConfiguration() {
        val result = configureBrowserWebAuthentication({ throw IllegalStateException() },
            { error("must not configure") }, { error("must not read") })
        assertEquals(BrowserWebAuthenticationState.ERROR, result.state)
        assertEquals(BrowserWebAuthenticationFailure.FEATURE_CHECK, result.failure)
        assertNull(result.effectiveSupport)
    }

    @Test fun configurationFailureDoesNotPretendReadbackSucceeded() {
        val result = configureBrowserWebAuthentication({ true }, { throw SecurityException() },
            { error("must not read") })
        assertEquals(BrowserWebAuthenticationState.ERROR, result.state)
        assertEquals(BrowserWebAuthenticationFailure.CONFIGURATION, result.failure)
        assertNull(result.effectiveSupport)
    }

    @Test fun missingReadbackImplementationIsReportedWithoutCrashingBrowser() {
        val result = configureBrowserWebAuthentication({ true }, {}, { throw NoSuchMethodError() })
        assertEquals(BrowserWebAuthenticationState.ERROR, result.state)
        assertEquals(BrowserWebAuthenticationFailure.READBACK, result.failure)
        assertNull(result.effectiveSupport)
    }
}
