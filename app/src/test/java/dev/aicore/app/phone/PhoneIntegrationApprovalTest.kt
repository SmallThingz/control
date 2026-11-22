package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneIntegrationApprovalTest {
    @Test fun acceptedPromptWaitsForHostFocusAndPreparesOnce() {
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

    @Test fun transientFocusLossLeavesTheSameResponseEligibleForOneClick() {
        val responses = PhoneIntegrationAgentResponse()
        var clicks = 0
        responses.dispatch("approval", 1, 1) { false }
        responses.dispatch("approval", 1, 1) {
            clicks++
            true
        }
        responses.dispatch("approval", 1, 1) {
            clicks++
            true
        }

        assertEquals(1, clicks)
    }

    @Test fun delayedResponseFromBeforeSuspensionDoesNotClickAfterResume() {
        val responses = PhoneIntegrationAgentResponse()
        val decisions = mutableListOf<String>()

        responses.dispatch("approval", 1, 3) {
            decisions += "accept"
            true
        }
        responses.dispatch("approval", 3, 3) {
            decisions += "reject"
            true
        }
        assertEquals(listOf("reject"), decisions)
    }
}
