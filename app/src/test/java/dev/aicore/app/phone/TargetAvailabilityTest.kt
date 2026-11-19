package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetAvailabilityTest {
    @Test fun browserDebuggingSetupRequiresAnAvailableService() {
        for (state in listOf("unavailable", "stopped", "unsupported")) {
            assertFalse(TargetAvailability(false, state).canOfferBrowserDebugging)
        }
        for (state in listOf("permission_required", "denied", "granted")) {
            assertTrue(TargetAvailability(false, state).canOfferBrowserDebugging)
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
