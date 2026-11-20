package dev.aicore.app.phone

/** Worker results are admitted again on the owner thread before they can dispatch an action. */
internal class PhoneSessionRequests(
    private val queueTransport: (() -> Unit) -> Unit,
    private val queueOwner: (() -> Unit) -> Unit,
    private val active: () -> Boolean,
    private val admitted: () -> Boolean,
    private val admissionLost: () -> Unit,
) {
    fun <ResultType> submit(work: () -> ResultType, complete: (Result<ResultType>) -> Unit) {
        queueTransport {
            if (active()) {
                val result = runCatching(work)
                queueOwner {
                    if (active()) {
                        if (admitted()) complete(result) else admissionLost()
                    }
                }
            }
        }
    }

    /** Shell completions arrive on the owner thread, including after presentation replacement. */
    fun <ResultType> finishOnce(complete: (ResultType) -> Unit): (ResultType) -> Unit {
        var finished = false
        return { result ->
            if (!finished) {
                finished = true
                if (active() && admitted()) complete(result)
            }
        }
    }
}
