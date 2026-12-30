package dev.aicore.app.phone

/** Main-thread owner of one advisory call, independent of the ordinary
 * operation transport. The callback may only request another ordinary poll;
 * it can never claim an action or renew a lease itself.
 */
internal class PhoneAdvisoryWake(
    private val start: (Long, (Result<Long>) -> Unit) -> (() -> Unit),
    private val queueOwner: (() -> Unit) -> Unit,
    private val wake: () -> Unit,
    private val retire: () -> Unit,
) {
    private class Pending(val revision: Long, val acceptance: Long) {
        var cancel: (() -> Unit)? = null
    }

    private var closed = false
    private var latest: Long? = null
    private var acceptance = 0L
    private var pending: Pending? = null

    fun accepted(revision: Long): Boolean {
        if (closed || revision < 0 || latest?.let { revision < it } == true) return false
        latest = revision
        acceptance++
        if (pending == null) arm()
        return true
    }

    private fun arm() {
        val revision = latest ?: return
        if (closed || pending != null) return
        val call = Pending(revision, acceptance)
        pending = call
        try {
            call.cancel = start(revision) { result ->
                queueOwner { finished(call, result) }
            }
        } catch (_: Exception) {
            if (pending === call) pending = null
            // The existing ordinary fact deadline remains armed. Never spin
            // retries on advisory transport failure.
        }
    }

    private fun finished(call: Pending, result: Result<Long>) {
        if (closed || pending !== call) return
        pending = null
        val current = latest ?: return
        val changed = result.getOrNull()?.let { it > current } == true
        if (changed) {
            wake()
            // The next accepted ordinary poll will re-arm with its revision.
        } else if (acceptance != call.acceptance) {
            // An ordinary poll completed while this exact call was in flight.
            // Its already accepted revision now owns the next subscription.
            arm()
        }
        // Idle timeout or failure without an intervening poll: let the
        // actual fact deadline trigger the next ordinary request.
    }

    fun pause() {
        latest = null
        val old = pending
        pending = null
        old?.cancel?.invoke()
    }

    fun close() {
        if (closed) return
        closed = true
        pause()
        retire()
    }
}

internal data class PhoneWakeProtocol(val freshnessMs: Long, val waitBudgetMs: Long) {
    companion object {
        fun fromPairing(reply: org.json.JSONObject): PhoneWakeProtocol? {
            if (reply.opt("wake_stream_v1") != true) return null
            val freshness = reply.exactWakeNumber("command_facts_freshness_ms") ?: return null
            val wait = reply.exactWakeNumber("wake_wait_budget_ms") ?: return null
            if (freshness != 5_000L || wait != 4_000L) return null
            return PhoneWakeProtocol(freshness, wait)
        }
    }

    fun remainingFactBudget(sampledAt: Long, now: Long): Long =
        (waitBudgetMs - (now - sampledAt).coerceAtLeast(0L)).coerceAtLeast(0L)
}

internal fun org.json.JSONObject.exactWakeNumber(key: String): Long? = when (val value = opt(key)) {
    is Int -> value.toLong().takeIf { it >= 0 }
    is Long -> value.takeIf { it >= 0 }
    else -> null
}
