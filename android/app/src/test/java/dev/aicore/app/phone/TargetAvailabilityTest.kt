package dev.aicore.app.phone

import dev.aicore.app.phone.browser.cdp.OwnedCdpUserService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetAvailabilityTest {
    @Test fun shizukuOffersBothBrokerModesAndRequiresAGrant() {
        for (uid in listOf(ROOT_UID, ANDROID_SHELL_UID)) {
            val waiting = TargetAvailability(TermuxInstallation.NOT_FOUND, "permission_required", uid)
            assertTrue(waiting.canOfferShizukuCommands)
            assertNull(waiting.shizukuCommandUid())
            val granted = waiting.copy(shizukuState = "granted")
            assertEquals(uid, granted.shizukuCommandUid())
            assertTrue(granted.canUse("shizuku"))
            assertFalse(granted.copy(shizukuState = "stopped").canOfferShizukuCommands)
            assertFalse(granted.copy(shizukuUid = null).canOfferShizukuCommands)
            assertNull(granted.copy(shizukuUid = 1000).shizukuCommandUid())
        }
    }

    @Test fun sessionSelectionAndDispatchRequireTheSameLiveGrantedMode() {
        val selected = setOf("android", "shizuku")
        for ((approved, other) in listOf(ROOT_UID to ANDROID_SHELL_UID, ANDROID_SHELL_UID to ROOT_UID)) {
            val original = TargetAvailability(TermuxInstallation.NOT_FOUND, "granted", approved)
            assertEquals(selected, original.sessionTargets(selected, false, approved))
            assertEquals(setOf("android"), original.sessionTargets(selected, false, null))
            assertEquals(setOf("android"), original.copy(shizukuUid = other).sessionTargets(selected, false, approved))
            assertEquals(setOf("android"), original.copy(shizukuState = "denied").sessionTargets(selected, false, approved))

            assertTrue(PhoneExecution.ShizukuAccess("granted", approved).matchesCommandUid(approved))
            assertFalse(PhoneExecution.ShizukuAccess("granted", approved).matchesCommandUid(null))
            assertFalse(PhoneExecution.ShizukuAccess("granted", other).matchesCommandUid(approved))
            assertFalse(PhoneExecution.ShizukuAccess("denied", approved).matchesCommandUid(approved))
            assertFalse(PhoneExecution.ShizukuAccess("stopped").matchesCommandUid(approved))
            assertFalse(PhoneExecution.ShizukuAccess("granted", 1000).matchesCommandUid(1000))
        }
    }

    @Test fun shizukuPermissionRetryIgnoresExpiredAndSupersededResults() {
        val binder = Any()
        val first = ShizukuPermissionAttempt(10_000, binder, startedAt = 500L)
        assertTrue(first.isPending(binder, first.expiresAt - 1))
        assertTrue(first.accepts(first.code, binder, first.expiresAt - 1))
        assertFalse(first.isPending(binder, first.expiresAt))
        assertFalse(first.accepts(first.code, binder, first.expiresAt))

        val retry = ShizukuPermissionAttempt(10_001, binder, startedAt = first.expiresAt)
        assertTrue(retry.isPending(binder, first.expiresAt))
        assertFalse(retry.accepts(first.code, binder, first.expiresAt))
        assertFalse(retry.accepts(retry.code, Any(), first.expiresAt))
        assertFalse(retry.isPending(null, first.expiresAt))
        assertTrue(retry.accepts(retry.code, binder, first.expiresAt))
    }

    @Test fun browserDebuggingSetupRequiresAnAvailableShellService() {
        val shell = OwnedCdpUserService.SHELL_UID
        for (state in listOf("unavailable", "disabled", "stopped", "unsupported")) {
            val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, state, shell)
            assertFalse(observed.canOfferBrowserDebugging)
            assertNull(observed.browserDebuggingUnavailableReason)
        }
        for (state in listOf("permission_required", "denied", "granted")) {
            val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, state, shell)
            assertTrue(observed.canOfferBrowserDebugging)
            assertNull(observed.browserDebuggingUnavailableReason)

            val root = TargetAvailability(TermuxInstallation.NOT_FOUND, state, 0)
            assertFalse(root.canOfferBrowserDebugging)
            assertTrue(root.browserDebuggingUnavailableReason.orEmpty().contains("root"))
            assertEquals(state == "granted", root.canUse("shizuku"))
        }
    }

    @Test fun browserDebuggingRequiresARecognizedServiceUid() {
        for (uid in listOf(null, 1000)) {
            val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, "granted", uid)
            assertFalse(observed.canOfferBrowserDebugging)
            assertTrue(observed.browserDebuggingUnavailableReason.orEmpty().isNotEmpty())
        }
    }

    @Test fun transientUnknownAndAuthoritativeAbsenceNeverAdmitPersistedRequest() {
        val requested = setOf("android", "termux")
        for (state in listOf(TermuxInstallation.UNKNOWN, TermuxInstallation.NOT_FOUND,
                TermuxInstallation.DISABLED, TermuxInstallation.NO_LAUNCH_ACTIVITY)) {
            val observed = TargetAvailability(state, "unavailable", termuxVerified = true, rootVerified = false)
            assertEquals(setOf("android"), observed.sessionTargets(requested, true, null))
        }
        val loading = TargetAvailability(TermuxInstallation.READY, "unavailable")
        assertEquals(setOf("android"), loading.sessionTargets(requested, true, null))
        assertEquals(setOf("android", "root"), loading.copy(rootVerified = true).sessionTargets(requested, true, null))
        assertEquals(setOf("android", "root", "termux"), loading.copy(rootVerified = true, termuxVerified = true)
            .sessionTargets(requested, true, null))
    }

    @Test fun replacingTermuxDefersInventoryAndProbeUntilNewPackageArrives() {
        val transition = TermuxPackageTransition()
        val probe = TargetProbeAdmission()
        val oldProof = probe.begin()
        var observed = 0
        transition.removed(forReplacement = true)
        probe.cancel()
        assertFalse(probe.finish(oldProof))
        assertEquals(TermuxInstallation.UNKNOWN, transition.installation { observed++; TermuxInstallation.READY })
        assertEquals("unknown", transition.access { observed++; "probe_required" })
        assertEquals(0, observed)
        transition.addedOrReplaced()
        assertEquals(TermuxInstallation.READY, transition.installation { observed++; TermuxInstallation.READY })
        assertEquals("probe_required", transition.access { observed++; "probe_required" })
        assertEquals(2, observed)
        val fresh = TargetAvailability(TermuxInstallation.READY, "unavailable")
        assertEquals(emptySet<String>(), fresh.sessionTargets(setOf("termux"), false, null))
        val newProof = probe.begin()
        assertFalse(probe.finish(oldProof))
        probe.cancel() // explicit off while replacement's fresh probe is running
        assertFalse(probe.finish(newProof))
        assertFalse(probe.checking)
    }

    @Test fun genuineTermuxRemovalIsUnavailableWithoutErasingRequestedSelection() {
        val transition = TermuxPackageTransition()
        transition.removed(forReplacement = false)
        val requested = setOf("termux")
        val state = transition.installation { TermuxInstallation.NOT_FOUND }
        assertEquals(TermuxInstallation.NOT_FOUND, state)
        assertEquals("unavailable", transition.access { "unavailable" })
        val effective = TargetAvailability(state, "unavailable").sessionTargets(requested, false, null)
        assertEquals(emptySet<String>(), effective)
        val idle = displayPhoneTargets(PhoneTargetSelection(effective, null), null, null,
            PhoneTargetSelection(requested, null), setOf("termux"))
        assertEquals(requested, idle.checked)
        assertEquals(requested, idle.unavailable)
        val deliberateOff = displayPhoneTargets(PhoneTargetSelection(effective, null), null, null,
            PhoneTargetSelection(emptySet(), null), setOf("termux"))
        assertTrue(deliberateOff.checked.isEmpty())
    }

    @Test fun receiverGapRequiresFreshObservationRatherThanPermanentReplacingState() {
        val transition = TermuxPackageTransition()
        val proof = TargetProbeAdmission()
        val old = proof.begin()
        transition.removed(forReplacement = true)
        transition.receiverGap()
        proof.cancel()
        assertFalse(proof.finish(old))
        assertEquals(TermuxInstallation.UNKNOWN, transition.installation { TermuxInstallation.UNKNOWN })
        assertEquals(TermuxInstallation.READY, transition.installation { TermuxInstallation.READY })
        assertEquals("probe_required", transition.access { "probe_required" })
        assertEquals(emptySet<String>(), TargetAvailability(TermuxInstallation.READY, "unavailable")
            .sessionTargets(setOf("termux"), false, null))
    }

    @Test fun termuxMustBeLaunchableToJoinAllowedTargets() {
        for (state in listOf(TermuxInstallation.NOT_FOUND, TermuxInstallation.DISABLED, TermuxInstallation.NO_LAUNCH_ACTIVITY)) {
            val observed = TargetAvailability(state, "unavailable")
            assertEquals(state != TermuxInstallation.NOT_FOUND, state.installed)
            assertEquals(listOf("android"), observed.initialSelection().toList())
            assertFalse(observed.canUse("termux"))
        }
    }

    @Test fun installedTermuxRemainsFirstAndGrantedShizukuNeedsSelection() {
        val observed = TargetAvailability(TermuxInstallation.READY, "granted", ANDROID_SHELL_UID, termuxVerified = true)
        assertTrue(observed.termuxInstallation.installed)
        assertEquals(listOf("termux", "android"), observed.initialSelection().toList())
        assertEquals(setOf("shizuku"), observed.effective(setOf("shizuku")))
        assertEquals(emptySet<String>(), observed.effective(emptySet()))
    }

    @Test fun restoredEmptySelectionDoesNotFallBackToFreshDefaults() {
        val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, "disabled")
        assertEquals(setOf("android"), observed.initialSelection())
        assertEquals(emptySet<String>(), observed.initialSelection(emptyList()))
    }

    @Test fun restoredSelectionRetainsOnlyKnownCurrentlyAvailableTargets() {
        val observed = TargetAvailability(TermuxInstallation.READY, "granted", ANDROID_SHELL_UID, termuxVerified = true)
        assertEquals(listOf("shizuku", "android"), observed.initialSelection(listOf("shizuku", "android", "shizuku")).toList())

        val unavailable = TargetAvailability(TermuxInstallation.DISABLED, "stopped")
        assertEquals(emptySet<String>(), unavailable.initialSelection(listOf("termux", "shizuku", "unknown")))
    }

    @Test fun lostCapabilitiesAreUnavailableToPreviouslyAllowedRequests() {
        val selected = setOf("termux", "android", "shizuku")
        for (state in listOf("unavailable", "disabled", "permission_required", "stopped", "unsupported", "denied")) {
            val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, state)
            assertEquals(setOf("android"), observed.effective(selected))
            assertFalse(observed.canUse("shizuku"))
            assertFalse(observed.canUse("termux"))
        }
    }
    @Test fun rootRequiresIndependentVerificationAndExplicitSelection() {
        val observed = TargetAvailability(TermuxInstallation.READY, "granted", ROOT_UID)
        assertFalse(observed.canUse("root"))
        assertTrue(observed.canUse("shizuku"))
        assertEquals(setOf("android", "shizuku"), observed.sessionTargets(setOf("android", "root", "shizuku"), true, ROOT_UID))
        val verified = observed.copy(rootVerified = true)
        assertEquals(setOf("android"), verified.sessionTargets(setOf("android", "root"), false, null))
        assertEquals(setOf("android", "root"), verified.sessionTargets(setOf("android"), true, null))
    }

    @Test fun deniedOrMissingShizukuCannotBecomeAShellTargetWithRootVerification() {
        for (state in listOf("unavailable", "disabled", "stopped", "unsupported", "permission_required", "denied")) {
            for (uid in listOf(null, ROOT_UID, ANDROID_SHELL_UID)) {
                val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, state, uid, rootVerified = true)
                assertNull("state=$state uid=$uid", observed.shizukuCommandUid())
                assertEquals(setOf("android", "root"), observed.sessionTargets(setOf("android", "shizuku"), true, uid))
            }
        }
    }

    @Test fun termuxRequiresAProbeAndLosesAdmissionWhenInstallationDisappears() {
        val observed = TargetAvailability(TermuxInstallation.READY, "unavailable")
        assertFalse(observed.canUse("termux"))
        assertEquals(setOf("android"), observed.initialSelection())
        val verified = observed.copy(termuxVerified = true)
        assertEquals(setOf("termux", "android"), verified.initialSelection())
        for (installation in listOf(TermuxInstallation.NOT_FOUND, TermuxInstallation.DISABLED, TermuxInstallation.NO_LAUNCH_ACTIVITY)) {
            assertFalse(verified.copy(termuxInstallation = installation).canUse("termux"))
        }
    }

    @Test fun capabilityLossAndRecoveryDoNotMutateTheRememberedSelection() {
        val selected = linkedSetOf("android", "termux", "shizuku")
        val ready = TargetAvailability(TermuxInstallation.READY, "granted", ANDROID_SHELL_UID, true, true)
        assertEquals(setOf("android", "termux", "shizuku", "root"), ready.sessionTargets(selected, true, ANDROID_SHELL_UID))
        val lost = ready.copy(shizukuState = "denied", termuxVerified = false, rootVerified = false)
        assertEquals(setOf("android"), lost.sessionTargets(selected, true, ANDROID_SHELL_UID))
        assertEquals(setOf("android", "termux", "shizuku", "root"), ready.sessionTargets(selected, true, ANDROID_SHELL_UID))
        assertEquals(setOf("android", "termux", "shizuku"), selected)
    }
}
