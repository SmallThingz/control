package dev.aicore.app.phone

import android.content.res.Configuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import smallthingz.ui.components.NativeThemeMode

class PhoneCommandTranscriptViewTest {
    @Test fun omissionPrecedesCommandsWithoutChangingTheirIndices() {
        val ordinary = TranscriptListPositions(3, 0)
        val truncated = TranscriptListPositions(3, 4)
        assertEquals(3, ordinary.count)
        assertEquals(false, ordinary.isOmission(0))
        assertEquals(0, ordinary.commandIndex(0))
        assertEquals(4, truncated.count)
        assertEquals(true, truncated.isOmission(0))
        assertEquals(false, truncated.isOmission(1))
        assertEquals(-1, truncated.commandIndex(0))
        assertEquals(0, truncated.commandIndex(1))
        assertEquals(2, truncated.commandIndex(truncated.count - 1))
    }

    @Test fun onlyTheOmissionRowIsSkippedBySelection() {
        val ordinary = TranscriptListPositions(2, 0)
        val truncated = TranscriptListPositions(2, 4)
        assertEquals(true, ordinary.isEnabled(0))
        assertEquals(true, ordinary.isEnabled(1))
        assertEquals(false, truncated.isEnabled(0))
        assertEquals(true, truncated.isEnabled(1))
        assertEquals(true, truncated.isEnabled(2))
    }

    @Test fun omissionAndCommandAnchorsKeepTheirOwnViewportOffsets() {
        val truncated = TranscriptListPositions(3, 4)
        assertEquals(0 to -8, truncated.anchor(TranscriptAnchor(TRANSCRIPT_OMISSION_ID, -8), -1))
        assertEquals(2 to -32, truncated.anchor(TranscriptAnchor(17L, -32), 1))
        assertEquals(1 to 0, truncated.anchor(TranscriptAnchor(12L, -32), -1))
        assertEquals(3 to 0, truncated.anchor(TranscriptAnchor(19L, -32), -4))
        val ordinary = TranscriptListPositions(3, 0)
        assertEquals(0 to 0, ordinary.anchor(TranscriptAnchor(TRANSCRIPT_OMISSION_ID, -8), -1))
        assertEquals(1 to -32, ordinary.anchor(TranscriptAnchor(17L, -32), 1))
    }

    @Test fun startsAtTheTailOnlyBeforeThereIsAVisibleAnchor() {
        assertNull(transcriptAnchor(null, 0, null, 0))
        assertEquals(TranscriptAnchor(17L, -32), transcriptAnchor(null, 0, 17L, -32))
    }

    @Test fun keepsTheFirstPartiallyVisibleRowAndItsOffset() {
        assertEquals(TranscriptAnchor(17L, -32), transcriptAnchor(null, 0, 17L, -32))
    }

    @Test fun keyboardOrAccessibilityFocusTakesPriorityOverTailFollowing() {
        assertEquals(TranscriptAnchor(18L, 56), transcriptAnchor(18L, 56, 17L, -32))
    }

    @Test fun separatesExecutableFolderAndCommandForAProcess() {
        val command = "'/some folder/shell' -lc 'printf hello\nnext line\nlast line'"
        val entry = PhoneCommandEntry(1, "termux", command, PhoneCommandPhase.RUNNING,
            workingDirectory = "/work/property with spaces", hasWorkingDirectory = true)
        val fields = transcriptFields(entry)
        assertEquals("shell", fields.action)
        assertEquals("property with spaces", compactTranscriptFolder(fields.folder))
        assertEquals("/work/property with spaces", fields.folder)
        assertEquals(command, fields.command)
        assertEquals("'/some folder/shell' -lc 'printf hello\nnext line…", compactTranscriptCommand(command))
    }

