package dev.aicore.app.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AdbSetupOffersTest {
    @Test fun anOfferAcceptsOneExactUnexpiredClaim() {
        val offers = AdbSetupOffers()
        val active = offer("aaaabbbbccccdddd", expiresAt = 300)
        offers.arm(active)

        assertNull(offers.claim("/prepare/${active.code}/", 200))
        assertSame(active, offers.claim("/prepare/${active.code}", 299))
        offers.finishRead(active)
        assertNull(offers.claim("/prepare/${active.code}", 299))
        assertFalse(offers.isActive(active, 300))
    }

    @Test fun stoppedAndPriorGenerationsCannotClaimARearmedOffer() {
        val offers = AdbSetupOffers()
        val prior = offer("aaaabbbbccccdddd", expiresAt = 300)
        val current = offer("eeeeffff00001111", expiresAt = 400)
        offers.arm(prior)
        assertSame(prior, offers.claim("/prepare/${prior.code}", 100))
        offers.stop(prior)
        assertFalse(offers.isActive(prior, 100))

        offers.arm(current)
        assertNull(offers.claim("/prepare/${current.code}", 150)) // Prior reader is closing.
        offers.finishRead(prior)
        offers.stop(prior)
        assertNull(offers.claim("/prepare/${prior.code}", 150))
        assertSame(current, offers.claim("/prepare/${current.code}", 150))
    }

    @Test fun anExpiredOfferDoesNotOpenAPipe() {
        val offers = AdbSetupOffers()
        val active = offer("aaaabbbbccccdddd", expiresAt = 300)
        offers.arm(active)

        assertNull(offers.claim("/prepare/${active.code}", 300))
    }

    private fun offer(code: String, expiresAt: Long) = AdbSetupOffers.Offer(code, expiresAt) { _, _ -> }
}
