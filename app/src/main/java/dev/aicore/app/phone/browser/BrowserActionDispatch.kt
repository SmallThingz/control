package dev.aicore.app.phone.browser

internal fun browserActionAdmission(
    deadline: Long,
    elapsedRealtime: () -> Long,
    available: () -> Boolean,
): () -> Boolean = { available() && elapsedRealtime() < deadline }

internal class BrowserActionObservation(
    private val deadline: Long,
    private val elapsedRealtime: () -> Long,
) {
    data class Result(val outcome: String, val expired: Boolean)

    private var inputDispatched = false
    private var finished = false

    fun markInputDispatched() { inputDispatched = true }

    fun finish(outcome: String, timedOut: Boolean = false): Result? {
        if (finished) return null
        finished = true
        // The renderer reply can arrive after the deadline before the Handler timeout runs.
        val expired = timedOut || elapsedRealtime() >= deadline &&
            (inputDispatched || outcome == "unavailable" || outcome == "cancelled")
        val reported = when {
            !expired -> outcome
            inputDispatched -> "unknown"
            else -> "cancelled"
        }
        return Result(reported, expired)
    }
}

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
            if (page == null || !valid(page) || !admitted()) unavailable() else dispatch()
        }
    }
}