    @Test fun fileTitleUsesParentFolderAndAddsNoRepeatedActionToTheSubtitle() {
        val entry = PhoneCommandEntry(2, "root", "Read file '/app/it'\\''s/config.json'",
            PhoneCommandPhase.FAILED, kind = PhoneCommandKind.READ_FILE)
        val fields = transcriptFields(entry)
        assertEquals("Read file", fields.action)
        assertEquals("it's", compactTranscriptFolder(fields.folder))
        assertEquals("/app/it's", fields.folder)
        assertEquals("'/app/it'\\''s/config.json'", fields.command)
    }

    @Test fun hidesUnavailableExecutableAndKeepsTheRootFolder() {
        val entry = PhoneCommandEntry(3, "android", "[command unavailable]", PhoneCommandPhase.UNAVAILABLE,
            workingDirectory = "/")
        assertNull(transcriptFields(entry).action)
        assertEquals("/", compactTranscriptFolder(transcriptFields(entry).folder))
        assertEquals("[command unavailable]", transcriptFields(entry).command)
        val bareTarget = entry.copy(summary = "Change directory", kind = PhoneCommandKind.CHANGE_DIRECTORY)
        assertNull(transcriptFields(bareTarget).command)
        assertNull(transcriptFields(bareTarget).folder)
    }

    @Test fun compactCommandNeverSplitsASupplementaryCharacter() {
        assertEquals("😀".repeat(160) + "…", compactTranscriptCommand("😀".repeat(200)))
        assertEquals("/bin/true", compactTranscriptCommand("/bin/true"))
    }

    @Test fun evictedAnchorKeepsTheNearestChronologicalRow() {
        assertEquals(3, transcriptAnchorPosition(3, 7))
        assertEquals(3, transcriptAnchorPosition(-4, 7))
        assertEquals(7, transcriptAnchorPosition(-9, 7))
    }

    @Test fun revealsOnlyThePartOfAnOpenRowBelowTheViewport() {
        assertEquals(0, transcriptRevealScroll(380, 380, 100, 0, 500))
        assertEquals(40, transcriptRevealScroll(380, 380, 160, 0, 500))
        assertEquals(0, transcriptRevealScroll(380, 340, 160, 0, 500))
    }

    @Test fun longDisclosureNeverScrollsItsHeaderAboveTheTopInset() {
        assertEquals(368, transcriptRevealScroll(380, 380, 1100, 12, 500))
        assertEquals(0, transcriptRevealScroll(380, 12, 1100, 12, 500))
        assertEquals(0, transcriptRevealScroll(12, 12, 1100, 12, 500))
        assertEquals(0, transcriptRevealScroll(-8, -8, 1100, 12, 500))
    }

    @Test fun keepsOpenedHeaderAnchoredWhenAnEarlierRowShrinks() {
        assertEquals(-55, transcriptRevealScroll(310, 255, 120, 0, 500))
        assertEquals(-15, transcriptRevealScroll(310, 255, 230, 0, 500))
    }

}

class PhoneSettingsDraftTest {
    @Test fun anOlderPreparedBearerCannotOverrideACommittedTokenRotation() {
        val store = PreparedClientToken()
        val old = requireNotNull(McpBearer.supplied("ab".repeat(32)))
        val newerImport = requireNotNull(McpBearer.supplied("cd".repeat(32)))
        store.replace(old, currentGeneration = 4L)
        assertEquals(old, store.current(4L))
        assertNull(store.current(5L))
        store.replace(newerImport, currentGeneration = 5L)
        assertEquals(newerImport, store.current(5L))
    }

    @Test fun readOnlyClientTokenTextDoesNotContainTheBearerUntilRevealed() {
        val synthetic = "12".repeat(32)
        assertEquals("", maskedClientTokenText(null, false))
        assertFalse(maskedClientTokenText(synthetic, false).contains(synthetic))
        assertEquals(synthetic, maskedClientTokenText(synthetic, true))
        assertEquals("••••••••••••••••", maskedClientTokenText(synthetic, false))
    }

