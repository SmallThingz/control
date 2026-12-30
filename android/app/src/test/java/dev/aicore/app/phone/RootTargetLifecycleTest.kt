package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class RootTargetLifecycleTest {
    @Test fun savedChoiceProbeBackendAndOperationAuthorityRemainSeparate() {
        val saved = RootTargetPreference.restore(true, true)
        val selected = setOf("android", "termux")
        val requested = PhoneTargetSelection(selected + "root", null)
        val initial = TargetAvailability(TermuxInstallation.UNKNOWN, "unavailable")
        val android = PhoneTargetSelection(setOf("android"), null)
        val loading = displayPhoneTargets(android, null, null, requested)
        assertTrue(saved.requested)
        assertTrue(saved.previouslyVerified)
        assertEquals(requested.targets, loading.checked)
        assertEquals(setOf("root", "termux"), loading.pending)
        assertEquals(android.targets, initial.sessionTargets(selected, saved.requested, null))

        val owner = PhoneSessionOwnership<Any>()
        assertTrue(owner.attach(Any()))
        assertTrue(owner.transferTo(Any()))
        var lease = true
        val admission = PhoneCommandAdmission({ owner.isActive }, { true }, { false }, { lease })
        fun rejection(target: String, live: TargetAvailability, exposed: Set<String>) =
            owner.dispatchRejection(admission.isAllowed(), target in exposed && live.canUse(target),
                foregroundFocused = false, backgroundPromoted = lease, requiresVisible = false)
        // A remembered previous UID-0 proof is not current exposure or authorization.
        assertEquals("unavailable", rejection("root", initial, android.targets))
        assertEquals("unavailable", rejection("termux", initial, android.targets))

        val probe = RootRestoreProbeAdmission()
        val ticket = probe.begin()
        val rootProof = RootShell.verification(ShellResult.completed(ROOT_UID, 0, "0\n/\n", false))
        assertEquals(RootShell.Identity.VERIFIED, rootProof.identity)
        assertTrue(probe.finish(ticket, rootProof))
        val rootReady = initial.copy(rootVerified = true)
        assertEquals(setOf("android", "root"), rootReady.sessionTargets(selected, saved.requested, null))
        // Current backend grant can still be Android-only. A valid probe
        // cannot silently expand a grant that never approved root or Termux.
        var additions: Set<String>? = null
        refreshBackgroundTargets(android.targets, android.targets, { lease },
            termux = { error("unapproved Termux probe") }, root = { error("unapproved root probe") },
            shizukuUid = { null }) { verified, _, existing ->
            assertTrue(existing)
            additions = verified
        }
        assertEquals(emptySet<String>(), additions)
        assertEquals("unavailable", rejection("root", rootReady, android.targets))

        refreshBackgroundTargets(requested.targets, android.targets, { lease },
            termux = { it(false) }, root = { it(rootProof.identity == RootShell.Identity.VERIFIED) },
            shizukuUid = { null }) { verified, _, existing ->
            assertTrue(existing)
            additions = verified
        }
        val exposed = android.targets + requireNotNull(additions)
        assertEquals(setOf("android", "root"), exposed)
        assertNull(rejection("root", rootReady, exposed))
        assertEquals("unavailable", rejection("termux", rootReady, exposed))
        // Actual operation still has an independent owner lease and UID guard.
        val guarded = RootShell.script(ShellCommand("/system/bin/id", listOf("-u"), "/"), "fixture")
        assertTrue(guarded.startsWith("[ \"\$(/system/bin/id -u)\" = 0 ] || exit 126\n"))
        lease = false
        assertEquals("cancelled", rejection("root", rootReady, exposed))

        val termux = TermuxPackageTransition()
        termux.removed(forReplacement = true)
        assertEquals(TermuxInstallation.UNKNOWN, termux.installation { TermuxInstallation.READY })
        assertEquals(setOf("android", "termux"), selected)
        termux.addedOrReplaced()
        assertEquals(TermuxInstallation.READY, termux.installation { TermuxInstallation.READY })
        val ready = rootReady.copy(termuxInstallation = TermuxInstallation.READY, termuxVerified = true)
        assertEquals(requested.targets, ready.sessionTargets(selected, saved.requested, null))
        val off = saved.request(false)
        assertFalse(off.requested)
        assertFalse(off.previouslyVerified)
        assertEquals(selected, ready.sessionTargets(selected, off.requested, null))
    }

    @Test fun backgroundInterruptedObservationDoesNotConsumeExistingApprovedRetry() {
        val foreground = RootRestoreProbeAdmission()
        val background = BackgroundRootProbeAdmission()
        val executable = "/fixture/su" to 10L
        val cancelled = RootShell.verification(ShellResult("unknown",
            observationFailure = ShellObservationFailure.CANCELLED))
        assertEquals(RootShell.Identity.UNVERIFIED, cancelled.identity)
        assertEquals(RootShell.Failure.CANCELLED, cancelled.failure)
        assertTrue(background.shouldCheck(executable))
        background.observed(executable, cancelled)
        assertTrue(background.shouldCheck(executable))
        assertTrue(foreground.finish(foreground.begin(), cancelled))
        assertTrue(foreground.needsRestoreCheck)

        val missing = RootShell.Verification(RootShell.Identity.UNAVAILABLE, RootShell.Failure.MISSING_EXECUTABLE)
        background.observed(executable, missing)
        assertTrue(background.shouldCheck(executable))
        assertTrue(foreground.finish(foreground.begin(), missing))
        assertTrue(foreground.needsRestoreCheck)

        // A genuine terminal failure still suppresses repeated attempts for
        // one executable. No polling, grant or fake root is introduced.
        val terminal = RootShell.verification(ShellResult.completed(ROOT_UID, 1, "0\n/\n", false))
        assertEquals(RootShell.Identity.UNVERIFIED, terminal.identity)
        background.observed(executable, terminal)
        assertFalse(background.shouldCheck(executable))
        assertTrue(foreground.finish(foreground.begin(), terminal))
        assertFalse(foreground.needsRestoreCheck)
        assertTrue(background.shouldCheck(executable.first to 11L))
        assertFalse(background.shouldCheck(null))
        assertTrue(background.shouldCheck(executable))
        background.observed(executable, terminal)
        background.reset()
        assertTrue(background.shouldCheck(executable))
    }
}
