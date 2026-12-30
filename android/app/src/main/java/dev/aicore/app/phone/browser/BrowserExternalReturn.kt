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

    fun take(owner: T, expected: Receipt? = receiptFor(owner)): BrowserExternalReturnMode? {
        val admitted = receiptFor(owner) ?: return null
        if (admitted !== expected) return null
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

/** One synchronous return attempt, bound to the original tab receipt and
 * Activity owner. Android alone decides whether a separate task can move
 * behind its predecessor. Failed moves do not consume the admitted tab. */
internal class BrowserExternalBackAttempt(
    val mode: BrowserExternalReturnMode,
    private val stillCurrent: () -> Boolean,
    private val commitOriginal: () -> Boolean,
) {
    fun returnVia(
        ownerCurrent: () -> Boolean,
        finishSameTask: () -> Unit,
        moveSeparateTask: () -> Boolean,
        onCommitted: () -> Unit,
        onUnavailable: () -> Unit,
    ): Boolean {
        fun current() = ownerCurrent() && stillCurrent()
        fun commit(): Boolean {
            if (!current() || !commitOriginal()) return false
            onCommitted()
            return true
        }
        if (!current()) return false
        return when (mode) {
            BrowserExternalReturnMode.SAME_TASK -> {
                // Finish has no rejection result. Close only the exact
                // admitted tab first, then do not finish a successor owner.
                if (!commit() || !ownerCurrent()) false
                else { finishSameTask(); true }
            }
            BrowserExternalReturnMode.SEPARATE_TASK -> {
                if (moveSeparateTask()) commit()
                else {
                    if (current()) onUnavailable()
                    false
                }
            }
        }
    }
}