    @Test fun clientTokenOnlyGeneratesOnAnExplicitEditAndUndoDiscardsIt() {
        var generated = 0
        val draft = ClientTokenDraft()
        val synthetic = "ab".repeat(32)
        assertNull(draft.rotation)
        draft.stage("synthetic-prior-profile") {
            generated++
            synthetic
        }
        val staged = requireNotNull(draft.rotation)
        assertEquals(synthetic, staged.bearer)
        assertEquals("synthetic-prior-profile", staged.previousProfileId)
        assertFalse(staged.toString().contains(synthetic))
        val replacement = ClientTokenDraft()
        replacement.restore(staged)
        assertEquals(staged, replacement.rotation)
        assertEquals(1, generated)
        replacement.discard()
        assertNull(replacement.rotation)
        assertEquals(1, generated)
    }

    @Test fun preparedNamedRotationIsDeferredWithoutDroppingAnIndependentRotation() {
        val draft = ClientTokenDraft()
        draft.stageNamed(null) { "ab".repeat(32) }
        assertNull(draft.forRoute(deferNamed = true))
        assertEquals(requireNotNull(draft.namedRotation), draft.forRoute(deferNamed = false))

        draft.stage("local-profile") { "cd".repeat(32) }
        draft.stageNamed("local-profile") { "ef".repeat(32) }
        val recreated = ClientTokenDraft()
        recreated.restore(draft.rotation, draft.namedRotation)
        assertEquals(requireNotNull(draft.rotation), recreated.forRoute(deferNamed = true))
        assertEquals(requireNotNull(draft.namedRotation), recreated.forRoute(deferNamed = false))
        recreated.discard()
        assertNull(recreated.forRoute(deferNamed = true))
        assertNull(recreated.forRoute(deferNamed = false))
    }

