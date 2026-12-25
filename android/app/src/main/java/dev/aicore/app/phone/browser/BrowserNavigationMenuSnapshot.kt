package dev.aicore.app.phone.browser

internal enum class BackDestination { HISTORY, CLOSE_TAB, EXIT }

internal data class BrowserNavigationHistoryPosition(
    val index: Int,
    val size: Int,
    val current: String,
    val previous: String?,
    val next: String?,
)

/** Command admission only: the native UI still owns the menu and its layout. */
internal class BrowserNavigationMenuSnapshot(
    private val tab: Any,
    private val web: Any?,
    private val revision: Long,
    private val back: BackDestination,
    private val forward: Boolean,
    private val history: BrowserNavigationHistoryPosition?,
) {
    val backEnabled: Boolean get() = when (back) {
        BackDestination.HISTORY -> history != null
        BackDestination.CLOSE_TAB -> true
        BackDestination.EXIT -> false
    }
    val forwardEnabled: Boolean get() = forward && history != null

    fun matches(current: BrowserNavigationMenuSnapshot) = tab === current.tab && web === current.web &&
        revision == current.revision && back == current.back && forward == current.forward && history == current.history

    fun dispatchBack(current: BrowserNavigationMenuSnapshot, history: () -> Unit, closeTab: () -> Unit) {
        if (!backEnabled || !matches(current)) return
        when (back) {
            BackDestination.HISTORY -> history()
            BackDestination.CLOSE_TAB -> closeTab()
            BackDestination.EXIT -> Unit
        }
    }

    fun dispatchForward(current: BrowserNavigationMenuSnapshot, forward: () -> Unit) {
        if (forwardEnabled && matches(current)) forward()
    }
}
