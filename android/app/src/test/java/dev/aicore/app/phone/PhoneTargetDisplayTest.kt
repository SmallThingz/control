package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTargetDisplayTest {
    private val eligible = PhoneTargetSelection(setOf("android", "termux"), 2000)
    private val retained = PhoneTargetSelection(setOf("android", "shizuku", "root"), 0)

    @Test fun idleRestartShowsRequestedRootAndTermuxBeforeEitherProbe() {
        val wanted = PhoneTargetSelection(setOf("android", "termux", "root"), null)
        val android = PhoneTargetSelection(setOf("android"), null)
        val loading = displayPhoneTargets(android, null, null, wanted)
        assertEquals(wanted.targets, loading.checked)
        assertEquals(setOf("termux", "root"), loading.pending)
        assertTrue(loading.showsPendingLabel("root"))
        val termuxReady = displayPhoneTargets(PhoneTargetSelection(setOf("android", "termux"), null), null, null, wanted)
        assertEquals(wanted.targets, termuxReady.checked)
        assertEquals(setOf("root"), termuxReady.pending)
        val rootReady = displayPhoneTargets(PhoneTargetSelection(setOf("android", "root"), null), null, null, wanted)
        assertEquals(wanted.targets, rootReady.checked)
        assertEquals(setOf("termux"), rootReady.pending)
        val bothReady = displayPhoneTargets(wanted, null, null, wanted)
        assertEquals(wanted.targets, bothReady.checked)
        assertTrue(bothReady.pending.isEmpty())
    }

    @Test fun actualAbsenceDoesNotErasePreferenceOrAdmitTheUnavailableTarget() {
        val wanted = PhoneTargetSelection(setOf("termux", "root"), null)
        val noLiveProof = PhoneTargetSelection(emptySet(), null)
        val absent = displayPhoneTargets(noLiveProof, null, null, wanted, setOf("termux", "root"))
        assertEquals(wanted.targets, absent.checked)
        assertEquals(wanted.targets, absent.unavailable)
        assertTrue(absent.pending.isEmpty())
        val loading = displayPhoneTargets(noLiveProof, null, null, wanted)
        assertTrue(loading.showsPendingLabel("root"))
        val off = displayPhoneTargets(noLiveProof, null, null, noLiveProof)
        assertTrue(off.checked.isEmpty())
    }

    @Test fun requestedRootDoesNotManufacturePriorSuccessfulOptIn() {
        assertEquals(RootTargetPreference(true, true), RootTargetPreference.restore(null, true))
        assertEquals(RootTargetPreference(false, false), RootTargetPreference.restore(null, false))
        val pending = RootTargetPreference(false, false).request(true)
        assertEquals(RootTargetPreference(true, false), pending)
        assertEquals(pending, RootTargetPreference.restore(true, false))
        assertEquals(RootTargetPreference(true, true), pending.verified())
        val off = pending.request(false)
        assertEquals(off, off.verified())
        assertEquals(RootTargetPreference(false, false), RootTargetPreference.restore(false, true))
    }

    @Test fun lateProbeCannotReenableAfterExplicitOffOrReselect() {
        val probe = TargetProbeAdmission()
        val old = probe.begin()
        assertTrue(probe.checking)
        probe.cancel()
        assertFalse(probe.finish(old))
        val next = probe.begin()
        assertFalse(probe.finish(old))
        assertTrue(probe.checking)
        assertTrue(probe.finish(next))
        assertFalse(probe.finish(next))
        assertFalse(probe.checking)
        // Root and Termux probes can complete independently and in either order.
        val other = TargetProbeAdmission()
        val root = probe.begin()
        val termux = other.begin()
        assertTrue(other.finish(termux))
        assertTrue(probe.checking)
        assertTrue(probe.finish(root))
    }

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
