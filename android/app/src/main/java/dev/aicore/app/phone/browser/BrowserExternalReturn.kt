package dev.aicore.app.phone.browser

/** The launch's actual task flag, captured before Intent redaction. */
internal enum class BrowserExternalReturnMode {
    SAME_TASK, SEPARATE_TASK;
    companion object {
        fun fromNewTaskFlag(newTask: Boolean) = if (newTask) SEPARATE_TASK else SAME_TASK
    }
}

/** The current external task arrival owns an exact tab, never a URL or the
 * Activity's mutable Intent. A replaced arrival cannot return to its old task;
 * Android owns the task back stack. This receipt is not a disk session field. */
internal class BrowserExternalReturn<T : Any> {
    class Receipt(val mode: BrowserExternalReturnMode)
    private var tab: T? = null
    private var receipt: Receipt? = null

    fun claim(owner: T, mode: BrowserExternalReturnMode) {
        tab = owner
        receipt = Receipt(mode)
    }

    fun receiptFor(owner: T): Receipt? = receipt.takeIf { tab === owner }

    fun take(owner: T): BrowserExternalReturnMode? {
        val admitted = receiptFor(owner) ?: return null
        clear()
        return admitted.mode
    }

    fun retire(owner: T) {
        if (tab === owner) clear()
    }

    fun clear() {
        tab = null
        receipt = null
    }
}
