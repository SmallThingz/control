package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTargetDisplayTest {
    private val eligible = PhoneTargetSelection(setOf("android", "termux"), 2000)
    private val retained = PhoneTargetSelection(setOf("android", "shizuku", "root"), 0)

    @Test fun recoveringBeforePairingDisplaysTheEntireSavedSelectionAsPending() {
        val display = displayPhoneTargets(eligible, active = null, retained = retained)

        assertEquals(retained.targets, display.checked)
        assertEquals(retained.targets, display.pending)
        assertEquals(retained.shizukuUid, display.shizukuUid)
        assertFalse(display.showsPendingLabel("shizuku"))
    }

    @Test fun partialRecoveryMarksOnlyTargetsAwaitingAdmission() {
        val display = displayPhoneTargets(eligible, PhoneTargetSelection(setOf("android"), null), retained)

        assertEquals(retained.targets, display.checked)
        assertEquals(setOf("shizuku", "root"), display.pending)
        assertEquals(retained.shizukuUid, display.shizukuUid)
        assertFalse(display.showsPendingLabel("android"))
        assertTrue(display.showsPendingLabel("shizuku"))
        assertTrue(display.showsPendingLabel("root"))

        val recovered = displayPhoneTargets(eligible, retained, retained)
        assertEquals(retained.targets, recovered.checked)
        assertTrue(recovered.pending.isEmpty())
    }

    @Test fun idleAndAttendedSelectionsDoNotInventRecoveryTargets() {
        val idle = displayPhoneTargets(eligible, active = null, retained = null)
        assertEquals(eligible.targets, idle.checked)
        assertTrue(idle.pending.isEmpty())

        val attended = PhoneTargetSelection(setOf("shizuku"), 0)
        val active = displayPhoneTargets(eligible, attended, retained = null)
        assertEquals(attended.targets, active.checked)
        assertEquals(attended.shizukuUid, active.shizukuUid)
        assertTrue(active.pending.isEmpty())
    }
}
