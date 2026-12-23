package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import smallthingz.ui.common.CredentialFieldAction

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

class PhoneManagedCloudflareCredentialsTest {
    @Test fun managedFieldsShareOneContiguousGroupWithoutRedundantHeadings() {
        val label: (Int) -> String = { "localized-$it" }
        val specs = phoneManagedCloudflareCredentialSpecs(label)
        assertEquals(listOf(
            PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY,
            PhoneTunnelCredentialField.CLIENT_TOKEN,
            PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
            PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN,
            PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL,
            PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID,
        ), specs.map { it.id })
        assertEquals(listOf(true, false, false, false, false, false), specs.map { it.startsGroup })
        assertTrue(specs.all { it.groupLabel == null })
        assertTrue(specs.all { !it.editable && it.maxInputLength == null })
        for (spec in specs) {
            assertEquals(label(spec.id.label), spec.label)
            assertEquals(spec.id.keyboard, spec.keyboard)
        }
    }

    @Test fun managedRowsOfferCopyAndRevealWithoutIndividualRotation() {
        val actions = phoneManagedCloudflareCredentialSpecs { "label-$it" }.associate { it.id to it.id.actions }
        val generated = listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY)
        assertEquals(generated, actions[PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY])
        assertEquals(generated, actions[PhoneTunnelCredentialField.CLIENT_TOKEN])
        assertEquals(listOf(CredentialFieldAction.REVEAL, CredentialFieldAction.COPY),
            actions[PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR])
        assertEquals(listOf(CredentialFieldAction.COPY), actions[PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN])
        assertEquals(listOf(CredentialFieldAction.COPY), actions[PhoneTunnelCredentialField.CLOUDFLARE_SERVER_URL])
        assertEquals(listOf(CredentialFieldAction.COPY), actions[PhoneTunnelCredentialField.CLOUDFLARE_OAUTH_CLIENT_ID])
    }

    @Test fun clientIdIsAvailableOnlyForTheMatchingAppliedGeneration() {
        val values = PhoneTunnelCredentialValues()
        val config = requireNotNull(CloudflareOAuthConfig.fromFields("https://managed.example.com", "a".repeat(32)))
        val stored = StoredCloudflareOAuth.forCommit(config, null, imported = false)
        val saved = listOf("connector", config.publicOrigin, config.ownerKey)
        values.restore(TunnelProvider.CLOUDFLARE, saved)
        assertEquals(null, values.appliedCloudflareClientId(null))
        assertEquals(stored.fallbackClientId, values.appliedCloudflareClientId(stored))
        values.edit(PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY, "b".repeat(32))
        assertEquals(null, values.appliedCloudflareClientId(stored))
        values.restore(TunnelProvider.CLOUDFLARE, saved)
        values.edit(PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, "https://second.example.com")
        assertEquals(null, values.appliedCloudflareClientId(stored))
        values.restore(TunnelProvider.CLOUDFLARE, saved)
        assertEquals(stored.fallbackClientId, values.appliedCloudflareClientId(stored))
    }

    @Test fun readOnlyPresentationPreservesInternalGeneratedUpdatesAndPositionalStorage() {
        val values = PhoneTunnelCredentialValues()
        val saved = listOf("c".repeat(9000), "https://managed.example.com", "o".repeat(300))
        values.restore(TunnelProvider.CLOUDFLARE, saved)
        assertEquals(saved, values.snapshot(TunnelProvider.CLOUDFLARE))
        val fields = listOf(PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR,
            PhoneTunnelCredentialField.CLOUDFLARE_ORIGIN, PhoneTunnelCredentialField.CLOUDFLARE_OWNER_KEY)
        val specs = phoneManagedCloudflareCredentialSpecs { "label-$it" }.associateBy { it.id }
        for (field in fields) {
            assertFalse(specs.getValue(field).editable)
            assertTrue(field.editable)
            values.edit(field, "generated-${field.name}")
        }
        assertEquals(fields.map { "generated-${it.name}" }, values.snapshot(TunnelProvider.CLOUDFLARE))
    }
}

class PhoneOAuthConsentPollTest {
    private val lease = PendingOAuthLease("a".repeat(64), 1, 18766, 18765)
    private fun consent(id: String, expires: Long = 100_000, session: String = "session", capability: String = "private") =
        PendingOAuthConsent(lease, id, capability, session, "remote-control", "https://phone.example.com",
            "https://phone.example.com/mcp", "https://chatgpt.com/connector_platform_oauth_redirect", "remote-control", expires)

    @Test fun onePollInFlightThrottlesRenderAndKeepsDisplayedObjectForSameTransaction() {
        val host = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val first = requireNotNull(poll.begin(host, 0))
        assertNull(poll.begin(host, 3_000)) // Even after throttle, an actual job is still running.
        val shown = consent("request")
        assertTrue(poll.complete(first, listOf(shown), 500))
        assertSame(shown, poll.offer)
        assertNull(poll.begin(host, 1_999))
        val next = requireNotNull(poll.begin(host, 2_000))
        assertTrue(poll.complete(next, listOf(consent("request")), 2_100))
        assertSame(shown, poll.offer)
        assertTrue(poll.canRespond(host, shown, 2_100))
        assertFalse(poll.canRespond(Any(), shown, 2_100))
        assertFalse(poll.canRespond(host, consent("request"), 2_100))
    }

