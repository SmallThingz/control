package dev.aicore.app.phone.browser

import java.security.MessageDigest

internal class BrowserAppSnapshot(val app: BrowserApp) {
    /** The failed snapshot can survive recreation without putting HTML in saved state. */
    val revision: String = with(MessageDigest.getInstance("SHA-256")) {
        update(app.originId.toByteArray(Charsets.US_ASCII))
        digest(app.html.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

internal enum class BrowserAppResolution { RETURN_TO_LIST, KEEP_VIEW, WAIT_FOR_RETRY, LOAD }

internal fun resolveBrowserApp(
    expectedOrigin: String?,
    displayed: BrowserAppSnapshot?,
    failedRevision: String?,
    current: BrowserAppSnapshot?,
): BrowserAppResolution = when {
    current == null || (expectedOrigin != null && current.app.originId != expectedOrigin) ->
        BrowserAppResolution.RETURN_TO_LIST
    failedRevision == current.revision -> BrowserAppResolution.WAIT_FOR_RETRY
    displayed?.revision == current.revision -> BrowserAppResolution.KEEP_VIEW
    else -> BrowserAppResolution.LOAD
}
