package dev.aicore.app.phone.browser

/** Retains one user-closed tab in memory, transferable only with an active notice on recreation. */
internal class ClosedBrowserTab<History> {
    data class Entry<History>(
        val index: Int,
        val wasLast: Boolean,
        val hadPage: Boolean,
        val history: History?,
        val popupProvenance: BrowserPopupProvenance,
        val address: BrowserAddressBinding.Snapshot?,
        val pageUrl: String? = null,
        val title: String? = null,
    ) {
        fun insertionIndex(openTabCount: Int): Int = index.coerceIn(0, openTabCount)
    }

    private var entry: Entry<History>? = null
    val available: Boolean get() = entry != null

    fun remember(
        index: Int, wasLast: Boolean, hadPage: Boolean, history: History?, popupProvenance: BrowserPopupProvenance,
        address: BrowserAddressBinding.Snapshot? = null,
        pageUrl: String? = null, title: String? = null,
    ) {
        entry = Entry(index, wasLast, hadPage, history, popupProvenance, address,
            BrowserAddress.restorableUrl(pageUrl), title?.browserTitle())
    }

    /** Install an exact already-retained entry without copying its history or
     * replacing a newer user-closed tab. The source owner must have taken it. */
    fun restoreTransferred(transferred: Entry<History>): Boolean {
        if (entry != null) return false
        entry = transferred
        return true
    }

    fun take(): Entry<History>? = entry.also { clear() }

    fun clear() {
        entry = null
    }
}
