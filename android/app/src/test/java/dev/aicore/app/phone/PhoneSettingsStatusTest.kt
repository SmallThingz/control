package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSettingsStatusTest {
    private val discardWarning = "Discard this draft?"
    private val integrationFailure = "Some integration changes are pending."
    private val applyFailure = "Settings could not be saved."

    private fun afterInteraction(current: CharSequence, draftChanged: Boolean = true): CharSequence =
        if (shouldClearSettingsDraftStatus(current, discardWarning, integrationFailure,
                applyFailure, draftChanged)) "" else current

    @Test fun undoAfterRepeatedDeniedApplyClearsTheSummaryWithoutCommittingOptIns() {
        val saved = mapOf("plain" to false, "missing" to false, "long" to false)
        val draft = SettingsIntegrationDraft()
        val verified = SettingsIntegrationVerification()
        assertTrue(draft.edit("long", saved.getValue("long"), true))
        var status: CharSequence = ""
        repeat(2) {
            assertNull(verified.finish(success = false)) // No verified opt-ins to commit after Deny.
            status = integrationFailure
            assertTrue(draft.isDirty)
            assertEquals(integrationFailure, status)
            assertEquals(mapOf("long" to true), draft.retain())
        }

        draft.clear() // Normal Undo discards the local draft, not the provider's denial.
        status = afterInteraction(status)
        assertEquals("", status)
        assertFalse(draft.isDirty)
        saved.forEach { (id, enabled) -> assertFalse(draft.displayed(id, enabled)) }
        assertEquals(mapOf("plain" to false, "missing" to false, "long" to false), saved)
    }

    @Test fun editingAfterEitherApplyFailureClearsOnlyTheOutdatedSummary() {
        for (failure in listOf(integrationFailure, applyFailure)) {
            val draft = SettingsIntegrationDraft()
            assertTrue(draft.edit("plain", saved = false, enabled = true))
            assertEquals("", afterInteraction(StringBuilder(failure)))
            assertEquals(mapOf("plain" to true), draft.retain())
            assertTrue(draft.isDirty) // Clearing feedback does not apply or discard the edit.
        }
    }

    @Test fun aNewSaveFailureRemainsVisibleUntilTheDraftChangesAgain() {
        var status: CharSequence = ""
        val first = SettingsApplyOperation()
        first.attach(this) { saved -> if (!saved) status = applyFailure }
        first.finish(false)
        assertEquals(applyFailure, status)
        assertSame(status, afterInteraction(status, draftChanged = false))

        status = afterInteraction(status) // Edit or Undo invalidates this attempt's summary.
        assertEquals("", status)
        val next = SettingsApplyOperation()
        next.attach(this) { saved -> if (!saved) status = applyFailure }
        next.finish(false)
        assertEquals(applyFailure, status) // A later error is not suppressed by the prior reset.
    }

    @Test fun successfulRetryCannotCarryThePreviousAttemptSummaryHome() {
        var status: CharSequence = integrationFailure
        val draft = SettingsIntegrationDraft()
        draft.edit("plain", saved = false, enabled = true)
        status = afterInteraction(status) // Starting the next Apply invalidates old feedback.
        val operation = SettingsApplyOperation()
        operation.attach(this) { saved ->
            assertTrue(saved)
            draft.clear()
            status = afterInteraction(status) // Leaving Settings after a successful save.
        }
        operation.finish(true)
        assertEquals("", status)
        assertFalse(draft.isDirty)
    }

    @Test fun unrelatedErrorsSurviveDraftEditsUndoAndConfigurationChanges() {
        val unrelated = StringBuilder("A background session needs recovery.")
        assertSame(unrelated, afterInteraction(unrelated)) // Edit.
        assertSame(unrelated, afterInteraction(unrelated)) // Undo.
        assertSame(unrelated, afterInteraction(unrelated, draftChanged = false))
        assertEquals("", afterInteraction(""))
    }

    @Test fun configurationOnlyDisarmsTheDiscardWarningNotApplyFailures() {
        assertEquals("", afterInteraction(StringBuilder(discardWarning), draftChanged = false))
        assertEquals(integrationFailure, afterInteraction(integrationFailure, draftChanged = false))
        assertEquals(applyFailure, afterInteraction(applyFailure, draftChanged = false))
    }

    @Test fun statusMatchingUsesTheCurrentLocalizedMessages() {
        val current = StringBuilder("Échec de l’application")
        assertTrue(shouldClearSettingsDraftStatus(current, "Abandonner ?",
            "Autorisations en attente", "Échec de l’application", draftChanged = true))
        assertFalse(shouldClearSettingsDraftStatus(current, "Abandonner ?",
            "Autorisations en attente", "Échec de l’application", draftChanged = false))
    }
}
