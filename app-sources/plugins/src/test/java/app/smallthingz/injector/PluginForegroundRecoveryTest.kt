package app.smallthingz.injector

import android.app.ApplicationExitInfo
import org.junit.Assert.*
import org.junit.Test

class PluginForegroundRecoveryTest {
    private val desired = DesiredSession("gen", "owner", "enable", 7, 0, 100, "previous")
    private val enable = PluginReceipt("enable", "plugin", "enable", "success", "", 1)
    private val lost = PluginReceipt("@session/owner/lost/plugin", "plugin", "disable", "unknown", "", 2)
    private val restore = PluginReceipt(desired.restoreKey, "plugin", "disable", "running", "", 3)
    private val start = PluginReceipt(desired.startKey, "plugin", "enable", "running", "", 4)

    private fun needed(intents: List<DesiredSession>, exits: List<RecoveryExit> = emptyList(), sdk: Int = 36) =
        recoveryHostNeeded(intents, "current", 7, 200, sdk, exits)

    @Test fun nativeRunOnlyPluginEnableDoesNotInventAnAcquisition() {
        val manifest = PluginManifest.parse("""{"id":"native-run","name":"Native run","version":"1",
            "description":"Explicit run only","backend":"app","runtime":"native",
            "hooks":{"run":"acquire.json","disable":"release.json"}}""")
        assertNull(nativeAcquisitionHook(manifest.hooks, "enable"))
        assertNull(nativeAcquisitionHook(manifest.hooks, "disable"))
        assertEquals("acquire.json", nativeAcquisitionHook(manifest.hooks, "run"))
        assertEquals("enable.json", nativeAcquisitionHook(manifest.hooks.copy(enable = "enable.json"), "enable"))
    }

