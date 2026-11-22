package dev.aicore.app.phone.browser

/** Retains one user-closed tab in the current activity only. */
internal class ClosedBrowserTab<History> {
    data class Entry<History>(val index: Int, val wasLast: Boolean, val hadPage: Boolean, val history: History?) {
        fun insertionIndex(openTabCount: Int): Int = index.coerceIn(0, openTabCount)
    }

    private var entry: Entry<History>? = null
    val available: Boolean get() = entry != null

    fun remember(index: Int, wasLast: Boolean, hadPage: Boolean, history: History?) {
        entry = Entry(index, wasLast, hadPage, history)
    }

    fun take(): Entry<History>? = entry.also { clear() }

    fun clear() {
        entry = null
    }
}
