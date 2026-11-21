package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryOptimizationAccessTest {
    @Test fun openingThenDecliningOrCancellingLeavesOptimizationOn() {
        val phone = Fixture(exempt = false)
        assertTrue(phone.access.open())
        assertEquals(listOf("request"), phone.launched)
        // Android supplies no result. No intermediate launch changes the permission state.
        assertEquals(false, phone.access.exempt())
    }

    @Test fun rereadsGrantAndRevocationAndOpensManagementForAnExistingExemption() {
        val phone = Fixture(exempt = false)
        assertTrue(phone.access.open())
        phone.exempt = true
        assertEquals(true, phone.access.exempt())
        assertTrue(phone.access.open())
        assertEquals(listOf("request", "settings"), phone.launched)

        phone.exempt = false
        assertEquals(false, phone.access.exempt())
    }

    @Test fun aMissingRequestHandlerFallsBackToTheSystemSettingsList() {
        val phone = Fixture(exempt = false, requestAvailable = false)
        assertTrue(phone.access.open())
        assertEquals(listOf("request", "settings"), phone.launched)
        assertEquals(false, phone.access.exempt())

        val noHandlers = Fixture(exempt = false, requestAvailable = false, settingsAvailable = false)
        assertFalse(noHandlers.access.open())
        assertEquals(listOf("request", "settings"), noHandlers.launched)
        assertEquals(false, noHandlers.access.exempt())
    }

    @Test fun anUnknownStatusStaysUnknownWhenSettingsAreUnavailable() {
        val phone = Fixture(exempt = null, settingsAvailable = false)
        assertFalse(phone.access.open())
        assertEquals(listOf("settings"), phone.launched)
        assertNull(phone.access.exempt())
    }

    private class Fixture(
        var exempt: Boolean?,
        requestAvailable: Boolean = true,
        settingsAvailable: Boolean = true,
    ) {
        val launched = mutableListOf<String>()
        val access = BatteryOptimizationAccess(
            readExemption = { exempt },
            openRequest = {
                launched += "request"
                requestAvailable
            },
            openSettings = {
                launched += "settings"
                settingsAvailable
            },
        )
    }
}
