package dev.aicore.app.phone.browser

import java.lang.ref.WeakReference

internal class BrowserDownloadFailureDelivery<Owner : Any, Tab : Any>(
    owner: Owner,
    tab: Tab,
    // Use unbound functions so a queued download cannot retain its browser.
    private val liveTabs: (Owner) -> Collection<Tab>,
    private val showFailure: (Owner, Tab, String) -> Unit,
) {
    private val owner = WeakReference(owner)
    private val tab = WeakReference(tab)

    fun report(message: String) {
        val browser = owner.get() ?: return
        val sourceTab = tab.get() ?: return
        if (liveTabs(browser).any { it === sourceTab }) showFailure(browser, sourceTab, message)
    }
}
