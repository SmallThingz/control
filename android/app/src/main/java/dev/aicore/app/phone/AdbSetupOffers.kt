package dev.aicore.app.phone

/** One foreground offer and at most one pipe reader, including during cancellation. */
internal class AdbSetupOffers {
    class Offer(
        val code: String,
        val expiresAt: Long,
        val complete: (Offer, McpBearer?) -> Unit,
    )

    private var active: Offer? = null
    private var claimed = false
    private var reading: Offer? = null

    @Synchronized fun arm(offer: Offer) {
        active = offer
        claimed = false
    }

    @Synchronized fun isActive(offer: Offer, now: Long) = active === offer && now < offer.expiresAt

    @Synchronized fun claim(path: String?, now: Long): Offer? {
        val offer = active ?: return null
        if (reading != null || claimed || now >= offer.expiresAt || path != "/prepare/${offer.code}") return null
        claimed = true
        reading = offer
        return offer
    }

    @Synchronized fun stop(offer: Offer) {
        if (active === offer) active = null
    }

    @Synchronized fun finishRead(offer: Offer) {
        if (reading === offer) reading = null
    }
}
