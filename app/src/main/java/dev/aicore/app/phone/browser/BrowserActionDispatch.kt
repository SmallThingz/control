package dev.aicore.app.phone.browser

/** A delayed page read never carries authorization past Stop, focus loss, or replacement. */
internal fun <Page : Any> dispatchAdmittedBrowserAction(
    admitted: () -> Boolean,
    read: ((Page?) -> Unit) -> Unit,
    valid: (Page) -> Boolean,
    unavailable: () -> Unit,
    dispatch: () -> Unit,
) {
    if (!admitted()) { unavailable(); return }
    var delivered = false
    read { page ->
        if (!delivered) {
            delivered = true
            if (page == null || !admitted() || !valid(page)) unavailable() else dispatch()
        }
    }
}