    @Test fun confirmedRunRecoveryKeepsItsEventAndItsOnceOnlyReceiptFence() {
        val run = enable.copy(event = "run")
        val recoveryRun = start.copy(event = "run")
        assertEquals("run", desired.nativeStartEvent(listOf(run)))
        assertEquals(RecoveryStep.START, dispatch(recoveryRun, listOf(run, recoveryRun)))
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(run, start)))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(enable, recoveryRun)))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(run.copy(status = "unknown"), recoveryRun)))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(recoveryRun)))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(run, recoveryRun), saved = null))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(run, recoveryRun), generation = "other"))
        assertEquals(RecoveryStep.STOP, dispatch(recoveryRun, listOf(run, recoveryRun), approved = false))
        val completed = recoveryRun.copy(status = "success")
        assertEquals(RecoveryStep.STOP, desired.step("gen", true, 7, 200, listOf(run, completed), false, null))
        // The next process may recover the successor only from its own confirmed Run receipt.
        val successor = desired.copy(owner = "next", request = completed.key)
        assertEquals("run", successor.nativeStartEvent(listOf(run, completed)))
        assertEquals(RecoveryStep.START, successor.step("gen", true, 7, 200, listOf(run, completed), false, null))
        assertEquals("success", run.status)
    }

    @Test fun runRecoveryDeferralDoesNotAuthorizeAnEnableOrAnUnconfirmedRetry() {
        val run = enable.copy(event = "run")
        val deferred = start.copy(event = "run", status = "cancelled")
        val retry = start.copy(key = desired.nativeStartKey(listOf(run, deferred)), event = "run", revision = 5)
        assertEquals(RecoveryStep.START, dispatch(retry, listOf(run, deferred, retry)))
        for (state in listOf("success", "unknown", "fail", "running")) {
            assertEquals(RecoveryStep.STOP, dispatch(retry, listOf(run, deferred.copy(status = state), retry)))
        }
        assertEquals(RecoveryStep.STOP, dispatch(retry.copy(event = "enable"), listOf(run, deferred, retry.copy(event = "enable"))))
    }

    @Test fun zeroEnabledOrExplicitlyStoppedOwnersNeverNeedAKeepalive() {
        // Periodic-only enabled plugins contribute no DesiredSession: persisted jobs own their work.
        assertFalse(needed(emptyList()))
        assertTrue(needed(listOf(desired)))
        // Removing exactly the stopped owner's intent immediately eliminates bootstrap authority.
        val intents = mutableListOf(desired)
        intents.removeAll { it.owner == desired.owner }
        assertFalse(needed(intents))
        assertFalse(needed(listOf(desired.copy(process = "current"))))
        assertFalse(needed(listOf(desired.copy(boot = 6))))
        assertFalse(needed(listOf(desired.copy(deadline = 200))))
        assertFalse(needed(listOf(desired.copy(deferred = true))))
    }

    @Test fun packageUpdateAndStickyProcessLossCanRecoverButForceStopCannot() {
        for (reason in listOf(ApplicationExitInfo.REASON_PACKAGE_UPDATED, ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_CRASH)) {
            assertTrue(needed(listOf(desired), listOf(RecoveryExit(reason, 101))))
        }
        for (reason in listOf(ApplicationExitInfo.REASON_USER_STOPPED, ApplicationExitInfo.REASON_USER_REQUESTED)) {
            assertFalse(needed(listOf(desired), listOf(RecoveryExit(reason, 101))))
        }
        // Before API 34 USER_REQUESTED also describes updates. Preserve the conservative fence.
        assertFalse(needed(listOf(desired), listOf(RecoveryExit(ApplicationExitInfo.REASON_USER_REQUESTED, 101)), 33))
    }

    @Test fun anotherServiceInTheSameProcessCannotBootstrapOrConsumeNativeRecoveryIntent() {
        val saved = desired.copy(process = "current", deadline = 5_000, nativeDuration = "1800",
            screenOffBehavior = "pause")
        val before = saved.copy()
        // Coordinator.begin filters eligibleSessions through this gate before creating a
        // runtime/recovery request, so no failed acquire or later-history veto is manufactured.
        assertFalse(needed(listOf(saved)))
        assertEquals(before, saved)
        // Actual process loss leaves the existing ordinary same-boot recovery policy intact.
        assertTrue(recoveryHostNeeded(listOf(saved), "next-process", 7, 200, 36, emptyList()))
        assertEquals(RecoveryStep.START, saved.step("gen", true, 7, 200, listOf(enable), false, null))
    }

    private fun dispatch(operation: PluginReceipt, history: List<PluginReceipt>, root: Boolean = false,
                         owner: String? = null, saved: DesiredSession? = desired, active: Boolean = true,
                         generation: String = "gen", approved: Boolean = true): RecoveryStep =
        recoveryDispatchStep(desired, saved, active, generation, approved, 7, 200, history, root, owner, operation)

    @Test fun nativeStartupRechecksExactDurableIntentApprovalAndRequest() {
        val history = listOf(enable, start)
        assertEquals(RecoveryStep.START, dispatch(start, history))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, saved = null))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, saved = desired.copy(owner = "successor")))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, saved = desired.copy(request = "different")))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, active = false))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, generation = "replacement"))
        assertEquals(RecoveryStep.STOP, dispatch(start, history, approved = false))
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(start)))
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(enable.copy(status = "unknown"), start)))
        val arbitrary = start.copy(key = "new-user-request")
        assertEquals(RecoveryStep.STOP, dispatch(arbitrary, listOf(enable, arbitrary)))
        val stop = start.copy(key = "explicit-stop", event = "disable", status = "success", revision = 5)
        assertEquals(RecoveryStep.STOP, dispatch(start, history + stop))
    }

    @Test fun rootUpdateRestoresOnceThenStartsOnlyItsOneSuccessor() {
        val history = mutableListOf(enable, lost, restore)
        val originals = history.take(2)
        assertEquals(RecoveryStep.RESTORE, dispatch(restore, history, root = true, owner = desired.owner))
        // Success alone is insufficient until the journal is retired.
        history[2] = restore.copy(status = "success")
        history += start
        assertEquals(RecoveryStep.STOP, dispatch(start, history, root = true, owner = desired.owner))
        assertEquals(RecoveryStep.START, dispatch(start, history, root = true))
        history[3] = start.copy(status = "success")
        assertEquals(RecoveryStep.STOP, dispatch(history[3], history, root = true))
        assertEquals(RecoveryStep.STOP, desired.step("gen", true, 7, 200, history, true, null, true))
        assertEquals(originals, history.take(2))
    }

    @Test fun interruptedOrRivalRecoveryCannotBeExcludedFromAdmission() {
        for (status in listOf("running", "waiting", "unknown", "fail", "cancelled")) {
            val history = listOf(enable, lost, restore.copy(status = status), start)
            assertEquals(RecoveryStep.STOP, dispatch(start, history, root = true))
        }
        val rival = start.copy(key = "@recovery/other/start", revision = 5)
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(enable, start, rival)))
        assertEquals(RecoveryStep.STOP, dispatch(start, listOf(enable)))
    }

    @Test fun journalProvenanceDoesNotRelaxTheReservedReceiptOrUserStopFence() {
        val confirmed = enable.copy(generation = "gen")
        val reserved = start.copy(generation = "gen")
        val history = listOf(confirmed, reserved.copy())
        assertEquals(RecoveryStep.START, dispatch(reserved, history))
        // The former null-generation reservation must still fail: the caller must reserve
        // the same generation as the journal, rather than ignoring provenance here.
        for (changed in listOf(reserved.copy(generation = null), reserved.copy(generation = "other"),
            reserved.copy(revision = reserved.revision + 1), reserved.copy(status = "success"),
            reserved.copy(id = "other"), reserved.copy(message = "different"))) {
            assertEquals(RecoveryStep.STOP, dispatch(changed, history))
        }
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history, generation = "replacement"))
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history, approved = false))
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history, saved = null))
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history, active = false))
        val stopped = reserved.copy(key = "user-disable", event = "disable", status = "success", revision = 5)
        val rival = reserved.copy(key = "@recovery/other/start", revision = 5)
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history + stopped))
        assertEquals(RecoveryStep.STOP, dispatch(reserved, history + rival))
        val restoring = restore.copy(generation = "gen")
        assertEquals(RecoveryStep.RESTORE, dispatch(restoring, listOf(confirmed, restoring.copy()),
            root = true, owner = desired.owner))
        assertEquals(RecoveryStep.STOP, dispatch(restoring.copy(generation = null), listOf(confirmed, restoring),
            root = true, owner = desired.owner))
    }

    @Test fun legacyBatteryReceiptRequiresIndependentExactOwnerOrRestorationProof() {
        fun matches(receiptGeneration: String?, journalGeneration: String? = null, owner: String? = null,
                    restored: String? = null, root: Boolean = true) = recoveryRequestGenerationMatches(
            receiptGeneration, desired, root, journalGeneration, owner, restored)
        assertTrue(matches("gen"))
        assertFalse(matches("old", "gen", "owner", "gen"))
        assertFalse(matches(null))
        assertTrue(matches(null, "gen", "owner"))
        assertFalse(matches(null, "gen", "other"))
        assertFalse(matches(null, "old", "owner"))
        assertTrue(matches(null, restored = "gen"))
        assertFalse(matches(null, restored = "old"))
        assertFalse(matches(null, "gen", "owner", root = false))
    }
}
