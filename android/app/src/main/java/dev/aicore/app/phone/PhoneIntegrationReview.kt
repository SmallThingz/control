package dev.aicore.app.phone

internal class IntegrationReviewTarget<S : Any, O : Any>(val session: S, val offer: O)
internal typealias PhoneIntegrationReview = IntegrationReviewTarget<PhoneSession, PhoneIntegrationOffer>

/** Main-thread admission for one delivery to PhoneActivity. Only the presenter can redeem a ticket. */
internal class IntegrationReviewArrival<S : Any, O : Any> {
    var marked = false
        private set
    var ticket: String? = null
        private set
    var target: IntegrationReviewTarget<S, O>? = null
        private set

    private var reachedFocus = false
    private var userLeft = false
    private var ordinaryReturn = false

    fun receive(marked: Boolean, ticket: String?, take: (String?) -> IntegrationReviewTarget<S, O>?) {
        this.marked = marked
        this.ticket = if (marked) ticket else null
        target = null
        reachedFocus = false
        userLeft = false
        ordinaryReturn = false
        if (marked && ticket != null) target = take(ticket)
    }

    /** Saved state can restore a restriction. Only retained process memory can restore its grant. */
    fun restore(markedIntent: Boolean, intentTicket: String?, savedMarked: Boolean, savedTicket: String?,
                retained: IntegrationReviewArrival<S, O>?, take: (String?) -> IntegrationReviewTarget<S, O>?) {
        val previousTicket = if (savedMarked) savedTicket else retained?.ticket
        if ((savedMarked || retained?.marked == true) && (!markedIntent || intentTicket == previousTicket)) {
            receive(true, previousTicket) { null }
            target = retained?.takeIf { it.marked && it.ticket == previousTicket }?.target
        } else {
            receive(markedIntent, intentTicket, take)
        }
    }

    fun canPresent(session: S, offer: O): Boolean =
        !marked || target?.let { it.session === session && it.offer === offer } == true

    fun present(session: S?, offer: O?, focused: Boolean, available: (S, O) -> Boolean,
                refresh: (S?, O?) -> Unit) {
        if (!marked) {
            refresh(session, null)
            return
        }
        if (focused) reachedFocus = true
        if (focused && session != null && offer != null && canPresent(session, offer) && available(session, offer)) {
            refresh(session, offer)
        } else {
            refresh(null, null)
        }
    }

    fun userLeaving() { userLeft = reachedFocus }

    fun stopped(changingConfigurations: Boolean) {
        ordinaryReturn = userLeft && !changingConfigurations
        userLeft = false
    }

    fun childReturned() {
        ordinaryReturn = false
        userLeft = false
    }

    fun resume() {
        if (ordinaryReturn) receive(false, null) { null }
        userLeft = false
    }
}
