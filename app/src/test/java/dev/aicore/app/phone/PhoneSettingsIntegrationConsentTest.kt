package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSettingsIntegrationConsentTest {
    @Test fun retainedApprovalNeverChecksSameIdReplacementAndRefreshRetiresOldProof() {
        val original = SettingsIntegrationConsentDraft()
        original.approvedEnable("provider", false, "installation-A")
        val recreated = SettingsIntegrationConsentDraft()
        recreated.restore(original.retain())
        assertFalse(recreated.displayedForInstallation("provider", false, null))
        assertTrue(recreated.displayedForInstallation("provider", false, "installation-A"))
        // A new installation at the same component is OFF even before refresh pruning runs.
        assertFalse(recreated.displayedForInstallation("provider", false, "installation-B"))
        assertNull(recreated.changesForInstallations(mapOf("provider" to false), mapOf("provider" to "installation-B")))
        assertTrue(recreated.reconcileInstallations(mapOf("provider" to "installation-B")))
        assertFalse(recreated.isDirty)
        assertTrue(recreated.retain().approvedIdentities.isEmpty())
        assertFalse(recreated.displayedForInstallation("provider", false, "installation-A"))
        recreated.approvedEnable("provider", false, "installation-B")
        assertTrue(recreated.displayedForInstallation("provider", false, "installation-B"))
        assertFalse(recreated.reconcileInstallations(mapOf("provider" to "installation-B")))
        assertTrue(recreated.reconcileInstallations(emptyMap()))
        assertFalse(recreated.displayedForInstallation("provider", false, "installation-B"))
    }

    @Test fun requestAndPositiveActivityResultDoNotCheckTheSwitchOrCreateAnApplyDraft() {
        val draft = SettingsIntegrationConsentDraft()
        assertFalse(draft.edit("provider", saved = false, enabled = true))
        assertEquals(SettingsConsentResult.VERIFY, settingsConsentResult(101, 101, true, false))
        // RESULT_OK means verify the target's grant, not record an approval.
        assertFalse(draft.displayed("provider", false))
        assertFalse(draft.isDirty)
        assertEquals(emptyMap<String, String?>(), draft.changes(mapOf("provider" to false)))
    }

    @Test fun onlyVerifiedIdentityProducesAPendingEnableAndUndoRemovesItsProof() {
        val draft = SettingsIntegrationConsentDraft()
        assertTrue(draft.approvedEnable("provider", false, "verified-installation"))
        assertTrue(draft.displayed("provider", false))
        assertEquals(mapOf("provider" to "verified-installation"), draft.changes(mapOf("provider" to false)))
        assertTrue(draft.edit("provider", false, false))
        assertFalse(draft.isDirty)
        assertTrue(draft.retain().approvedIdentities.isEmpty())
        assertFalse(draft.edit("provider", false, true))
        assertFalse(draft.displayed("provider", false))
    }

    @Test fun deniedOrCanceledAttemptStaysOffWithoutDiscardingAnotherApprovedEdit() {
        val draft = SettingsIntegrationConsentDraft()
        draft.approvedEnable("other", false, "verified-other")
        draft.edit("denied", false, true)
        assertEquals(SettingsConsentResult.CANCEL, settingsConsentResult(101, 101, true, true))
        draft.rejectEnable("denied")
        assertFalse(draft.displayed("denied", false))
        assertEquals(mapOf("other" to "verified-other"),
            draft.changes(mapOf("other" to false, "denied" to false)))
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(102, 101, true, false))
        assertFalse(draft.displayed("denied", false))
    }

    @Test fun failedApplyRecheckRemovesApprovedEnablesButPreservesPendingDisables() {
        val draft = SettingsIntegrationConsentDraft()
        draft.approvedEnable("revoked", false, "old-approved-installation")
        draft.edit("disabled", true, false)
        assertTrue(draft.rejectEnable("revoked"))
        assertFalse(draft.displayed("revoked", false))
        assertFalse(draft.displayed("disabled", true))
        assertEquals(mapOf("disabled" to null), draft.changes(mapOf("revoked" to false, "disabled" to true)))
    }

    @Test fun retainedBooleanAloneCannotAuthorizeAnEnableAndMissingProviderBlocksApply() {
        val draft = SettingsIntegrationConsentDraft()
        draft.restore(RetainedSettingsIntegrationConsent(
            mapOf("unverified" to true, "blank" to true, "disabled" to false), mapOf("blank" to " ")))
        assertFalse(draft.displayed("unverified", false))
        assertFalse(draft.displayed("blank", false))
        assertFalse(draft.displayed("disabled", true))
        assertNull(draft.changes(emptyMap()))
    }

    @Test fun recreationRetainsVerifiedInstallationForRecheckWithoutSavingTheOptIn() {
        val first = SettingsIntegrationConsentDraft()
        first.approvedEnable("provider", false, "verified-installation")
        val retained = first.retain()
        first.clear()
        val replacement = SettingsIntegrationConsentDraft()
        replacement.restore(retained)
        assertTrue(replacement.displayed("provider", false))
        assertEquals(mapOf("provider" to "verified-installation"), replacement.changes(mapOf("provider" to false)))
        // Snapshot is independent; clear/reject cannot mutate a previous Activity's retained maps.
        replacement.rejectEnable("provider")
        assertEquals(mapOf("provider" to true), retained.choices)
        assertEquals(mapOf("provider" to "verified-installation"), retained.approvedIdentities)
    }

    @Test fun undoOfAPendingDisableReturnsToSavedOptInWithoutInventingAnotherGrant() {
        val draft = SettingsIntegrationConsentDraft()
        assertTrue(draft.edit("saved", true, false))
        assertTrue(draft.edit("saved", true, true))
        assertFalse(draft.isDirty)
        assertTrue(draft.retain().approvedIdentities.isEmpty())
        assertTrue(draft.displayed("saved", true))
    }
}
