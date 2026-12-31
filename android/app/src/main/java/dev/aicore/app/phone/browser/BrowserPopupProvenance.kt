package dev.aicore.app.phone.browser

/** Tab identity and popup classification retained independently of the WebView. */
internal class BrowserPopupProvenance private constructor(
    val openedByPage: Boolean,
    private val automaticOpener: AutomaticOpener?,
) {
    constructor() : this(false, null)

    private data class AutomaticOpener(val identity: Any, val operation: Long)
    private val identity = Any()
    val isAutomaticPopup: Boolean get() = automaticOpener != null

    fun child(userGesture: Boolean, operation: Long): BrowserPopupProvenance =
        BrowserPopupProvenance(true, if (userGesture) null else AutomaticOpener(identity, operation))

    fun isAutomaticChildOf(opener: BrowserPopupProvenance, operation: Long, restoredOpener: Boolean): Boolean {
        val source = automaticOpener ?: return false
        // The restored WebView has fresh document operations. Keep existing children counted against its tab.
        return source.identity === opener.identity && (restoredOpener || source.operation == operation)
    }
}

/** Only the first navigation in a user-opened WebView can inherit its opener's tap. */
internal class BrowserPopupTap(private val origin: String, private val started: Long) {
    private var used = false

    fun take(currentOpener: String?, method: String, redirect: Boolean, now: Long): String? {
        if (used) return null
        used = true
        return origin.takeIf {
            currentOpener == origin && method == "GET" && !redirect && now - started in 0..10_000
        }
    }
}
