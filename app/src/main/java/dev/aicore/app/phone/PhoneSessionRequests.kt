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
        prepareRetry: () -> (() -> Boolean)?,
        queueRetry: (Long, () -> Unit) -> Unit,
        complete: (Result<ResultType>) -> Unit,
    ) {
        fun attempt(delay: Long, task: () -> ResultType) {
            submit(task) { result ->
                val retry = if (result.exceptionOrNull() is IOException) prepareRetry() else null
                if (retry == null) {
                    complete(result)
                } else {
                    queueRetry(delay) {
                        if (active()) {
                            if (!admitted()) admissionLost()
                            else if (!retry()) complete(result)
                            else attempt((delay * 2).coerceAtMost(30_000L)) {
                                if (!retry()) throw PhoneTransportRetryWithdrawn()
                                work()
                            }
                        }
                    }
                }
            }
        }
        attempt(1_000L, work)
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

/** Listener death can precede the first session ACK; recovery still belongs to the service's grant. */
internal class PhoneLocalBridgeRecovery(
    private val ownsBridge: () -> Boolean,
    private val listenerRunning: () -> Boolean,
    private val recoverPairing: () -> Boolean,
) {
    fun <T> attempt(work: () -> T): T = try {
        work()
    } catch (failure: IOException) {
        // Opening the session may have acquired ownership during this very attempt.
        // A timeout or a failed liveness check alone never establishes listener death.
        if (ownsBridge() && runCatching(listenerRunning).getOrDefault(true) == false) {
            throw PhoneLocalBridgeLost(failure)
        }
        throw failure
    }

    fun recover(failure: Throwable): Boolean =
        failure is PhoneLocalBridgeLost && ownsBridge() && recoverPairing()
}

/** Keep the retired service owner until ready rechecks its grant; repeated native deaths must wait. */
internal fun schedulePhonePairingRecovery(schedule: (Long, () -> Unit) -> Unit, ready: () -> Unit) {
    schedule(1_000L, ready)
}

/** A finished native listener has lost its in-memory pairing; timeout alone never implies this. */
internal class PhoneLocalBridgeLost(cause: IOException) : Exception(cause)

/** The captured, worker-safe background authorization expired after retry was queued. */
internal class PhoneTransportRetryWithdrawn : Exception()

/** Do not replace a possibly committed result when its original report is no longer authorized. */
internal class PhoneResultAuthorizationLost : Exception()
