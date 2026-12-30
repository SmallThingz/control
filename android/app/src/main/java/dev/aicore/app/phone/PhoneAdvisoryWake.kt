package dev.aicore.app.phone

/** Main-thread owner of one advisory call, independent of the ordinary
 * operation transport. The callback may only request another ordinary poll;
 * it can never claim an action or renew a lease itself.
 */
internal data class PhoneWakeNotice(val revision: Long, val factsRequestId: Long? = null,
    val reclaimDue: Boolean = false, val idleWaitMs: Long? = null) {
    companion object {
        fun parse(reply: org.json.JSONObject, revisionKey: String): PhoneWakeNotice {
            val revision = checkNotNull(reply.exactWakeNumber(revisionKey))
            val facts = if (reply.has("facts_request_id"))
                checkNotNull(reply.exactWakeNumber("facts_request_id")?.takeIf { it > 0 }) else null
            val reclaim = if (reply.has("reclaim_due")) {
                check(reply.opt("reclaim_due") == true)
                true
            } else false
            val idle = if (reply.has("idle_wait_ms")) checkNotNull(reply.exactWakeNumber("idle_wait_ms")
                ?.takeIf { it <= PHONE_TRANSPORT_LEASE_MS }) else null
            check(!reclaim || idle == null)
            return PhoneWakeNotice(revision, facts, reclaim, idle)
        }
    }
}

/** Main-thread exact notice projection. A stale ordinary reply cannot erase
 * the later advisory request token that arrived during its HTTP call. */
/** One recovery retry belongs to a concrete dirty catalog event. A newer
 * queued event owns its own fresh sample instead of the failed older one. */
internal class PhoneCatalogRetryGate {
    private var available = true
    fun actualEvent() { available = true }
    fun retryAfterFailure(newerEventPending: Boolean): Boolean {
        if (!available || newerEventPending) return false
        available = false
        return true
    }
}

/** Original main-thread owner. A real authorization event during a sample
 * cannot be consumed by an earlier ACK. No timer or periodic observation. */
internal class PhoneRouteObservationGate {
    data class Sample(val event: Long, val sequence: Long)
    private var event = 0L
    private var sequence = 0L
    private var accepted = 0L
    private var pendingEvent: Long? = 0L
    var unavailable = false
        private set
    val pending: Boolean get() = pendingEvent != null

    fun actualEvent(): Boolean {
        event++
        if (unavailable) pendingEvent = event
        return unavailable
    }

    fun sample() = Sample(event, ++sequence)

    fun acknowledge(sample: Sample, unavailable: Boolean) {
        if (sample.sequence <= accepted) return
        accepted = sample.sequence
        if (pendingEvent?.let { it <= sample.event } == true) pendingEvent = null
        this.unavailable = unavailable
        if (unavailable && event > sample.event) pendingEvent = event
    }
}

internal class PhoneFactNotice {
    private var revision = -1L
    var requestId: Long? = null
        private set

    fun accept(notice: PhoneWakeNotice) {
        if (notice.revision < revision) return
        revision = notice.revision
        requestId = notice.factsRequestId
    }
}

internal class PhoneAdvisoryWake(
    private val start: (Long, (Result<PhoneWakeNotice>) -> Unit) -> (() -> Unit),
    private val queueOwner: (() -> Unit) -> Unit,
    private val wake: (PhoneWakeNotice) -> Unit,
    private val retire: () -> Unit,
) {
    private class Pending(val revision: Long, val acceptance: Long) {
        var cancel: (() -> Unit)? = null
    }

    private var closed = false
    private var latest: Long? = null
    private var acceptance = 0L
    private var pending: Pending? = null
    private var waitingForPoll = false

    fun accepted(revision: Long): Boolean {
        if (closed || revision < 0 || latest?.let { revision < it } == true) return false
        latest = revision
        waitingForPoll = false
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
            // Independent lease ACK or a real ordinary event may re-arm.
            // Never spin retries on advisory transport failure.
        }
    }

    private fun finished(call: Pending, result: Result<PhoneWakeNotice>) {
        if (closed || pending !== call) return
        pending = null
        val current = latest ?: return
        val notice = result.getOrNull()
        if (notice != null && (notice.revision > current ||
                notice.revision == current && notice.reclaimDue)) {
            waitingForPoll = true
            wake(notice)
            // The next accepted ordinary poll will re-arm with its revision.
        } else if (acceptance != call.acceptance ||
            notice != null && notice.revision == current && (notice.idleWaitMs ?: 0L) > 0L) {
            // An actual idle timeout re-arms read-only; no ordinary full facts.
            // An intervening ordinary ACK also owns the next subscription.
            arm()
        }
        // Transport error without newer ACK: no spin. The independent
        // confirmed heartbeat or another real ordinary ACK may re-arm.
    }

    fun leaseConfirmed() {
        if (!closed && !waitingForPoll && pending == null) arm()
    }

    fun pause() {
        latest = null
        waitingForPoll = false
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
            if (reply.opt("wake_stream_v1") != true || reply.opt("facts_demand_v1") != true ||
                reply.opt("idle_events_v1") != true || reply.opt("file_routes") != true ||
                reply.opt("command_admission") != true) return null
            val freshness = reply.exactWakeNumber("command_facts_freshness_ms") ?: return null
            val wait = reply.exactWakeNumber("wake_wait_budget_ms") ?: return null
            if (freshness != 5_000L || wait != PHONE_TRANSPORT_LEASE_MS ||
                reply.exactWakeNumber("transport_lease_ms") != PHONE_TRANSPORT_LEASE_MS) return null
            return PhoneWakeProtocol(freshness, wait)
        }
    }

}

internal fun org.json.JSONObject.exactWakeNumber(key: String): Long? = when (val value = opt(key)) {
    is Int -> value.toLong().takeIf { it >= 0 }
    is Long -> value.takeIf { it >= 0 }
    else -> null
}
