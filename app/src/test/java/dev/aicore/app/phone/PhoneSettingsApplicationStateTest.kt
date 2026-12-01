package dev.aicore.app.phone

import dev.aicore.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSettingsApplicationStateTest {
    private enum class SettingsExit { ONBOARDING, HOME }

    private val original = mapOf(
        TunnelProvider.LOCAL to listOf("127.0.0.1", "8766", ""),
        TunnelProvider.CHATGPT to listOf("tunnel_saved", "saved-key"),
        TunnelProvider.CLOUDFLARE to listOf("saved_connector_123456", "https://saved.example.com", "s".repeat(64)),
    )
    private val edits = mapOf(
        TunnelProvider.LOCAL to listOf("192.0.2.4", "8100", "https://mcp.example.com"),
        TunnelProvider.CHATGPT to listOf("tunnel_draft", " draft-key "),
        TunnelProvider.CLOUDFLARE to listOf("draft_connector_123456", "https://draft.example.com", "d".repeat(64)),
    )

    @Test fun delayedReadKeepsAllProviderDraftsPendingAndReconcilesLosslessly() {
        val restoration = PhoneTunnelDraftRestoration()
        restoration.restore(TunnelProvider.CLOUDFLARE, edits)
        val read = restoration.beginRead()
        assertTrue(restoration.hasDraft) // Back must warn before a baseline exists.
        assertTrue(restoration.awaitingStorage) // Even a separate theme/request edit cannot enable Apply.
        val restored = requireNotNull(restoration.reconcile(read, succeeded = true))
        assertEquals(TunnelProvider.CLOUDFLARE, restored.provider)
        val displayed = original + restored.credentials
        assertEquals(edits, displayed)
        assertEquals(" draft-key ", displayed.getValue(TunnelProvider.CHATGPT)[1])
        assertTrue(TunnelProvider.entries.all { tunnelInputsChanged(original.getValue(it), displayed.getValue(it)) })
        assertFalse(restoration.awaitingStorage)
        assertFalse(restoration.hasDraft)
    }

    @Test fun failureAndAnotherRecreationKeepTheDraftBlockedUntilSuccessfulRead() {
        val first = PhoneTunnelDraftRestoration()
        first.restore(TunnelProvider.CLOUDFLARE, edits)
        assertNull(first.reconcile(first.beginRead(), succeeded = false))
        assertTrue(first.hasDraft)
        assertTrue(first.awaitingStorage)
        val retained = requireNotNull(first.pending)
        val replacement = PhoneTunnelDraftRestoration()
        replacement.restore(retained.provider, retained.credentials)
        first.discard() // Destruction of the old Activity cannot clear the replacement's draft.
        assertTrue(replacement.hasDraft)
        assertTrue(replacement.awaitingStorage)
        assertEquals(edits, replacement.reconcile(replacement.beginRead(), succeeded = true)?.credentials)
    }

    @Test fun providerOnlyDraftIsDirtyWhileRestoredNonCredentialSettingsStillAwaitStorage() {
        val restoration = PhoneTunnelDraftRestoration()
        restoration.restore(TunnelProvider.CLOUDFLARE, emptyMap())
        assertTrue(restoration.hasDraft)
        assertTrue(restoration.awaitingStorage)
        restoration.restore(null, emptyMap()) // Theme/request/integration drafts live in their own models.
        assertFalse(restoration.hasDraft)
        assertTrue(restoration.awaitingStorage)
        assertNull(restoration.reconcile(restoration.beginRead(), succeeded = false))
        assertTrue(restoration.awaitingStorage)
    }

    @Test fun undoRejectsLateSuccessAndRetryCannotResurrectDiscardedCredentials() {
        val restoration = PhoneTunnelDraftRestoration()
        restoration.restore(TunnelProvider.CLOUDFLARE, edits)
        val oldRead = restoration.beginRead()
        restoration.discard()
        val freshRead = restoration.beginRead()
        assertFalse(restoration.hasDraft)
        assertFalse(restoration.awaitingStorage)
        assertFalse(restoration.accepts(oldRead))
        assertNull(restoration.reconcile(oldRead, succeeded = true))
        assertTrue(restoration.accepts(freshRead))
        assertNull(restoration.reconcile(freshRead, succeeded = true))
        assertNull(restoration.pending)
    }

    @Test fun overlappingReadsCannotConsumeTheNewOwnersPendingDraft() {
        val restoration = PhoneTunnelDraftRestoration()
        restoration.restore(TunnelProvider.CLOUDFLARE, edits)
        val oldRead = restoration.beginRead()
        val resumedRead = restoration.beginRead()
        assertFalse(restoration.accepts(oldRead))
        assertNull(restoration.reconcile(oldRead, succeeded = true))
        assertEquals(edits, restoration.pending?.credentials)
        assertEquals(edits, restoration.reconcile(resumedRead, succeeded = true)?.credentials)
    }

    @Test fun discardWarningCanBeHeardBeforeConfirmationAndEditsOrPauseDisarmIt() {
        val warning = PhoneSettingsDiscardConfirmation<SettingsExit>()
        assertFalse(warning.confirm(SettingsExit.HOME))
        // There is no two-second deadline competing with spoken warning delivery.
        assertTrue(warning.confirm(SettingsExit.HOME))
        assertFalse(warning.confirm(SettingsExit.HOME))
        warning.reset() // An edit, Undo, screen exit or Activity pause invalidates the warning.
        assertFalse(warning.confirm(SettingsExit.HOME))
        warning.reset()
        assertFalse(warning.confirm(SettingsExit.HOME))
        assertTrue(warning.confirm(SettingsExit.HOME))
    }

    @Test fun switchingOnboardingExitRequiresAWarningForTheNewDestination() {
        val warning = PhoneSettingsDiscardConfirmation<SettingsExit>()
        assertFalse(warning.confirm(SettingsExit.ONBOARDING))
        assertFalse(warning.confirm(SettingsExit.HOME))
        assertTrue(warning.confirm(SettingsExit.HOME))

        assertFalse(warning.confirm(SettingsExit.HOME))
        assertFalse(warning.confirm(SettingsExit.ONBOARDING))
        assertTrue(warning.confirm(SettingsExit.ONBOARDING))
    }

    @Test fun hiddenChatGptFailureMarksItsPairWithoutMarkingCloudflareOrClientToken() {
        val selected = TunnelProvider.CLOUDFLARE
        val input = mapOf(
            TunnelProvider.CHATGPT to listOf("tunnel_draft", ""),
            selected to listOf("synthetic_connector_123456"),
        )
        val failure = requireNotNull(phoneTunnelValidationFailure(input))
        assertEquals(TunnelProvider.CHATGPT, failure.provider)
        assertEquals(R.string.rc_tunnel_chatgpt_invalid, failure.errorFor(PhoneTunnelCredentialField.CHATGPT_ID))
        assertEquals(R.string.rc_tunnel_chatgpt_invalid, failure.errorFor(PhoneTunnelCredentialField.CHATGPT_KEY))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLIENT_TOKEN))
    }

    @Test fun hiddenCloudflareFailureNeverMarksTheIndependentClientToken() {
        val failure = requireNotNull(phoneTunnelValidationFailure(original +
            (TunnelProvider.CLOUDFLARE to listOf("bad"))))
        assertEquals(TunnelProvider.CLOUDFLARE, failure.provider)
        assertEquals(R.string.rc_tunnel_cloudflare_empty,
            failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLIENT_TOKEN))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CHATGPT_ID))
    }

    @Test fun validationRequiresEveryEditedProviderToBeCorrectBeforeReturningSuccess() {
        val changes = mutableMapOf(
            TunnelProvider.CHATGPT to listOf("tunnel_draft", ""),
            TunnelProvider.CLOUDFLARE to listOf("bad"),
        )
        assertEquals(TunnelProvider.CHATGPT, phoneTunnelValidationFailure(changes)?.provider)
        changes[TunnelProvider.CHATGPT] = listOf("tunnel_draft", "synthetic-key")
        assertEquals(TunnelProvider.CLOUDFLARE, phoneTunnelValidationFailure(changes)?.provider)
        changes[TunnelProvider.CLOUDFLARE] = listOf("synthetic_connector_123456", "https://control.example.com", "o".repeat(64))
        assertNull(phoneTunnelValidationFailure(changes))
        assertNull(phoneTunnelValidationFailure(emptyMap()))
    }

    @Test fun validationUsesTheExistingCredentialLimitsIncludingOverflowAndControlCharacters() {
        for (invalid in listOf(
            listOf("tunnel_", "synthetic-key"),
            listOf("tunnel_" + "x".repeat(241), "synthetic-key"),
            listOf("tunnel_draft", "x".repeat(4097)),
            listOf("tunnel_draft", "synthetic\nkey"),
        )) assertNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.CHATGPT to invalid)))
        for (invalid in listOf("", "a".repeat(15), "a".repeat(8191), "a".repeat(16) + "\n")) {
            assertNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.CLOUDFLARE to listOf(invalid))))
        }
    }
    @Test fun cloudflareOriginFailureDoesNotBlameOrRevealTheOwnerKey() {
        val failure = requireNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.CLOUDFLARE to
            listOf("synthetic_connector_123456", "https://control.example.com/mcp", "o".repeat(64)))))
        assertEquals(R.string.rc_cloudflare_origin_invalid, failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLIENT_TOKEN))
    }

    @Test fun cloudflareOwnerFailureDoesNotMutateThePublicOriginOrLegacyBearer() {
        val failure = requireNotNull(phoneTunnelValidationFailure(mapOf(TunnelProvider.CLOUDFLARE to
            listOf("synthetic_connector_123456", "https://control.example.com", "short"))))
        assertEquals(R.string.rc_cloudflare_owner_invalid, failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN))
        assertNull(failure.errorFor(PhoneTunnelCredentialField.CLIENT_TOKEN))
    }

}
