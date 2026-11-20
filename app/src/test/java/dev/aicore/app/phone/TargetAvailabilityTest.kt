package dev.aicore.app.phone

import dev.aicore.app.phone.browser.cdp.OwnedCdpUserService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetAvailabilityTest {
    @Test fun rootCommandsRequireAGrantedRootServiceAndExplicitOptIn() {
        val root = TargetAvailability(TermuxInstallation.READY, "granted", ROOT_UID)
        assertNull(root.shizukuCommandUid(rootOptIn = false))
        assertEquals(ROOT_UID, root.shizukuCommandUid(rootOptIn = true))
        assertNull(root.copy(shizukuState = "denied").shizukuCommandUid(rootOptIn = true))
        assertNull(root.copy(shizukuUid = 1000).shizukuCommandUid(rootOptIn = true))
        assertEquals(ANDROID_SHELL_UID, root.copy(shizukuUid = ANDROID_SHELL_UID).shizukuCommandUid(rootOptIn = false))
        assertFalse(root.canOfferBrowserDebugging)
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

    @Test fun termuxMustBeLaunchableToJoinAllowedTargets() {
        for (state in listOf(TermuxInstallation.NOT_FOUND, TermuxInstallation.DISABLED, TermuxInstallation.NO_LAUNCH_ACTIVITY)) {
            val observed = TargetAvailability(state, "unavailable")
            assertEquals(state != TermuxInstallation.NOT_FOUND, state.installed)
            assertEquals(listOf("android"), observed.initialSelection().toList())
            assertFalse(observed.canUse("termux"))
        }
    }

    @Test fun installedTermuxRemainsFirstAndGrantedShizukuNeedsSelection() {
        val observed = TargetAvailability(TermuxInstallation.READY, "granted")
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
        val observed = TargetAvailability(TermuxInstallation.READY, "granted")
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
    @Test fun rootModeRequiresItsOwnOptIn() {
        val root = TargetAvailability(TermuxInstallation.READY, "granted", ROOT_UID)
        assertEquals(setOf("android"), root.sessionTargets(setOf("android", "shizuku"), rootOptIn = false))
        assertEquals(setOf("android", "shizuku"), root.sessionTargets(setOf("android"), rootOptIn = true))
        val shell = TargetAvailability(TermuxInstallation.READY, "granted", ANDROID_SHELL_UID)
        assertEquals(setOf("android"), shell.sessionTargets(setOf("android"), rootOptIn = true))
        assertEquals(setOf("shizuku"), shell.sessionTargets(setOf("shizuku"), rootOptIn = false))
    }

    @Test fun rememberedRootOptInDoesNotGrantMissingOrDeniedShizuku() {
        for (state in listOf("unavailable", "disabled", "stopped", "unsupported", "permission_required", "denied")) {
            for (uid in listOf(null, ROOT_UID, ANDROID_SHELL_UID)) {
                val observed = TargetAvailability(TermuxInstallation.NOT_FOUND, state, uid)
                assertNull("state=$state uid=$uid", observed.shizukuCommandUid(rootOptIn = true))
                assertEquals("state=$state uid=$uid", setOf("android"),
                    observed.sessionTargets(setOf("android", "shizuku"), rootOptIn = true))
            }
        }
    }

    @Test fun permissionAndModeChangesDoNotMutateTheRememberedSelection() {
        val selected = linkedSetOf("android", "shizuku")
        val root = TargetAvailability(TermuxInstallation.NOT_FOUND, "granted", ROOT_UID)
        assertEquals(setOf("android", "shizuku"), root.sessionTargets(selected, rootOptIn = true))
        assertEquals(setOf("android"), root.copy(shizukuState = "denied").sessionTargets(selected, rootOptIn = true))
        assertEquals(setOf("android"), root.copy(shizukuState = "stopped").sessionTargets(selected, rootOptIn = true))
        assertEquals(setOf("android", "shizuku"), root.sessionTargets(selected, rootOptIn = true))
        assertEquals(setOf("android", "shizuku"), selected)
        assertEquals(setOf("android"), root.sessionTargets(selected, rootOptIn = false))
        assertEquals(setOf("android", "shizuku"),
            root.copy(shizukuUid = ANDROID_SHELL_UID).sessionTargets(selected, rootOptIn = false))
    }

    @Test fun rootPreferenceDoesNotSelectShellModeShizukuAfterAServiceRestart() {
        val selected = setOf("android")
        val root = TargetAvailability(TermuxInstallation.NOT_FOUND, "granted", ROOT_UID)
        assertEquals(setOf("android", "shizuku"), root.sessionTargets(selected, rootOptIn = true))
        assertEquals(selected, root.copy(shizukuState = "stopped").sessionTargets(selected, rootOptIn = true))
        assertEquals(selected, root.copy(shizukuUid = ANDROID_SHELL_UID).sessionTargets(selected, rootOptIn = true))
        assertEquals(setOf("android", "shizuku"), root.sessionTargets(selected, rootOptIn = true))
    }
}
