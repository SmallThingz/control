package dev.aicore.app.phone

import java.io.IOException

internal const val PHONE_TRANSPORT_LEASE_MS = 45_000L
internal const val PHONE_HTTP_CALL_BUDGET_MS = 20_000L
internal data class PhoneLeaseAck(val sentAt: Long, val remainingMs: Long)

/** One main-thread owner of the independent, effect-free transport heartbeat.
 * Every ACK is tied to the actual send sample, never the callback time. */
internal class PhoneLeaseHeartbeat(
    private val now: () -> Long,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val start: ((Result<PhoneLeaseAck>) -> Unit) -> (() -> Unit),
    private val queueOwner: (() -> Unit) -> Unit,
    private val admitted: () -> Boolean,
    private val prepareRetry: () -> (() -> Boolean)?,
    private val confirmed: () -> Unit,
    private val unavailable: (Throwable) -> Unit,
) {
    private class Ticket {
        var cancel: (() -> Unit)? = null
    }
    private class Call(val latestAtStart: Long) {
        var cancel: (() -> Unit)? = null
    }

    private var closed = false
    private var latest = -1L
    private var deadline = 0L
    private var timer: Ticket? = null
    private var pending: Call? = null
    private var retry: (() -> Boolean)? = null
    private var retryDelay = 1_000L // Existing safe-transport recovery backoff.

    fun accepted(sentAt: Long, remainingMs: Long = PHONE_TRANSPORT_LEASE_MS) {
        if (closed || !admitted() || sentAt < latest || sentAt < 0L ||
            remainingMs !in 1..PHONE_TRANSPORT_LEASE_MS) return
        latest = sentAt
        deadline = sentAt + remainingMs
        retry = null
        retryDelay = 1_000L
        cancelTimer()
        confirmed()
        if (pending == null) arm((deadline - PHONE_HTTP_CALL_BUDGET_MS - now()).coerceAtLeast(0L))
    }

    private fun cancelTimer() {
        val old = timer
        timer = null
        old?.cancel?.invoke()
    }

    private fun arm(delay: Long) {
        if (closed || pending != null || timer != null) return
        val ticket = Ticket()
        timer = ticket
        ticket.cancel = schedule(delay) {
            if (closed || timer !== ticket) return@schedule
            timer = null
            val permit = retry
            if (!admitted() || permit?.invoke() == false) {
                unavailable(PhoneTransportRetryWithdrawn())
                return@schedule
            }
            launch()
        }
    }

    private fun launch() {
        val call = Call(latest)
        pending = call
        try {
            call.cancel = start { result -> queueOwner { finished(call, result) } }
        } catch (failure: Exception) {
            finished(call, Result.failure(failure))
        }
    }

    private fun finished(call: Call, result: Result<PhoneLeaseAck>) {
        if (closed || pending !== call) return
        pending = null
        if (!admitted()) { unavailable(PhoneTransportRetryWithdrawn()); return }
        val ack = result.getOrNull()
        if (ack != null && ack.sentAt >= latest && ack.remainingMs in 1..PHONE_TRANSPORT_LEASE_MS) {
            accepted(ack.sentAt, ack.remainingMs)
            return
        }
        // A newer real ordinary ACK supersedes this older completion.
        if (latest > call.latestAtStart) {
            arm((deadline - PHONE_HTTP_CALL_BUDGET_MS - now()).coerceAtLeast(0L))
            return
        }
        val error = result.exceptionOrNull() ?: IOException("Invalid bridge heartbeat acknowledgement.")
        if (error is IOException) {
            val permit = retry ?: prepareRetry()
            if (permit != null && permit()) {
                retry = permit
                val delay = retryDelay
                retryDelay = (delay * 2).coerceAtMost(30_000L)
                arm(delay)
                return
            }
        }
        unavailable(error)
    }

    fun close() {
        if (closed) return
        closed = true
        cancelTimer()
        val old = pending
        pending = null
        old?.cancel?.invoke()
        retry = null
    }
}
