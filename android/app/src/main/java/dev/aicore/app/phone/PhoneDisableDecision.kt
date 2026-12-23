package dev.aicore.app.phone

/** Main-thread decision for one claimed dialog, including its posted client receipt. */
internal class PhoneDisableDecision(
    private val admitted: () -> Boolean,
    private val finish: (String?) -> Unit,
    private val disable: (complete: (String?) -> Unit) -> Unit,
) {
    private var answered = false
    private var completed = false

    fun deny() {
        if (answered) return
        answered = true
        // User cancellation may arrive after the native window has detached.
        finish("provider_denied")
    }

    fun allow() {
        if (answered) return
        answered = true
        if (admitted()) disable(::complete) else complete("provider_forbidden")
    }

    private fun complete(error: String?) {
        if (completed) return
        completed = true
        finish(error)
    }
}
