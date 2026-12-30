package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class IntegrationReviewNotificationsTest {
    private class Alert(val owner: Any) {
        var retired = 0
    }

    private class Presenter {
        var posted: Alert? = null
        var offerChecks = 0
        var lookups = 0
        var presented: Any? = null

        fun refresh(owner: Any, current: Any?, offer: Any?) {
            val actual = integrationReviewToRefresh(owner, current, posted?.owner,
                { offerChecks++; offer }, {
                    val original = posted
                    posted = null
                    if (original != null) original.retired++
                }) ?: return
            // The actual presenter obtains NotificationManager only here.
            lookups++
            presented = actual
        }
    }

    @Test fun idleCurrentOwnerNeverLooksUpServices() {
        val owner = Any()
        val presenter = Presenter()
        repeat(7200) { presenter.refresh(owner, owner, null) }
        assertEquals(7200, presenter.offerChecks)
        assertEquals(0, presenter.lookups)
        assertNull(presenter.posted)
    }

    @Test fun staleOwnerCannotRetireSuccessorOrEvenReadItsOffer() {
        val stale = Any()
        val current = Any()
        val presenter = Presenter()
        val posted = Alert(current)
        presenter.posted = posted
        presenter.refresh(stale, current, Any())
        assertEquals(0, presenter.offerChecks)
        assertEquals(0, presenter.lookups)
        assertSame(posted, presenter.posted)
        assertEquals(0, posted.retired)
    }

    @Test fun originalAlertRetiresExactlyOnceAfterOwnerReplacement() {
        val old = Any()
        val current = Any()
        val presenter = Presenter()
        val posted = Alert(old)
        presenter.posted = posted
        repeat(2) { presenter.refresh(old, current, null) }
        assertNull(presenter.posted)
        assertEquals(1, posted.retired)
        assertEquals(1, presenter.offerChecks)
        assertEquals(0, presenter.lookups)
    }

    @Test fun realOfferContinuesIntoNormalPresenterAndThenClears() {
        val owner = Any()
        val offer = Any()
        val presenter = Presenter()
        presenter.refresh(owner, owner, offer)
        assertSame(offer, presenter.presented)
        assertEquals(1, presenter.lookups)
        val posted = Alert(owner)
        presenter.posted = posted
        presenter.refresh(owner, owner, null)
        assertEquals(1, presenter.lookups)
        assertEquals(1, posted.retired)
        assertNull(presenter.posted)
    }
}