    @Test fun pauseOrDecisionInvalidatesQueuedResultsWithoutAllowOrDuplicatePoll() {
        val host = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val first = requireNotNull(poll.begin(host, 0))
        poll.invalidate()
        assertNull(poll.begin(host, 3_000))
        assertFalse(poll.complete(first, listOf(consent("stale")), 3_000))
        assertNull(poll.offer)
        val fresh = requireNotNull(poll.begin(host, 3_000))
        val shown = consent("fresh")
        assertTrue(poll.complete(fresh, listOf(shown), 3_100))
        assertTrue(poll.canRespond(host, shown, 3_100))
        poll.invalidate()
        assertFalse(poll.canRespond(host, shown, 3_100))
        assertNull(poll.offer)
    }

    @Test fun rotationAndChangedNativeBindingCannotReuseOldUiCapability() {
        val oldHost = Any()
        val newHost = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val first = requireNotNull(poll.begin(oldHost, 0))
        val old = consent("request")
        assertTrue(poll.complete(first, listOf(old), 1))
        val rotated = requireNotNull(poll.begin(newHost, 2_000))
        assertFalse(poll.canRespond(oldHost, old, 2_000))
        val fresh = consent("request", session = "new-session", capability = "new-private")
        assertTrue(poll.complete(rotated, listOf(fresh), 2_100))
        assertSame(fresh, poll.offer)
        assertFalse(poll.canRespond(newHost, old, 2_100))
        assertTrue(poll.canRespond(newHost, fresh, 2_100))
    }

    @Test fun samePendingTransactionIsEmittedAsFreshOfferAfterPauseAndResume() {
        val host = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val beforePause = consent("same-transaction")
        assertTrue(poll.complete(requireNotNull(poll.begin(host, 0)), listOf(beforePause), 10))
        poll.invalidate()
        assertNull(poll.offer)
        val afterResume = consent("same-transaction")
        assertTrue(poll.complete(requireNotNull(poll.begin(host, 2_000)), listOf(afterResume), 2_010))
        assertSame(afterResume, poll.offer)
        assertNotSame(beforePause, poll.offer)
        assertFalse(poll.canRespond(host, beforePause, 2_010))
        assertTrue(poll.canRespond(host, afterResume, 2_010))
    }

    @Test fun expiryAndGateClosureRejectDecisionAndRemoveOffers() {
        val host = Any()
        val poll = PhoneOAuthConsentPoll<Any>()
        val shown = consent("request", expires = 2_000)
        assertTrue(poll.complete(requireNotNull(poll.begin(host, 0)), listOf(shown), 100))
        assertFalse(poll.canRespond(host, shown, 2_000))
        val next = requireNotNull(poll.begin(host, 2_000))
        lease.closed.set(true)
        assertTrue(poll.complete(next, listOf(shown, consent("other")), 2_001))
        assertNull(poll.offer)
        assertFalse(poll.canRespond(host, shown, 2_001))
    }
}

class PhonePermissionCardAdmissionTest {
    @Test fun unboundAndUnknownPermissionsCannotOpenSettings() {
        val admission = PhonePermissionCardAdmission()
        var requests = 0
        admission.request(true, true, true) { requests++ }
        assertFalse(admission.visible)
        admission.bind(null, canOpen = true)
        assertTrue(admission.visible)
        assertFalse(admission.canRequest)
        admission.request(true, true, true) { requests++ }
        assertEquals(0, requests)
    }

    @Test fun permissionUiRequestDoesNotGrantOrHideThePermission() {
        val admission = PhonePermissionCardAdmission()
        var requests = 0
        admission.bind(false, canOpen = true)
        admission.request(true, true, true) { requests++ }
        assertEquals(1, requests)
        assertTrue(admission.visible)
        assertTrue(admission.canRequest)
        admission.bind(true, canOpen = true)
        admission.request(true, true, true) { requests++ }
        assertFalse(admission.visible)
        assertFalse(admission.canRequest)
        assertEquals(1, requests)
    }

    @Test fun latestPermissionAndScreenAdmissionVetoPreviouslyEnabledActions() {
        val admission = PhonePermissionCardAdmission()
        val laterStates = listOf(
            Triple<Boolean?, Boolean, Boolean>(true, true, true),
            Triple(null, true, true),
            Triple(false, false, true),
            Triple(false, true, false),
        )
        var requests = 0
        for ((allowed, canOpen, shown) in laterStates) {
            admission.bind(false, canOpen = true)
            assertTrue(admission.canRequest)
            admission.bind(allowed, canOpen, shown)
            admission.request(true, true, true) { requests++ }
        }
        assertEquals(0, requests)
    }

