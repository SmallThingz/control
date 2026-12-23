package dev.aicore.app.phone.browser

/**
 * Main-thread ownership for one permission presentation, independent of its shared window recipe.
 * A stale prompt cannot answer a replacement request. Programmatic retirement is silent.
 */
internal class BrowserPermissionPromptSession(
    ownsRequest: () -> Boolean,
    canAnswer: () -> Boolean,
    onDecision: (allow: Boolean) -> Unit,
    onCancel: () -> Unit,
) : AutoCloseable {
    private var ownsRequest: (() -> Boolean)? = ownsRequest
    private var canAnswer: (() -> Boolean)? = canAnswer
    private var onDecision: ((Boolean) -> Unit)? = onDecision
    private var onCancel: (() -> Unit)? = onCancel
    private var ended = false

    fun allow() = decide(true)
    fun block() = decide(false)

    private fun isCurrent() = !ended && ownsRequest?.invoke() == true && !ended

    private fun decide(allow: Boolean) {
        if (!isCurrent()) { close(); return }
        val admitted = canAnswer?.invoke() == true
        // Admission can synchronously navigate, replace the request, or retire the presentation.
        if (!isCurrent()) { close(); return }
        val decision = onDecision
        val cancel = onCancel
        close()
        if (admitted) decision?.invoke(allow) else cancel?.invoke()
    }

    fun cancel() {
        val cancel = onCancel.takeIf { isCurrent() }
        close()
        cancel?.invoke()
    }

    override fun close() {
        ended = true
        ownsRequest = null
        canAnswer = null
        onDecision = null
        onCancel = null
    }
}
