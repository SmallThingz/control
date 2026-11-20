package dev.aicore.app.phone

import dev.aicore.app.phone.browser.cdp.OwnedCdpUserService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetAvailabilityTest {
    @Test fun shizukuNeverSuppliesRootCommands() {
        val root = TargetAvailability(TermuxInstallation.READY, "granted", ROOT_UID)
        assertFalse(root.canOfferShizukuCommands)
        assertNull(root.shizukuCommandUid())
        assertNull(root.copy(shizukuState = "denied").shizukuCommandUid())
        assertNull(root.copy(shizukuUid = 1000).shizukuCommandUid())
        assertEquals(ANDROID_SHELL_UID, root.copy(shizukuUid = ANDROID_SHELL_UID).shizukuCommandUid())
        assertFalse(root.canOfferBrowserDebugging)
    }

    @Test fun shizukuOffersShellSetupBeforeGrantAndRechecksAvailabilityAfterGrant() {
        val waiting = TargetAvailability(TermuxInstallation.NOT_FOUND, "permission_required", ANDROID_SHELL_UID)
        assertTrue(waiting.canOfferShizukuCommands)
        assertNull(waiting.shizukuCommandUid())
        val granted = waiting.copy(shizukuState = "granted")
        assertEquals(ANDROID_SHELL_UID, granted.shizukuCommandUid())
        assertFalse(granted.copy(shizukuState = "stopped").canOfferShizukuCommands)
        assertFalse(granted.copy(shizukuUid = null).canOfferShizukuCommands)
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
            assertFalse(root.canUse("shizuku"))
        }
    }

    @Test fun browserDebuggingRequiresARecognizedServiceUid() {
        for (uid in listOf(null, 1000)) {
            val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, "granted", uid)
            assertFalse(observed.canOfferBrowserDebugging)
            assertTrue(observed.browserDebuggingUnavailableReason.orEmpty().isNotEmpty())
        }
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
        assertFalse(observed.canUse("shizuku"))
        assertEquals(setOf("android"), observed.sessionTargets(setOf("android", "root", "shizuku"), true))
        val verified = observed.copy(rootVerified = true)
        assertEquals(setOf("android"), verified.sessionTargets(setOf("android", "root"), false))
        assertEquals(setOf("android", "root"), verified.sessionTargets(setOf("android"), true))
    }

    @Test fun deniedOrMissingShizukuCannotBecomeAShellTargetWithRootVerification() {
        for (state in listOf("unavailable", "disabled", "stopped", "unsupported", "permission_required", "denied")) {
            for (uid in listOf(null, ROOT_UID, ANDROID_SHELL_UID)) {
                val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, state, uid, rootVerified = true)
                assertNull("state=$state uid=$uid", observed.shizukuCommandUid())
                assertEquals(setOf("android", "root"), observed.sessionTargets(setOf("android", "shizuku"), true))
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
        assertEquals(setOf("android", "termux", "shizuku", "root"), ready.sessionTargets(selected, true))
        val lost = ready.copy(shizukuState = "denied", termuxVerified = false, rootVerified = false)
        assertEquals(setOf("android"), lost.sessionTargets(selected, true))
        assertEquals(setOf("android", "termux", "shizuku", "root"), ready.sessionTargets(selected, true))
        assertEquals(setOf("android", "termux", "shizuku"), selected)
    }
}
