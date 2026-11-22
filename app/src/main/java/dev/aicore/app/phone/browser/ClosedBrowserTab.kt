package dev.aicore.app.phone.browser

/** Retains one user-closed tab in the current activity only. */
internal class ClosedBrowserTab<History> {
    data class Entry<History>(
        val index: Int,
        val wasLast: Boolean,
        val hadPage: Boolean,
        val history: History?,
        val popupProvenance: BrowserPopupProvenance,
    ) {
        fun insertionIndex(openTabCount: Int): Int = index.coerceIn(0, openTabCount)
    }

    private var entry: Entry<History>? = null
    val available: Boolean get() = entry != null

    fun remember(index: Int, wasLast: Boolean, hadPage: Boolean, history: History?, popupProvenance: BrowserPopupProvenance) {
        entry = Entry(index, wasLast, hadPage, history, popupProvenance)
    }

    fun take(): Entry<History>? = entry.also { clear() }

    fun clear() {
        entry = null
    }
}
