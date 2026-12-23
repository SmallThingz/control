package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSettingsIntegrationConsentTest {
    @Test fun offIsImmediateAndStaleDiscoveryCannotRestoreItBeforeOrAfterFailure() {
        val consent = SettingsIntegrationConsentState()
        assertTrue(consent.displayed("provider", true, "installation-A"))
        consent.disable("provider", "installation-A")
        assertFalse(consent.displayed("provider", true, "installation-A"))
        assertTrue(consent.isDisabling("provider", "installation-A"))
        // A failed revoke uses the same completion path: no rollback of the local OFF choice.
        assertTrue(consent.finishDisable("provider", "installation-A"))
        assertFalse(consent.isDisabling("provider", "installation-A"))
        assertFalse(consent.displayed("provider", true, "installation-A"))
        assertEquals(emptyMap<String, Boolean>(), consent.retainDraft().choices)
    }

    @Test fun explicitCommittedEnableRemovesTheLocalOffOverrideForTheSameInstallation() {
        val consent = SettingsIntegrationConsentState()
        consent.disable("provider", "installation-A")
        consent.finishDisable("provider", "installation-A")
        assertEquals(SettingsConsentResult.VERIFY, settingsConsentResult(101, 101, true, false))
        assertFalse(consent.displayed("provider", true, "installation-A"))
        consent.committedEnable("provider", "installation-B")
        assertFalse(consent.displayed("provider", true, "installation-A"))
        consent.committedEnable("provider", "installation-A")
        assertTrue(consent.displayed("provider", true, "installation-A"))
        // Clearing the override does not itself invent a saved grant.
        assertFalse(consent.displayed("provider", false, "installation-A"))
        assertTrue(consent.retainDraft().approvedIdentities.isEmpty())
    }

    @Test fun settledOffThenFreshMcpEnableShowsOnAndCanBeRevokedAgain() {
        val consent = SettingsIntegrationConsentState()
        val enabled = mapOf("provider" to "installation-A")
        consent.disable("provider", "installation-A")
        assertTrue(consent.finishDisable("provider", "installation-A"))
        assertTrue(consent.reconcileDiscovery(consent.discoveryRevision(), emptyMap()))
        assertFalse(consent.displayed("provider", false, "installation-A"))

        // MCP has independently verified and persisted ON for the same installation.
        val afterSettlement = consent.discoveryRevision()
        assertTrue(consent.reconcileDiscovery(afterSettlement, enabled))
        assertTrue(consent.displayed("provider", true, "installation-A"))
        consent.disable("provider", "installation-A")
        assertFalse(consent.displayed("provider", true, "installation-A"))
        assertTrue(consent.isDisabling("provider", "installation-A"))
        assertFalse(consent.reconcileDiscovery(afterSettlement, enabled))
        assertFalse(consent.displayed("provider", true, "installation-A"))
    }

    @Test fun snapshotsFromBeforeOffOrDuringRevocationCannotClearOffAfterSettlement() {
        val consent = SettingsIntegrationConsentState()
        val enabled = mapOf("provider" to "installation-A")
        val beforeOff = consent.discoveryRevision()
        consent.disable("provider", "installation-A")
        val duringOff = consent.discoveryRevision()
        assertFalse(consent.reconcileDiscovery(beforeOff, enabled))
        assertTrue(consent.reconcileDiscovery(duringOff, enabled))
        assertFalse(consent.displayed("provider", true, "installation-A"))

        consent.finishDisable("provider", "installation-A")
        // These delayed reads must stay rejected even if Settings cannot refresh while unfocused.
        assertFalse(consent.reconcileDiscovery(beforeOff, enabled))
        assertFalse(consent.reconcileDiscovery(duringOff, enabled))
        assertFalse(consent.displayed("provider", true, "installation-A"))
        assertTrue(consent.reconcileDiscovery(consent.discoveryRevision(), emptyMap()))
        assertFalse(consent.displayed("provider", true, "installation-A"))
    }

    @Test fun freshDiscoveryDoesNotClearAnotherInstallationsOffOverride() {
        val consent = SettingsIntegrationConsentState()
        consent.disable("provider", "installation-A")
        consent.finishDisable("provider", "installation-A")
        assertTrue(consent.reconcileDiscovery(consent.discoveryRevision(), mapOf("provider" to "installation-B")))
        assertFalse(consent.displayed("provider", true, "installation-A"))
    }

    @Test fun oldInstallationCompletionCannotReleaseNewInstallationRevocation() {
        val consent = SettingsIntegrationConsentState()
        consent.disable("provider", "installation-A")
        assertFalse(consent.isDisabling("provider", "installation-B"))
        assertFalse(consent.displayed("provider", false, "installation-B"))
        consent.disable("provider", "installation-B")
        assertFalse(consent.finishDisable("provider", "installation-A"))
        assertTrue(consent.isDisabling("provider", "installation-B"))
        assertTrue(consent.finishDisable("provider", "installation-B"))
        assertFalse(consent.displayed("provider", true, "installation-B"))
        assertFalse(consent.displayed("provider", true, null))
    }

    @Test fun recreationDropsLegacyBooleanAndIdentityApprovalsWithoutChangingSavedState() {
        val recreated = SettingsIntegrationConsentState()
        recreated.restoreDraft(RetainedSettingsIntegrationConsent(
            mapOf("boolean" to true, "approved" to true, "disabled" to false),
            mapOf("approved" to "installation-A"),
        ))
        assertFalse(recreated.displayed("boolean", false, "installation-A"))
        assertFalse(recreated.displayed("approved", false, "installation-A"))
        assertFalse(recreated.displayed("approved", false, "installation-B"))
        assertTrue(recreated.displayed("disabled", true, "installation-A"))
        assertEquals(RetainedSettingsIntegrationConsent(emptyMap(), emptyMap()), recreated.retainDraft())
    }

    @Test fun compatibilityRestoreDoesNotUndoAnImmediateOffChoice() {
        val consent = SettingsIntegrationConsentState()
        consent.disable("provider", "installation-A")
        consent.restoreDraft(RetainedSettingsIntegrationConsent(
            mapOf("provider" to true), mapOf("provider" to "installation-A"),
        ))
        assertFalse(consent.displayed("provider", true, "installation-A"))
        assertTrue(consent.isDisabling("provider", "installation-A"))
    }

    @Test fun canceledAndStaleActivityResultsNeverAdmitVerification() {
        assertEquals(SettingsConsentResult.CANCEL, settingsConsentResult(101, 101, true, true))
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(102, 101, true, false))
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(101, 101, false, false))
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(null, 101, true, false))
    }

    @Test fun recreatedOwnerReportsOldConsentResultAsRetryWithoutCreatingAGrant() {
        val oldRequest = PhoneProviderConsentRequestCodes.settings(1)
        val recreated = SettingsIntegrationConsentState()
        assertTrue(settingsConsentNeedsRetry(null, oldRequest, closed = false))
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(null, oldRequest, false, false))
        assertFalse(recreated.displayed("provider", false, "installation-A"))
        assertEquals(RetainedSettingsIntegrationConsent(emptyMap(), emptyMap()), recreated.retainDraft())
        assertFalse(settingsConsentNeedsRetry(null, oldRequest, closed = true))
        assertFalse(settingsConsentNeedsRetry(null, PhoneProviderConsentRequestCodes.approval(1), closed = false))
    }

    @Test fun oldConsentResultDoesNotVerifyOrCancelAReplacementAttempt() {
        val oldRequest = PhoneProviderConsentRequestCodes.settings(1)
        val currentRequest = PhoneProviderConsentRequestCodes.settings(2)
        assertTrue(settingsConsentNeedsRetry(currentRequest, oldRequest, closed = false))
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(currentRequest, oldRequest, true, true))
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(currentRequest, oldRequest, true, false))
        assertFalse(settingsConsentNeedsRetry(currentRequest, currentRequest, closed = false))
        assertEquals(SettingsConsentResult.VERIFY, settingsConsentResult(currentRequest, currentRequest, true, false))
    }

    @Test fun focusLossCloseOrCancellationBeforeClaimPreventsAQueuedEnableWrite() {
        val admission = SettingsIntegrationEnableAdmission()
        assertTrue(admission.isAdmitted())
        assertTrue(admission.retire())
        assertFalse(admission.isAdmitted())
        assertFalse(admission.claimWrite())
        assertTrue(admission.retire())
        assertFalse(admission.claimWrite())
    }

    @Test fun claimedWriteSettlesDespiteLateWithdrawalAndCannotBeClaimedAgain() {
        val original = SettingsIntegrationEnableAdmission()
        assertTrue(original.claimWrite())
        assertFalse(original.isAdmitted())
        assertFalse(original.claimWrite())
        assertFalse(original.retire())
        val replacement = SettingsIntegrationEnableAdmission()
        assertTrue(replacement.isAdmitted())
        assertFalse(original.claimWrite())
        assertTrue(replacement.claimWrite())
    }
}
