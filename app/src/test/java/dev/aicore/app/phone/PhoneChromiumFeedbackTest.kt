package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneChromiumFeedbackTest {
    @Test fun unavailableAndCheckingAttemptsExplainWithoutChangingTheDraftOrQueryingPackages() {
        for (checking in listOf(false, true)) {
            var selected = "built-in"
            val feedback = mutableListOf<PhoneChromiumFeedback>()
            assertFalse(requestPhoneChromiumCandidates<String>(
                inputAllowed = true, accessAvailable = false, accessChecking = checking,
                candidates = { error("No package query is needed without access") },
                unavailable = feedback::add,
                available = { selected = "chromium" },
            ))
            assertEquals("built-in", selected)
            assertEquals(listOf(if (checking) PhoneChromiumFeedback.CHECKING else PhoneChromiumFeedback.ACCESS_REQUIRED), feedback)
        }
    }

    @Test fun backgroundOrBusyInputCannotSelectOrDisplayFeedback() {
        for (access in listOf(false, true)) {
            assertFalse(requestPhoneChromiumCandidates<String>(
                inputAllowed = false, accessAvailable = access, accessChecking = false,
                candidates = { error("Inactive input must not query packages") },
                unavailable = { error("Inactive input must not display feedback") },
                available = { error("Inactive input must not select") },
            ))
        }
    }

    @Test fun anEmptyInventoryExplainsItselfAndKeepsTheSavedSelection() {
        var selected = "saved.chromium"
        val feedback = mutableListOf<PhoneChromiumFeedback>()
        assertFalse(requestPhoneChromiumCandidates(
            inputAllowed = true, accessAvailable = true, accessChecking = false,
            candidates = { emptyList<String>() }, unavailable = feedback::add,
            available = { selected = it.first() },
        ))
        assertEquals("saved.chromium", selected)
        assertEquals(listOf(PhoneChromiumFeedback.NO_BROWSER), feedback)
    }

    @Test fun returningAccessDoesNotSelectUntilAnotherAdmittedRequestAndLossBlocksTheNextRequest() {
        var access = false
        var selected = "built-in"
        var selections = 0
        val feedback = mutableListOf<PhoneChromiumFeedback>()
        fun request() = requestPhoneChromiumCandidates(
            inputAllowed = true, accessAvailable = access, accessChecking = false,
            candidates = { listOf("installed.chromium") }, unavailable = feedback::add,
            available = { selected = it.single(); selections++ },
        )
        assertFalse(request())
        access = true
        assertEquals("built-in", selected)
        assertTrue(request())
        assertEquals("installed.chromium", selected)
        access = false
        assertFalse(request())
        assertEquals(1, selections)
        assertEquals(listOf(PhoneChromiumFeedback.ACCESS_REQUIRED, PhoneChromiumFeedback.ACCESS_REQUIRED), feedback)
    }

    @Test fun aValidCachedGrantIsNotRevokedByAnInFlightRefresh() {
        val installed = listOf("first.chromium", "second.chromium")
        var offered = emptyList<String>()
        assertTrue(requestPhoneChromiumCandidates(
            inputAllowed = true, accessAvailable = true, accessChecking = true,
            candidates = { installed }, unavailable = { error("A refresh is not a denial") },
            available = { offered = it },
        ))
        assertEquals(installed, offered)
    }
}
