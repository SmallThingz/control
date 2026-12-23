package dev.aicore.app.phone

import java.util.concurrent.atomic.AtomicReference

/** Orders input dispatch, observation expiry and cleanup across the UI and Accessibility threads. */
internal class UiActionObservation<Outcome>(
    private val deadline: Long,
    private val elapsedRealtime: () -> Long,
    private val cancelled: Outcome,
    private val unknown: Outcome,
) {
    data class Result<Outcome>(val outcome: Outcome, val expired: Boolean)

    private enum class State { PENDING, DISPATCHED, CLOSED }

    private val state = AtomicReference(State.PENDING)

    fun tryDispatch(): Boolean = elapsedRealtime() < deadline && state.compareAndSet(State.PENDING, State.DISPATCHED)

    fun finish(
        outcome: Outcome,
        timedOut: Boolean = false,
        acceptLateResultWithoutInput: Boolean = false,
        requiresNoInput: Boolean = false,
    ): Result<Outcome>? {
        val previous = state.getAndSet(State.CLOSED)
        if (previous == State.CLOSED) return null
        val dispatched = previous == State.DISPATCHED
        // A result callback can arrive after the elapsed deadline before the Handler timeout runs.
        val expired = timedOut || elapsedRealtime() >= deadline && (dispatched || !acceptLateResultWithoutInput)
        val reported = when {
            // Losing a callback cannot prove that an already dispatched input had no effect.
            dispatched && requiresNoInput -> unknown
            !expired -> outcome
            dispatched -> unknown
            else -> cancelled
        }
        return Result(reported, expired)
    }

    fun close() { state.set(State.CLOSED) }
}
