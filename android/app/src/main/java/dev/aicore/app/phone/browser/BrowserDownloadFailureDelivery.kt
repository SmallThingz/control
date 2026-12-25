package dev.aicore.app.phone.browser

import java.lang.ref.WeakReference

internal class BrowserDownloadFailureDelivery<Owner : Any, Tab : Any>(
    owner: Owner,
    tab: Tab,
    // Use unbound functions so a queued download cannot retain its browser.
    private val liveTabs: (Owner) -> Collection<Tab>,
    private val canDeliver: (Owner, Tab) -> Boolean,
    private val pickerOwnerCurrent: ((Owner, Tab) -> Boolean)? = null,
    private val showFailure: (Owner, Tab, String) -> Unit,
) {
    private val owner = WeakReference(owner)
    private val tab = WeakReference(tab)
    private var consumed = false

    // The legacy picker may return before Activity resume/focus. Check
    // identity without consuming the one-shot delivery or requiring focus.
    fun currentPickerOwner(): Boolean {
        if (consumed) return false
        val browser = owner.get() ?: return false
        val sourceTab = tab.get() ?: return false
        return liveTabs(browser).any { it === sourceTab } &&
            pickerOwnerCurrent?.invoke(browser, sourceTab) == true
    }

    fun report(message: String) {
        if (consumed) return
        consumed = true
        val browser = owner.get() ?: return
        val sourceTab = tab.get() ?: return
        if (liveTabs(browser).any { it === sourceTab } && canDeliver(browser, sourceTab)) {
            showFailure(browser, sourceTab, message)
        }
    }
}

/** UI-thread, one-result lease. Weak references never keep an Activity/WebView alive for a download. */
internal class BrowserFeedbackLease(
    tab: Any,
    web: Any?,
    private val document: String?,
    private val operation: Long,
    presentation: Any?,
    private val revision: Long,
) {
    private val tab = WeakReference(tab)
    private val web = web?.let { WeakReference(it) }
    private val presentation = presentation?.let { WeakReference(it) }
    private var consumed = false

    fun takeIfCurrent(
        tab: Any, web: Any?, document: String?, operation: Long, presentation: Any?, revision: Long,
    ): Boolean {
        if (consumed) return false
        consumed = true
        return this.tab.get() === tab && this.web?.get() === web &&
            (this.web == null || this.web.get() != null) && this.document == document &&
            this.operation == operation && this.presentation?.get() === presentation &&
            (this.presentation == null || this.presentation.get() != null) && this.revision == revision
    }

    // Picker outcomes are transient UI feedback, not service progress:
    // the exact presentation revision is authoritative even while hidden.
    fun matchesPickerOwner(tab: Any, web: Any?, document: String?, operation: Long,
        presentation: Any?, revision: Long): Boolean =
        !consumed && this.tab.get() === tab && this.web?.get() === web &&
            (this.web == null || this.web.get() != null) && this.document == document &&
            this.operation == operation && this.presentation == null && presentation == null &&
            this.revision == revision

    /** A download may outlive tab switches, but can report only on its unchanged visible document. */
    fun takeForDownload(
        tab: Any, web: Any?, document: String?, operation: Long, presentation: Any?, canPresent: Boolean,
    ): Boolean {
        if (consumed) return false
        consumed = true
        return canPresent && this.presentation == null && presentation == null &&
            this.tab.get() === tab && this.web?.get() === web &&
            (this.web == null || this.web.get() != null) && this.document == document &&
            this.operation == operation
    }
}
