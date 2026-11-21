package dev.aicore.app.phone

import java.io.IOException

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

    /** Only call sites with replay-safe transport work opt in; operation dispatch is never retried. */
    fun <ResultType> submitWithRetry(
        work: () -> ResultType,
        retryAllowed: () -> Boolean,
        queueRetry: (Long, () -> Unit) -> Unit,
        complete: (Result<ResultType>) -> Unit,
    ) {
        fun attempt(delay: Long) {
            submit(work) { result ->
                if (result.exceptionOrNull() is IOException && retryAllowed()) {
                    queueRetry(delay) {
                        if (active()) {
                            if (!admitted()) admissionLost()
                            else if (retryAllowed()) attempt((delay * 2).coerceAtMost(30_000L))
                            else complete(result)
                        }
                    }
                } else complete(result)
            }
        }
        attempt(1_000L)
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

/** A finished native listener has lost its in-memory pairing; timeout alone never implies this. */
internal class PhoneLocalBridgeLost(cause: IOException) : Exception(cause)

/** Do not replace a possibly committed result when its original report is no longer authorized. */
internal class PhoneResultAuthorizationLost : Exception()