    @Test fun explicitConsentCancelCannotAuthorizeAndOldResultsAreIgnored() {
        val active = 101
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(active, 100, true, false))
        assertEquals(SettingsConsentResult.IGNORE, settingsConsentResult(active, active, false, true))
        assertEquals(SettingsConsentResult.CANCEL, settingsConsentResult(active, active, true, true))
        assertEquals(SettingsConsentResult.VERIFY, settingsConsentResult(active, active, true, false))
    }

    @Test fun acceptedSaveTransfersToRecreatedOwnerWithoutResubmitting() {
        val operation = SettingsApplyOperation()
        val first = Any()
        val replacement = Any()
        val outcomes = mutableListOf<Boolean>()
        operation.attach(first) { error("Replaced owner must not receive completion") }
        operation.detach(first)
        operation.attach(replacement, outcomes::add)
        operation.detach(first)
        assertTrue(outcomes.isEmpty())
        operation.finish(true)
        assertEquals(listOf(true), outcomes)
    }

    @Test fun acceptedSaveFailureRemainsAvailableWhenItFinishesBetweenOwners() {
        val operation = SettingsApplyOperation()
        val retired = Any()
        operation.attach(retired) { error("Background owner must not receive completion") }
        operation.detach(retired)
        operation.finish(false)
        val outcomes = mutableListOf<Boolean>()
        operation.attach(Any(), outcomes::add)
        assertEquals(listOf(false), outcomes)
    }

    @Test fun themeIsPendingUntilApplyAndEditingBackToSavedIsClean() {
        var saved = "system"
        val theme = SettingsThemeDraft<String>()

        assertTrue(theme.select("dark", saved))
        assertEquals("system", saved)
        assertEquals("dark", theme.displayed(saved))
        assertTrue(theme.isDirty)
        assertTrue(theme.select("system", saved))
        assertFalse(theme.isDirty)

        theme.select("light", saved)
        theme.discard()
        assertEquals("system", theme.displayed(saved))
        theme.select("dark", saved)
        saved = requireNotNull(theme.selected)
        theme.discard()
        assertEquals("dark", theme.displayed(saved))
    }

    @Test fun firstSystemBackWarnsAndAChangedDraftRequiresASecondWarning() {
        val back = PhoneSettingsBackConfirmation()
        assertFalse(back.confirm(400L))
        back.reset() // An edit invalidates the previous warning, even after undoing the edit.
        assertFalse(back.confirm(900L))
        assertTrue(back.confirm(2_900L))
        assertFalse(back.confirm(3_000L))
        assertFalse(back.confirm(5_001L))
        assertTrue(back.confirm(5_002L))
    }

    @Test fun canceledSecondConsentMakesNoLocalSubmissionAndKeepsEveryEdit() {
        val draft = SettingsIntegrationDraft()
        val fresh = SettingsIntegrationVerification()
        draft.edit("synthetic.one", saved = false, enabled = true)
        draft.edit("synthetic.two", saved = false, enabled = true)
        fresh.record("synthetic.one", "verified-first")
        assertNull(fresh.finish(success = false))
        assertFalse(fresh.contains("synthetic.one"))
        assertEquals(mapOf("synthetic.one" to true, "synthetic.two" to true), draft.retain())

        fresh.record("synthetic.one", "verified-first")
        fresh.record("synthetic.two", "verified-second")
        assertEquals(mapOf("synthetic.one" to "verified-first", "synthetic.two" to "verified-second"), fresh.finish(true))
    }

    @Test fun recreationRestoresDraftWithoutTreatingRecreatedValuesAsSaved() {
        val theme = SettingsThemeDraft<String>()
        theme.select("dark", "system")
        val integration = SettingsIntegrationDraft()
        integration.edit("synthetic.local", saved = true, enabled = false)

        val recreatedTheme = SettingsThemeDraft<String>()
        recreatedTheme.restore(theme.selected, "system")
        val recreatedIntegration = SettingsIntegrationDraft()
        recreatedIntegration.restore(integration.retain())
        assertTrue(recreatedTheme.isDirty)
        assertEquals("dark", recreatedTheme.displayed("system"))
        assertTrue(recreatedIntegration.isDirty)
        assertFalse(recreatedIntegration.displayed("synthetic.local", true))
        recreatedIntegration.edit("synthetic.local", saved = true, enabled = true)
        assertFalse(recreatedIntegration.isDirty)
    }

    @Test fun populatedCredentialsStayCleanAndUndoRestoresSavedValues() {
        val saved = mapOf(
            TunnelProvider.CHATGPT to listOf("tunnel_synthetic", "syntheticRuntime"),
            TunnelProvider.CLOUDFLARE to listOf("syntheticConnector"),
            TunnelProvider.LOCAL to listOf("127.0.0.1", "8766", ""),
        )
        val fields = saved.toMutableMap()
        val draft = TunnelSettingsDraft(
            { tunnelInputsChanged(saved.getValue(it), fields.getValue(it)) },
            { fields[it] = saved.getValue(it) },
        )

        assertFalse(draft.isDirty())
        assertFalse(draft.canApply(TunnelProvider.CHATGPT))
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, TunnelProvider.CHATGPT))
        draft.applied(TunnelProvider.CLOUDFLARE)
        assertEquals(saved, fields)
        assertFalse(draft.isDirty())

        fields[TunnelProvider.LOCAL] = listOf("192.0.2.5", "8100", "http://203.0.113.4:28100")
        fields[TunnelProvider.CHATGPT] = listOf("tunnel_synthetic", "")
        assertTrue(draft.isDirty())
        draft.discard()
        assertEquals(saved, fields)
        assertFalse(draft.isDirty())
    }

    @Test fun providerChangeStaysPendingUntilAppliedOrDiscarded() {
        val saved = TunnelProvider.CHATGPT
        val draft = TunnelSettingsDraft({ false }) {}

        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))
        assertEquals(TunnelProvider.CLOUDFLARE, draft.provider(saved))
        assertTrue(draft.hasProviderChange)
        assertFalse(draft.select(TunnelProvider.CLOUDFLARE, saved))

        draft.discard()
        assertEquals(saved, draft.provider(saved))
        assertFalse(draft.hasProviderChange)
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))
        assertTrue(draft.select(saved, saved))
        assertFalse(draft.hasProviderChange)
    }

    @Test fun applyingOneProviderKeepsTheOtherProvidersDraftUntilUndo() {
        var saved = TunnelProvider.CLOUDFLARE
        val credentials = mutableMapOf(TunnelProvider.CLOUDFLARE to "connectorDraft")
        val draft = TunnelSettingsDraft(credentials::containsKey) { credentials.remove(it) }

        assertTrue(draft.select(TunnelProvider.CHATGPT, saved))
        credentials[TunnelProvider.CHATGPT] = "runtimeDraft"
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))
        assertEquals("connectorDraft", credentials[draft.provider(saved)])
        assertTrue(draft.select(TunnelProvider.CHATGPT, saved))
        assertEquals("runtimeDraft", credentials[draft.provider(saved)])

        val provider = draft.provider(saved)
        val writes = mutableMapOf<TunnelProvider, String>()
        assertTrue(applyTunnelSettingsChange(
            provider, saved,
            persistCredentials = {
                writes[provider] = credentials.getValue(provider)
                true
            },
            persistProvider = { saved = it },
            refresh = { error("Provider selection did not change") },
        ))
        draft.applied(provider)

        assertEquals(TunnelProvider.CHATGPT, saved)
        assertEquals(mapOf(TunnelProvider.CHATGPT to "runtimeDraft"), writes)
        assertFalse(draft.hasProviderChange)
        assertTrue(draft.isDirty())
        assertFalse(draft.canApply(saved))
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))
        assertTrue(draft.canApply(saved))
        assertEquals("connectorDraft", credentials[draft.provider(saved)])

        draft.discard()
        assertEquals(TunnelProvider.CHATGPT, draft.provider(saved))
        assertTrue(credentials.isEmpty())
        assertFalse(draft.isDirty())
    }

    @Test fun pickerHandoffKeepsPrivateDraftUntilAnOrdinaryPause() {
        val saved = TunnelProvider.CHATGPT
        val credentials = mutableMapOf(
            TunnelProvider.CHATGPT to "runtimeDraft",
            TunnelProvider.CLOUDFLARE to "connectorDraft",
        )
        val draft = TunnelSettingsDraft(credentials::containsKey) { credentials.remove(it) }
        assertTrue(draft.select(TunnelProvider.CLOUDFLARE, saved))

        draft.onPause(retainDraft = true)
        assertEquals(TunnelProvider.CLOUDFLARE, draft.provider(saved))
        assertEquals("connectorDraft", credentials[TunnelProvider.CLOUDFLARE])
        assertEquals("runtimeDraft", credentials[TunnelProvider.CHATGPT])

        draft.onPause(retainDraft = false)
        assertEquals(saved, draft.provider(saved))
        assertTrue(credentials.isEmpty())
        assertFalse(draft.isDirty())
    }

    @Test fun switchingProviderWaitsForItsCredentialWrite() {
        val writes = mutableListOf<String>()
        val changed = applyTunnelSettingsChange(
            TunnelProvider.CLOUDFLARE, TunnelProvider.CHATGPT,
            persistCredentials = {
                writes += "credentials"
                true
            },
            persistProvider = { writes += it.name },
            refresh = { writes += "refresh" },
        )

        assertTrue(changed)
        assertEquals(listOf("credentials", "CLOUDFLARE"), writes)
    }

    @Test fun failedWriteKeepsTheCommittedProvider() {
        val changed = applyTunnelSettingsChange(
            TunnelProvider.CLOUDFLARE, TunnelProvider.CHATGPT,
            persistCredentials = { false },
            persistProvider = { error("Provider changed after a failed credential write") },
            refresh = { error("Tunnel refreshed after a failed credential write") },
        )

        assertFalse(changed)
    }

    @Test fun sameProviderCredentialChangeRefreshesTheTunnel() {
        var refreshed = false
        val changed = applyTunnelSettingsChange(
            TunnelProvider.CHATGPT, TunnelProvider.CHATGPT,
            persistCredentials = { true },
            persistProvider = { error("Already selected") },
            refresh = { refreshed = true },
        )

        assertTrue(changed)
        assertTrue(refreshed)
    }

    @Test fun notificationDenialDoesNotPromptAgainWhenTheActivityReturns() {
        var prompted = false
        val takeAttempt = { (!prompted).also { prompted = true } }

        assertFalse(takeInitialNotificationPrompt(ready = false, granted = false, takeAttempt = takeAttempt))
        assertFalse(prompted)
        assertTrue(takeInitialNotificationPrompt(ready = true, granted = false, takeAttempt = takeAttempt))
        assertFalse(takeInitialNotificationPrompt(ready = true, granted = false, takeAttempt = takeAttempt))
    }

    @Test fun grantedNotificationsDoNotConsumeTheFirstRunRequest() {
        assertFalse(takeInitialNotificationPrompt(ready = true, granted = true) {
            error("Already granted")
        })
    }

    @Test fun replacingAKeyKeepsTheOrganizationForTheSameTunnel() {
        val stored = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_previous", "oldKey", "organization"))
        val edited = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_previous", "newKey", null))

        val combined = edited.keepOrganizationFrom(stored)

        assertEquals("newKey", combined.apiKey)
        assertEquals("organization", combined.organizationId)
    }

    @Test fun choosingANewTunnelUsesItsOwnCredential() {
        val stored = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_previous", "oldKey", "organization"))
        val edited = requireNotNull(ChatGptTunnelConfig.fromFields("tunnel_current", "newKey", null))

        val combined = edited.keepOrganizationFrom(stored)

        assertEquals("tunnel_current", combined.tunnelId)
        assertEquals(null, combined.organizationId)
    }
}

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

