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

    @Test fun restorationFailureReadmitsTheDeferredForegroundRefreshOnce() {
        val refresh = DeferredRequestedTargetRefresh()
        assertFalse(refresh.request(foreground = true, paired = false, restoring = true))
        repeat(4) {
            assertFalse(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = true))
        }
        assertTrue(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = false))
        assertTrue(refresh.request(foreground = true, paired = false, restoring = false))
        assertFalse(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = false))
    }

    @Test fun successfulRestorationWaitsForDetachAndGrantRetirementBeforeRefresh() {
        val refresh = DeferredRequestedTargetRefresh()
        assertFalse(refresh.request(foreground = true, paired = false, restoring = true))
        // Service attaches the real existing session; it retains exclusive probe ownership.
        assertFalse(refresh.onEligibilityChanged(foreground = true, paired = true, restoring = false))
        // The session may detach before the background restoration grant is retired.
        assertFalse(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = true))
        assertTrue(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = false))
        assertFalse(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = false))
    }

    @Test fun hiddenOrRetiredForegroundCannotReplayAnOldDeferredRefresh() {
        val refresh = DeferredRequestedTargetRefresh()
        assertFalse(refresh.request(foreground = true, paired = true, restoring = false))
        assertFalse(refresh.onEligibilityChanged(foreground = false, paired = false, restoring = false))
        refresh.retire()
        assertFalse(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = false))
        assertFalse(refresh.request(foreground = false, paired = false, restoring = true))
        assertFalse(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = false))
        // Ordinary onResume starts its own current-state consideration.
        assertTrue(refresh.request(foreground = true, paired = false, restoring = false))
        assertFalse(refresh.onEligibilityChanged(foreground = true, paired = false, restoring = false))
    }

    @Test fun rootRestoreRetriesOnlyAbsentOrCancelledObservations() {
        val requested = RootTargetPreference.restore(true, false)
        for (failure in listOf(RootShell.Failure.CANCELLED, RootShell.Failure.MISSING_EXECUTABLE)) {
            val restore = RootRestoreProbeAdmission()
            assertTrue(restore.needsRestoreCheck)
            val first = restore.begin()
            assertTrue(restore.checking)
            assertFalse(restore.needsRestoreCheck)
            assertTrue(restore.finish(first, RootShell.Verification(RootShell.Identity.UNAVAILABLE, failure)))
            assertFalse(restore.checking)
            assertTrue(restore.needsRestoreCheck)
            // The caller may now admit a later ordinary readiness observation.
            val second = restore.begin()
            assertFalse(restore.finish(first, RootShell.Verification(RootShell.Identity.VERIFIED)))
            assertTrue(restore.checking)
            assertFalse(restore.needsRestoreCheck)
            assertTrue(restore.finish(second, RootShell.Verification(RootShell.Identity.VERIFIED)))
            assertFalse(restore.needsRestoreCheck)
            assertEquals(RootTargetPreference(true, false), requested)
        }
    }

    @Test fun rootRestoreDoesNotRepeatTerminalProofFailuresOrAdmitStaleResults() {
        val requested = RootTargetPreference.restore(true, true)
        val terminal = RootShell.Failure.entries - setOf(RootShell.Failure.CANCELLED, RootShell.Failure.MISSING_EXECUTABLE)
        for (failure in terminal) {
            val restore = RootRestoreProbeAdmission()
            val first = restore.begin()
            assertTrue(restore.finish(first, RootShell.Verification(RootShell.Identity.UNVERIFIED, failure)))
            assertFalse(restore.needsRestoreCheck)
            assertFalse(restore.finish(first, RootShell.Verification(RootShell.Identity.UNAVAILABLE, RootShell.Failure.CANCELLED)))
            assertFalse(restore.needsRestoreCheck)
            assertEquals(RootTargetPreference(true, true), requested)
            // User explicitly deselecting/reselecting retires the old ticket.
            restore.reset()
            val second = restore.begin()
            restore.reset()
            val third = restore.begin()
            assertFalse(restore.finish(second, RootShell.Verification(RootShell.Identity.VERIFIED)))
            assertTrue(restore.checking)
            assertTrue(restore.finish(third, RootShell.Verification(RootShell.Identity.VERIFIED)))
            assertFalse(restore.needsRestoreCheck)
        }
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
