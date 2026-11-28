package dev.aicore.app.phone

/** Main-thread poll admission and offer identity; no approval decision is made here. */
internal class PhoneOAuthConsentPoll<P : Any> {
    class Ticket<P : Any> internal constructor(internal val host: P, internal val epoch: Long)
    private var host: P? = null
    private var epoch = 0L
    private var running: Ticket<P>? = null
    var nextAt: Long = 0
        private set
    var offer: PendingOAuthConsent? = null
        private set

    fun begin(presentation: P, now: Long): Ticket<P>? {
        if (host !== presentation) { host = presentation; epoch++; offer = null }
        if (running != null || now < nextAt) return null
        return Ticket(presentation, epoch).also { running = it; nextAt = now + 2_000 }
    }

    fun complete(ticket: Ticket<P>, requests: List<PendingOAuthConsent>, now: Long): Boolean {
        if (running !== ticket) return false
        running = null
        if (host !== ticket.host || epoch != ticket.epoch) return false
        val live = requests.filter { !it.lease.closed.get() && it.expiresAtElapsedRealtimeMillis > now }
        val previous = offer
        offer = previous?.takeIf { old -> old.expiresAtElapsedRealtimeMillis > now && live.any {
            it.lease === old.lease && it.transaction == old.transaction && it.capability == old.capability && it.session == old.session
        } } ?: live.firstOrNull()
        return true
    }

    fun canRespond(presentation: P, consent: PendingOAuthConsent, now: Long): Boolean =
        host === presentation && offer === consent && !consent.lease.closed.get() && consent.expiresAtElapsedRealtimeMillis > now

    fun invalidate() {
        host = null
        epoch++
        offer = null
        // Keep the actual in-flight reservation until its completion is discarded.
    }
}