class PhoneThemeTest {
    @Test fun explicitDarkWinsOverADayContext() {
        assertTrue(PhoneTheme.isDark(NativeThemeMode.DARK,
            Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_NO))
    }

    @Test fun explicitLightWinsOverANightContext() {
        assertFalse(PhoneTheme.isDark(NativeThemeMode.LIGHT,
            Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES))
    }

    @Test fun systemTracksNightChangesWithoutConfusingTheUiType() {
        for (type in listOf(Configuration.UI_MODE_TYPE_NORMAL, Configuration.UI_MODE_TYPE_CAR,
            Configuration.UI_MODE_TYPE_DESK)) {
            assertFalse(PhoneTheme.isDark(NativeThemeMode.SYSTEM, type or Configuration.UI_MODE_NIGHT_NO))
            assertTrue(PhoneTheme.isDark(NativeThemeMode.SYSTEM, type or Configuration.UI_MODE_NIGHT_YES))
            assertFalse(PhoneTheme.isDark(NativeThemeMode.SYSTEM, type or Configuration.UI_MODE_NIGHT_NO))
        }
    }

    @Test fun anUndefinedSystemModeDoesNotOverrideAnExplicitChoice() {
        assertFalse(PhoneTheme.isDark(NativeThemeMode.SYSTEM, Configuration.UI_MODE_NIGHT_UNDEFINED))
        assertFalse(PhoneTheme.isDark(NativeThemeMode.LIGHT, Configuration.UI_MODE_NIGHT_UNDEFINED))
        assertTrue(PhoneTheme.isDark(NativeThemeMode.DARK, Configuration.UI_MODE_NIGHT_UNDEFINED))
    }
}
