package app.smallthingz.injector

/** Call serially from the UI thread. This helper records claims; the caller dispatches prompts. */
internal class PermissionPromptSequence(
    attempted: Set<Prompt> = emptySet(),
    pending: Prompt? = null,
) {
    enum class Prompt { ROOT, SHIZUKU, DHIZUKU, NOTIFICATIONS, BATTERY }

    enum class State { UNKNOWN, MISSING, GRANTED, UNAVAILABLE, DENIED }

    private val attemptedPrompts = attempted.toMutableSet().apply {
        pending?.let(::add)
    }

    val attempted: Set<Prompt>
        get() = attemptedPrompts.toSet()

    // A restored request stays pending until its result is reconciled or acknowledged.
    var pending: Prompt? = pending
        private set

    /**
     * The caller combines resumed and window-focused state into interactive, and persists attempted
     * after a successful claim and before dispatch. Omitted states wait for a fresh status.
     * An available but unchecked root backend may report UNKNOWN; other backends require MISSING.
     */
    fun claimNext(
        status: Map<Prompt, State>,
        allowed: Set<Prompt>,
        interactive: Boolean,
    ): Prompt? {
        if (!interactive || pending != null) return null
        val prompt = requestOrder.firstOrNull {
            it in allowed && it !in attemptedPrompts &&
                (status[it] == State.MISSING || it == Prompt.ROOT && status[it] == State.UNKNOWN)
        } ?: return null
        claim(prompt)
        return prompt
    }

    /** An explicit retry may reuse an attempt. Persist attempted before dispatching it as well. */
    fun claimManual(prompt: Prompt, interactive: Boolean): Boolean {
        if (!interactive || pending != null) return false
        claim(prompt)
        return true
    }

    /** Complete on a result, launch failure, or timeout, then refresh states before claiming again. */
    fun complete(prompt: Prompt): Boolean {
        if (pending != prompt) return false
        pending = null
        return true
    }

    private fun claim(prompt: Prompt) {
        attemptedPrompts.add(prompt)
        pending = prompt
    }

    private companion object {
        val requestOrder = listOf(Prompt.SHIZUKU, Prompt.ROOT, Prompt.DHIZUKU, Prompt.NOTIFICATIONS, Prompt.BATTERY)
    }
}
