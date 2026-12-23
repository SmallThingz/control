package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class UiFactPolicyTest {
    @Test fun integrationScopeUsesOneCompactSummary() {
        assertEquals("Full access", ControlAccess.Scope.MANAGE.accessSummary)
        assertEquals(listOf(ControlAccess.Scope.MANAGE), ControlAccess.Scope.entries)
    }

    @Test fun actionableReasonReplacesGenericFailureInsteadOfBeingAppended() {
        assertEquals("HTTP 403", uiFailureReason(IOException("HTTP 403"), "Could not download catalog."))
        assertEquals("Could not save access.", uiFailureReason(IllegalStateException("Check failed."), "Could not save access."))
        assertEquals("Invalid catalog.", uiFailureReason(IllegalArgumentException("Failed requirement."), "Invalid catalog."))
        assertEquals("Could not load apps.", uiFailureReason(IOException("  "), "Could not load apps."))
    }

    @Test fun permissionRowsOwnGrantSummaryButTransportAndVerificationErrorsSurvive() {
        assertNull(setupNotice("Permissions enabled."))
        assertNull(setupNotice("Some permissions need manual approval."))
        assertNull(setupNotice(null))
        for (reason in listOf("Shizuku disconnected. Recheck permissions.",
            "Setup timed out. Recheck permissions.", "Could not verify setup. Recheck permissions.")) {
            assertEquals(reason, setupNotice(reason))
        }
    }

    @Test fun recordedAutomationResultIsOnlyShownOnItsCard() {
        val result = AutomationResult(100L, "Setting applied.")
        assertNull(automationResultNotice(result, listOf(result.copy())))
    }

    @Test fun unsavedOrDifferentRunResultStillHasOneNotice() {
        val prior = AutomationResult(100L, "Setting applied.")
        val next = AutomationResult(101L, "Setting applied.")
        val unsaved = next.copy(message = "Setting applied. The result could not be saved.")
        assertEquals(next.message, automationResultNotice(next, listOf(prior)))
        assertEquals(unsaved.message, automationResultNotice(unsaved, listOf(next)))
        assertEquals(unsaved.message, automationResultNotice(unsaved, emptyList()))
    }

    @Test fun integrationFallbackIdentityRetainsUidAndCertificateWithoutPackageRepeat() {
        val caller = ControlAccess.Caller(12345, "app.example.client", "1234567890abcdef")
        val identity = caller.reviewIdentity(includePackage = false)
        assertFalse(identity.contains(caller.packageName))
        assertTrue(identity.contains("Android UID 12345"))
        assertTrue(identity.contains("Signing certificate SHA-256"))
        assertTrue(identity.contains("12345678 90abcdef"))
        assertTrue(caller.reviewIdentity().startsWith("app.example.client\n"))
    }
}