    @Test fun windowAdmissionIsRecheckedAtDeliveryWithoutChangingPermissionState() {
        val admission = PhonePermissionCardAdmission()
        admission.bind(false, canOpen = true)
        var requests = 0
        admission.request(false, true, true) { requests++ }
        admission.request(true, false, true) { requests++ }
        admission.request(true, true, false) { requests++ }
        assertEquals(0, requests)
        assertTrue(admission.visible)
        admission.request(true, true, true) { requests++ }
        assertEquals(1, requests)
    }

    @Test fun closedOwnerCannotBeReboundOrReceiveLateActions() {
        val admission = PhonePermissionCardAdmission()
        admission.bind(false, canOpen = true)
        admission.close()
        admission.close()
        admission.bind(false, canOpen = true)
        var requests = 0
        admission.request(true, true, true) { requests++ }
        assertTrue(admission.isClosed)
        assertFalse(admission.visible)
        assertFalse(admission.canRequest)
        assertEquals(0, requests)
    }
}

class PhoneProviderConsentRequestCodesTest {
    @Test fun settingsLaunch9217PassesTheApprovalFirstResultGate() {
        // The zero-based sequence formerly allocated 0x6400, which approval
        // consumed even without a matching pending approval attempt.
        val requestCode = PhoneProviderConsentRequestCodes.settings(9_216)
        assertEquals(0xa400, requestCode)
        assertFalse(PhoneProviderConsentRequestCodes.isApproval(requestCode))
        assertTrue(PhoneProviderConsentRequestCodes.isSettings(requestCode))
        assertEquals(0x6400, PhoneProviderConsentRequestCodes.approval(0))
    }

    @Test fun everyAllocatedCodeRoutesOnlyToItsOwnerThroughoutBothCycles() {
        val settings = (0 until 16_384).map(PhoneProviderConsentRequestCodes::settings)
        val approvals = (0 until 1_024).map(PhoneProviderConsentRequestCodes::approval)
        assertEquals((0x8000..0xbfff).toSet(), settings.toSet())
        assertEquals((0x6400..0x67ff).toSet(), approvals.toSet())
        for (code in settings) {
            assertTrue(PhoneProviderConsentRequestCodes.isSettings(code))
            assertFalse(PhoneProviderConsentRequestCodes.isApproval(code))
        }
        for (code in approvals) {
            assertTrue(PhoneProviderConsentRequestCodes.isApproval(code))
            assertFalse(PhoneProviderConsentRequestCodes.isSettings(code))
        }
    }

    @Test fun rangeBoundariesAndHighBitAliasesCannotClaimAnotherResult() {
        for (code in listOf(0x6400, 0x67ff)) {
            assertTrue(PhoneProviderConsentRequestCodes.isApproval(code))
            assertFalse(PhoneProviderConsentRequestCodes.isSettings(code))
        }
        for (code in listOf(0x8000, 0xbfff)) {
            assertTrue(PhoneProviderConsentRequestCodes.isSettings(code))
            assertFalse(PhoneProviderConsentRequestCodes.isApproval(code))
        }
        for (code in listOf(-1, Int.MIN_VALUE, Int.MAX_VALUE, 0x3fff, 0x4000,
            0x63ff, 0x6800, 0x7fff, 0xc000, 0xffff, 0x16400, 0x18000)) {
            assertFalse(PhoneProviderConsentRequestCodes.isApproval(code))
            assertFalse(PhoneProviderConsentRequestCodes.isSettings(code))
        }
    }

    @Test fun allOtherActivityResultAndPermissionConsumersRemainOutsideConsentRanges() {
        // PhoneActivity browser file picker, BrowserDownloads directory picker,
        // ControlExports export/import, and PhoneActivity permission callbacks.
        val otherCodes = (0x2000..0x3fff).toList() + listOf(5826, 42, 43, 11, 12, 13)
        for (code in otherCodes) {
            assertFalse(PhoneProviderConsentRequestCodes.isApproval(code))
            assertFalse(PhoneProviderConsentRequestCodes.isSettings(code))
        }
    }

    @Test fun wrapAndSignedCounterOverflowPreserveDisjointCycleSizes() {
        assertEquals(0xbfff, PhoneProviderConsentRequestCodes.settings(16_383))
        assertEquals(0x8000, PhoneProviderConsentRequestCodes.settings(16_384))
        assertEquals(0x67ff, PhoneProviderConsentRequestCodes.approval(1_023))
        assertEquals(0x6400, PhoneProviderConsentRequestCodes.approval(1_024))
        for (sequence in listOf(-1, Int.MAX_VALUE)) {
            assertEquals(0xbfff, PhoneProviderConsentRequestCodes.settings(sequence))
            assertEquals(0x67ff, PhoneProviderConsentRequestCodes.approval(sequence))
        }
        assertEquals(0x8000, PhoneProviderConsentRequestCodes.settings(Int.MIN_VALUE))
        assertEquals(0x6400, PhoneProviderConsentRequestCodes.approval(Int.MIN_VALUE))
    }
}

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
