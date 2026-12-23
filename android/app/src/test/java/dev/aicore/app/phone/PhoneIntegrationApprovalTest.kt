package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneIntegrationApprovalTest {
    @Test fun onlyClaimReadyOffersWithoutAnAdmittingHostCanBeNotified() {
        assertTrue(backgroundIntegrationAlertAllowed(claimReady = true, hostCanPresent = false))
        assertFalse(backgroundIntegrationAlertAllowed(claimReady = false, hostCanPresent = false))
        assertFalse(backgroundIntegrationAlertAllowed(claimReady = true, hostCanPresent = true))
    }

    @Test fun claimedProviderConsentWaitsForHostFocusAndPreparesOnce() {
        var preparations = 0
        val pending = PhoneIntegrationPreparation({ true }) { preparations++ }

        pending.onHostFocus(false)
        assertEquals(0, preparations)
        pending.onHostFocus(true)
        pending.onHostFocus(true)
        assertEquals(1, preparations)
    }

    @Test fun expiredOrWithdrawnApprovalCannotPrepareWhenFocusReturns() {
        var allowed = true
        var preparations = 0
        val pending = PhoneIntegrationPreparation({ allowed }) { preparations++ }

        pending.onHostFocus(false)
        allowed = false
        pending.onHostFocus(true)
        allowed = true
        pending.onHostFocus(true)
        assertEquals(0, preparations)
    }

    @Test fun suspendedGenerationCannotPrepareAfterReadmission() {
        val offeredGeneration = 1L
        var generation = offeredGeneration
        var ready = true
        var preparations = 0
        val pending = PhoneIntegrationPreparation({ ready && generation == offeredGeneration }) { preparations++ }
        pending.onHostFocus(false)
        generation++
        ready = false
        pending.onHostFocus(false)
        ready = true
        pending.onHostFocus(true)
        assertEquals(0, preparations)
    }
}
