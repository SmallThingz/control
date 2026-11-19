package dev.aicore.app.phone

import dev.aicore.app.phone.browser.cdp.OwnedCdpUserService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetAvailabilityTest {
    @Test fun browserDebuggingSetupRequiresAnAvailableShellService() {
        val shell = OwnedCdpUserService.SHELL_UID
        for (state in listOf("unavailable", "stopped", "unsupported")) {
            val observed = TargetAvailability(false, state, shell)
            assertFalse(observed.canOfferBrowserDebugging)
            assertNull(observed.browserDebuggingUnavailableReason)
        }
        for (state in listOf("permission_required", "denied", "granted")) {
            val observed = TargetAvailability(false, state, shell)
            assertTrue(observed.canOfferBrowserDebugging)
            assertNull(observed.browserDebuggingUnavailableReason)

            val root = TargetAvailability(false, state, 0)
            assertFalse(root.canOfferBrowserDebugging)
            assertTrue(root.browserDebuggingUnavailableReason.orEmpty().contains("root"))
            assertEquals(state == "granted", root.canUse("shizuku"))
        }
    }

    @Test fun browserDebuggingRequiresARecognizedServiceUid() {
        for (uid in listOf(null, 1000)) {
            val observed = TargetAvailability(false, "granted", uid)
            assertFalse(observed.canOfferBrowserDebugging)
            assertTrue(observed.browserDebuggingUnavailableReason.orEmpty().isNotEmpty())
        }
    }

    @Test fun missingTermuxDefaultsToAndroid() {
        assertEquals(listOf("android"), TargetAvailability(false, "unavailable").defaults().toList())
    }

    @Test fun installedTermuxRemainsFirstAndGrantedShizukuNeedsSelection() {
        val observed = TargetAvailability(true, "granted")
        assertEquals(listOf("termux", "android"), observed.defaults().toList())
        assertEquals(setOf("shizuku"), observed.effective(setOf("shizuku")))
        assertEquals(emptySet<String>(), observed.effective(emptySet()))
    }

    @Test fun lostCapabilitiesAreUnavailableToPreviouslyAllowedRequests() {
        val selected = setOf("termux", "android", "shizuku")
        for (state in listOf("unavailable", "permission_required", "stopped", "unsupported", "denied")) {
            val observed = TargetAvailability(false, state)
            assertEquals(setOf("android"), observed.effective(selected))
            assertFalse(observed.canUse("shizuku"))
            assertFalse(observed.canUse("termux"))
        }
    }
}
