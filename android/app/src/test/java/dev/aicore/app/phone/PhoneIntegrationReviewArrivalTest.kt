package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneIntegrationReviewArrivalTest {
    // Equal IDs can still represent different owners or offers.
    private data class Entry(val id: String)
    private val owner = Entry("session")
    private val a = Entry("offer")
    private val b = a.copy()
    private val reviewA = IntegrationReviewTarget(owner, a)
    private val reviewB = IntegrationReviewTarget(owner, b)
    private val arrival = IntegrationReviewArrival<Entry, Entry>()

    private fun present(
        offer: Entry, session: Entry = owner, focused: Boolean = true, ready: Boolean = true,
        entry: IntegrationReviewArrival<Entry, Entry> = arrival,
    ): Pair<Entry?, Entry?> {
        var result: Pair<Entry?, Entry?>? = null
        entry.present(session, offer, focused, { _, _ -> ready }) { admitted, reviewed ->
            result = admitted to reviewed
        }
        return checkNotNull(result)
    }

    @Test fun verifiedTapChecksFocusOwnerOfferAndReadinessAtPresentation() {
        arrival.receive(true, "A") { reviewA }
        assertNull(present(a, focused = false).first)
        assertNull(present(a, session = owner.copy()).first)
        assertNull(present(b).first)
        assertNull(present(a, ready = false).first)
        val admitted = present(a)
        assertSame(owner, admitted.first)
        assertSame(a, admitted.second)
    }

    @Test fun replacementWhileWaitingForFocusStaysBlockedUntilIndependentOrdinaryReturn() {
        arrival.receive(true, "A") { reviewA }
        assertNull(present(a, focused = false).first)
        arrival.userLeaving()
        arrival.stopped(changingConfigurations = false)
        arrival.resume()
        assertNull(present(b).first)

        arrival.resume() // A transient pause/focus change is still the same arrival.
        assertNull(present(b).first)
        arrival.userLeaving()
        arrival.stopped(changingConfigurations = false)
        arrival.childReturned()
        arrival.resume()
        assertNull(present(b).first)

        arrival.userLeaving()
        arrival.stopped(changingConfigurations = false)
        arrival.resume()
        val ordinary = present(b)
        assertFalse(arrival.marked)
        assertSame(owner, ordinary.first)
        assertNull(ordinary.second)
    }

    @Test fun genuineTapBReplacesStaleAAndOrdinaryLaunchCarriesNoReviewGesture() {
        arrival.receive(true, "A") { null }
        assertNull(present(b).first)
        arrival.userLeaving()
        arrival.stopped(changingConfigurations = false)
        arrival.receive(true, "B") {
            assertEquals("B", it)
            reviewB
        }
        arrival.resume()
        assertNull(present(a).first)
        assertSame(b, present(b).second)
        arrival.receive(false, "B") { error("ordinary launch redeemed a ticket") }
        val ordinary = present(b)
        assertSame(owner, ordinary.first)
        assertNull(ordinary.second)
    }

    @Test fun successorOnScreenGetsItsOwnReviewWhetherTapAWasStaleOrReviewed() {
        fun shouldAlert(offer: Entry) =
            backgroundIntegrationAlertAllowed(claimReady = true, hostCanPresent = arrival.canPresent(owner, offer))

        for (verifiedA in listOf(null, reviewA)) {
            arrival.receive(true, "A") { verifiedA }
            if (verifiedA != null) {
                assertFalse(shouldAlert(a))
                assertSame(a, present(a).second)
            }
            assertTrue(shouldAlert(b))
            assertNull(present(b).first)
            assertTrue(shouldAlert(b))
            arrival.receive(true, "forged B") { null }
            assertTrue(shouldAlert(b))
            assertNull(present(b).first)

            arrival.receive(true, "B") { reviewB }
            assertFalse(shouldAlert(b))
            assertSame(b, present(b).second)
            assertNull(present(a).first)
        }

        arrival.receive(false, null) { error("ordinary launch redeemed a ticket") }
        assertFalse(shouldAlert(b))
        val ordinary = present(b)
        assertSame(owner, ordinary.first)
        assertNull(ordinary.second)
    }

    @Test fun rejectedMissingAndReplayedTicketsCannotReuseAPreviousGrant() {
        arrival.receive(true, "A") { reviewA }
        for (ticket in listOf("A", "unknown", null)) {
            arrival.receive(true, ticket) { null }
            assertTrue(arrival.marked)
            assertNull(present(a).first)
            assertNull(present(b).first)
        }
    }

    @Test fun recreationKeepsExactRetainedGrantButSavedStateAloneOnlyRestricts() {
        arrival.receive(true, "A") { reviewA }
        assertSame(a, present(a).second)
        arrival.userLeaving()
        arrival.stopped(changingConfigurations = true)
        arrival.resume()
        assertTrue(arrival.marked)
        for (inboundMarked in listOf(true, false)) {
            val recreated = IntegrationReviewArrival<Entry, Entry>()
            val ticket = if (inboundMarked) "A" else null
            recreated.restore(inboundMarked, ticket, true, "A", arrival) { error("redeemed twice") }
            assertSame(a, present(a, entry = recreated).second)
            assertNull(present(b, entry = recreated).first)
            recreated.restore(inboundMarked, ticket, false, null, arrival) { error("lost retained grant") }
            assertSame(a, present(a, entry = recreated).second)
            recreated.restore(inboundMarked, ticket, true, "A", null) { error("restored a grant from disk") }
            assertTrue(recreated.marked)
            assertNull(present(a, entry = recreated).first)
            assertNull(present(b, entry = recreated).first)
        }
    }

    @Test fun differentMarkedTicketAtRecreationMustBeRedeemedIndependently() {
        arrival.receive(true, "A") { reviewA }
        val recreated = IntegrationReviewArrival<Entry, Entry>()
        recreated.restore(true, "B", true, "A", arrival) { null }
        assertNull(present(a, entry = recreated).first)
        assertNull(present(b, entry = recreated).first)
        recreated.restore(true, "B", true, "A", arrival) { reviewB }
        assertSame(b, present(b, entry = recreated).second)
    }
}
