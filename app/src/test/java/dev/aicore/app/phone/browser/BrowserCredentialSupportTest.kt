package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserCredentialSupportTest {
    @Test
    fun readingCapabilityBeforeCreatingAWebViewDoesNotCallItsProvider() {
        var providerCalls = 0
        val credentials = BrowserCredentialSupport {
            providerCalls++
            throw IllegalStateException("WebView provider is unavailable")
        }

        assertNull(credentials.webAuthenticationAvailable(null))
        assertEquals(0, providerCalls)
    }
}
