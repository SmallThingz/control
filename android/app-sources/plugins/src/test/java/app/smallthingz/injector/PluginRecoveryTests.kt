package app.smallthingz.injector

import android.app.ApplicationExitInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val desired = DesiredSession("gen", "nonce", "original", 3, 200, 42, "old-process")
    private val enabled = PluginReceipt("original", "plugin", "enable", "success", "", 1)
    private val lost = PluginReceipt("@session/nonce/lost/plugin", "plugin", "disable", "unknown", "", 2)
    private val restored = lost.copy(key = desired.restoreKey, status = "success", revision = 3)

    private fun step(vararg receipts: PluginReceipt, owner: String? = "nonce", root: Boolean = true, rootChecked: Boolean = true) =
        desired.step("gen", true, 3, 100, receipts.toList(), root, owner, rootChecked)

    @Test fun recoveryRequiresAReceiptThatCanEstablishTheSession() {
        for (event in listOf("enable", "run")) {
            val receipt = enabled.copy(event = event)
            assertEquals(RecoveryStep.START, step(receipt, root = false))
            assertEquals(RecoveryStep.RESTORE, step(receipt))
        }
        val configure = enabled.copy(event = "configure")
        assertEquals(RecoveryStep.RESTORE, step(configure))
        assertEquals(RecoveryStep.STOP, step(configure, root = false))
        val disable = enabled.copy(event = "disable")
        assertEquals(RecoveryStep.STOP, step(disable))
        assertEquals(RecoveryStep.STOP, step(disable, root = false))
    }

    @Test fun lostConfirmedRootOwnerMustRestoreBeforeOneSuccessor() {
        assertEquals(RecoveryStep.RESTORE, step(enabled, lost))
        assertEquals(RecoveryStep.STOP, step(enabled, lost, owner = null))
        assertEquals(RecoveryStep.STOP, step(enabled, lost, restored))
        assertEquals(RecoveryStep.START, step(enabled, lost, restored, owner = null))
        for (status in listOf("running", "success", "unknown", "fail")) {
            val start = enabled.copy(key = desired.startKey, status = status, revision = 4)
            assertEquals(RecoveryStep.STOP, step(enabled, lost, restored, start, owner = null))
        }
    }

    @Test fun unavailableRootLeavesRestoreUnreservedUntilEligibleForegroundCheck() {
        val history = mutableListOf(enabled, lost)
        val original = history.toList()
        var owner: String? = desired.owner
        var restores = 0
        var successors = 0
        fun reopen(rootReady: Boolean) {
            fun decide(checked: Boolean) = desired.step("gen", true, 3, 100, history, true, owner, checked)
            check(decide(false) != RecoveryStep.RESTORE)
            if (!rootReady || decide(false) != RecoveryStep.CHECK_ROOT) return
            when (decide(true)) {
                RecoveryStep.RESTORE -> {
                    restores++
                    history.add(restored)
                    owner = null
                }
                RecoveryStep.START -> {
                    successors++
                    history.add(enabled.copy(key = desired.startKey, revision = 4))
                }
                else -> Unit
            }
        }
        reopen(false)
        assertEquals(original, history)
        assertEquals(0, restores)
        repeat(3) { reopen(true) }
        assertEquals(1, restores)
        assertEquals(1, successors)
        assertEquals(original, history.take(2))
    }

    @Test fun restoredRootSessionWaitsForRootBeforeReservingSuccessor() {
        val history = arrayOf(enabled, lost, restored)
        assertEquals(RecoveryStep.CHECK_ROOT, step(*history, owner = null, rootChecked = false))
        assertEquals(RecoveryStep.START, step(*history, owner = null, rootChecked = true))
        val uncertain = enabled.copy(key = desired.startKey, status = "unknown", revision = 4)
        assertEquals(RecoveryStep.STOP, step(*history, uncertain, owner = null, rootChecked = true))
        assertEquals(RecoveryStep.START, step(enabled, owner = null, root = false, rootChecked = false))
    }

    @Test fun grantedRootCannotSupersedeStopReplacementBootOrAmbiguousDispatch() {
        val history = listOf(enabled, lost)
        fun decide(gen: String = "gen", boot: Int = 3, approved: Boolean = true,
                   owner: String = "nonce", entries: List<PluginReceipt> = history) =
            desired.step(gen, approved, boot, 100, entries, true, owner, rootChecked = true)
        assertEquals(RecoveryStep.STOP, decide(gen = "new"))
        assertEquals(RecoveryStep.STOP, decide(boot = 4))
        assertEquals(RecoveryStep.STOP, decide(approved = false))
        assertEquals(RecoveryStep.STOP, decide(owner = "replacement"))
        assertEquals(RecoveryStep.STOP, decide(entries = history + restored.copy(key = "user-stop")))
        for (status in listOf("running", "unknown")) {
            assertEquals(RecoveryStep.STOP, decide(entries = history + restored.copy(status = status)))
        }
    }

    @Test fun interruptedRestorationNeverDispatchesAgain() {
        for (status in listOf("running", "unknown", "fail", "cancelled")) {
            val interrupted = restored.copy(status = status)
            for (owner in listOf("nonce", null)) {
                assertEquals(RecoveryStep.STOP, step(enabled, lost, interrupted, owner = owner))
            }
        }
        assertEquals(RecoveryStep.STOP, step(enabled.copy(status = "unknown"), lost))
        assertEquals(RecoveryStep.STOP, step(enabled, lost, owner = "another-nonce"))
    }

    @Test fun disableOrUncertainEditSupersedesConfirmedIntent() {
        for (event in listOf("disable", "run", "configure")) {
            val user = restored.copy(key = "explicit", event = event, status = "unknown", revision = 4)
            assertEquals(RecoveryStep.STOP, step(enabled, lost, restored, user, owner = null))
            assertEquals(RecoveryStep.STOP, step(enabled, user, root = false))
        }
    }

    @Test fun acknowledgedOrRejectedSettingsPreserveOwnerRecovery() {
        for (status in listOf("success", "fail")) {
            val settings = enabled.copy(key = "edit", event = "configure", status = status, revision = 2)
            assertEquals(RecoveryStep.START, step(enabled, settings, root = false))
            assertEquals(RecoveryStep.RESTORE, step(enabled, settings))
        }
    }

    @Test fun nativeRecoveryRequiresSameBootGenerationApprovalAndUnexpiredDeadline() {
        fun native(gen: String = "gen", approved: Boolean = true, boot: Int = 3, now: Long = 199) =
            desired.step(gen, approved, boot, now, listOf(enabled), false, null)
        assertEquals(RecoveryStep.START, native())
        assertEquals(RecoveryStep.STOP, native(gen = "replacement"))
        assertEquals(RecoveryStep.STOP, native(boot = 4))
        assertEquals(RecoveryStep.STOP, native(approved = false))
        assertEquals(RecoveryStep.STOP, native(now = 200))
    }

    @Test fun nativeForegroundDeferralAllowsDistinctRetryAndKeepsUncertainOrStoppedStartsFenced() {
        val native = desired.copy(deadline = 0, nativeDuration = "indefinite", screenOffBehavior = "pause")
        val deferred = enabled.copy(key = native.startKey, status = "cancelled", revision = 2)
        assertEquals(RecoveryStep.START, native.step("gen", true, 3, 100, listOf(enabled, deferred), false, null))
        val retryKey = native.nativeStartKey(listOf(enabled, deferred))
        assertNotEquals(native.startKey, retryKey)
        val retry = deferred.copy(key = retryKey, revision = 3)
        val history = listOf(enabled, deferred)
        assertEquals(retryKey, native.nativeStartKey(history + retry.copy(status = "running")))
        assertEquals(RecoveryStep.START, native.step("gen", true, 3, 100, history + retry, false, null))
        assertNotEquals(retryKey, native.nativeStartKey(history + retry))
        for (status in listOf("running", "waiting", "unknown", "fail", "success")) {
            val fenced = history + retry.copy(status = status)
            assertEquals(RecoveryStep.STOP, native.step("gen", true, 3, 100, fenced, false, null))
        }
        val stop = retry.copy(key = "explicit-stop", event = "disable", status = "success")
        assertEquals(RecoveryStep.STOP, native.step("gen", true, 3, 100, history + stop, false, null))
        assertEquals(RecoveryStep.STOP, step(enabled, lost, restored, deferred.copy(revision = 4), owner = null))
    }

    @Test fun pausedNativeIntentSurvivesUpdateOnlyWithinItsBootAndWithoutStop() {
        val paused = desired.copy(deadline = 0, nativeDuration = "3600", screenOffBehavior = "pause",
            pausedRemainingMs = 3_540_000)
        val update = RecoveryExit(ApplicationExitInfo.REASON_PACKAGE_UPDATED, paused.recordedAt + 1)
        assertEquals(ExitDecision.CONTINUE, exitDecision(34, listOf(update), paused))
        assertEquals(RecoveryStep.START, paused.step("gen", true, 3, 90_000_000, listOf(enabled), false, null))
        assertEquals(RecoveryStep.STOP, paused.step("gen", true, 4, 90_000_000, listOf(enabled), false, null))
        val stop = enabled.copy(key = "stop", event = "disable", revision = 2)
        assertEquals(RecoveryStep.STOP, paused.step("gen", true, 3, 90_000_000, listOf(enabled, stop), false, null))
    }

    @Test fun malformedNativeLeaseMetadataCannotAuthorizeRecovery() {
        val paused = desired.copy(deadline = 0, nativeDuration = "3600", screenOffBehavior = "pause",
            pausedRemainingMs = 3_540_000)
        for (invalid in listOf(paused.copy(pausedRemainingMs = -1), paused.copy(pausedRemainingMs = 0),
            paused.copy(pausedRemainingMs = 3_600_001), paused.copy(deadline = 500_000),
            paused.copy(screenOffBehavior = "invalid"),
            paused.copy(nativeDuration = "indefinite"), paused.copy(nativeDuration = null),
            paused.copy(screenOffBehavior = null), paused.copy(pausedRemainingMs = null))) {
            assertEquals(RecoveryStep.STOP, invalid.step("gen", true, 3, 100, listOf(enabled), false, null))
        }
        assertTrue(paused.copy(nativeDuration = "indefinite", pausedRemainingMs = 0).validNativeLease())
        assertTrue(paused.copy(screenOffBehavior = "turn_off").validNativeLease())
        assertTrue(paused.copy(screenOffBehavior = "restart").validNativeLease())
        assertTrue(paused.copy(screenOffBehavior = "restart", pausedRemainingMs = 3_600_000).validNativeLease())
    }

    @Test fun failedPreferenceRemovalRevokesOnlyThatOwnerEvenAcrossProcessRestart() {
        val directory = temp.newFolder()
        val owner = UUID.randomUUID().toString()
        val successor = UUID.randomUUID().toString()
        val fence = NativeRecoveryFence()
        assertNotNull(fence.clear(directory, owner) { false })
        assertTrue(fence.blocks(directory, owner))
        assertTrue(NativeRecoveryFence().blocks(directory, owner))
        assertFalse(NativeRecoveryFence().blocks(directory, successor))
        assertNull(fence.clear(directory, successor) { true })
        assertFalse(fence.blocks(directory, successor))
    }

    @Test fun doubleWriteFailureStillRevokesTheInProcessOwnerAndRetainsTheCause() {
        val unavailable = temp.newFile()
        val owner = UUID.randomUUID().toString()
        val fence = NativeRecoveryFence()
        val failure = IllegalStateException("preferences unavailable")
        assertSame(failure, fence.clear(unavailable, owner) { throw failure })
        assertTrue(fence.blocks(unavailable, owner))
        assertEquals(1, failure.suppressed.size)
    }

    @Test fun ambiguousExitDefersOnlyTheAffectedIntent() {
        val requested = RecoveryExit(ApplicationExitInfo.REASON_USER_REQUESTED, desired.recordedAt)
        for (sdk in 30..33) assertEquals(ExitDecision.DEFER, exitDecision(sdk, listOf(requested), desired))
        val retained = desired.copy(deferred = true)
        assertEquals(ExitDecision.DEFER, exitDecision(34, emptyList(), retained))
        assertEquals(RecoveryStep.STOP, retained.step("gen", true, 3, 100, listOf(enabled), false, null))
        assertEquals(ExitDecision.CONTINUE, exitDecision(33, listOf(requested), desired.copy(recordedAt = requested.timestamp + 1)))
    }

    @Test fun explicitExitAndDedicatedUpdateUseTheirPlatformMeanings() {
        fun exit(reason: Int) = RecoveryExit(reason, desired.recordedAt + 1)
        val requested = exit(ApplicationExitInfo.REASON_USER_REQUESTED)
        val stopped = exit(ApplicationExitInfo.REASON_USER_STOPPED)
        assertEquals(ExitDecision.CLEAR, exitDecision(30, listOf(requested, stopped), desired))
        assertEquals(ExitDecision.CLEAR, exitDecision(34, listOf(requested), desired))
        assertEquals(ExitDecision.CONTINUE, exitDecision(34, listOf(exit(ApplicationExitInfo.REASON_PACKAGE_UPDATED)), desired))
        for (sdk in 28..29) assertEquals(ExitDecision.CONTINUE, exitDecision(sdk, emptyList(), desired))
    }
}

class PluginRefreshOptOutTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun install(store: PluginStore): InstalledPlugin {
        val raw = """{"id":"refresh","name":"Refresh","version":"1","description":"Fixture",
            "backend":"app","runtime":"shell","triggers":{"boot":true,"intervalMinutes":15},
            "hooks":{"enable":"hook","disable":"hook","run":"hook"}}"""
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            for ((name, content) in mapOf("plugin.json" to raw, "hook" to "exit 0")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        store.install(archive.toByteArray().inputStream())
        store.setEnabled("refresh", true)
        return requireNotNull(store.get("refresh"))
    }

    @Test fun interruptionAfterRestoreDoesNotAdmitBootOrAlreadyQueuedInterval() {
        val root = temporary.newFolder()
        val store = PluginStore(root)
        val plugin = install(store)
        val generation = plugin.installationId
        assertEquals(listOf(plugin), store.bootCandidates())
        assertTrue(store.allowsRefresh(plugin, generation))
        val fixtureState = File(plugin.stateDirectory, "fixture-state")
        fixtureState.writeText("applied")
        store.claimRun("refresh").use {
            store.suppressRefresh(plugin)
            fixtureState.writeText("restored")
            // Process ends before setEnabled(false) or the terminal Disable receipt.
        }

        val restarted = PluginStore(root)
        val reopened = requireNotNull(restarted.get("refresh"))
        assertEquals("restored", fixtureState.readText())
        assertTrue(reopened.enabled)
        val unknown = PluginReceipt("stop", "refresh", "disable", "unknown", "Restore outcome unknown", 7)
        val state = PluginDetailState(installed = reopened, receipt = unknown, error = true)
        assertFalse(state.switchChecked())
        assertFalse(PluginDetailState().switchChecked(reopened)) // first Home render before model load
        assertTrue(state.canToggle(state.switchChecked()))
        assertTrue(state.canRequestEnable)
        assertTrue(state.installed!!.enabled)
        assertSame(unknown, state.receipt)
        assertTrue(state.error)
        assertTrue(state.copy(receipt = unknown.copy(event = "enable", status = "waiting")).switchChecked())
        assertFalse(state.copy(installed = reopened.copy(refreshSuppressed = false)).canRequestEnable)
        assertTrue(restarted.bootCandidates().isEmpty())
        assertFalse(restarted.allowsRefresh(reopened, generation))
        assertFalse(store.allowsRefresh(plugin, generation)) // queued worker's earlier snapshot

        restarted.claimRun("refresh").use {
            restarted.setEnabled("refresh", true)
            restarted.resumeRefresh(reopened)
        }
        assertEquals(listOf(reopened.copy(refreshSuppressed = false)), restarted.bootCandidates())
        assertTrue(restarted.allowsRefresh(reopened, generation))
        assertFalse(restarted.allowsRefresh(reopened, "old-generation"))
    }

    @Test fun restoreMenuInvokesExplicitDisableOnceEvenThoughBothToggleStatesAreOff() {
        val installed = install(PluginStore(temporary.newFolder()))
        for (plugin in listOf(installed.copy(refreshSuppressed = true), installed.copy(enabled = false))) {
            val receipt = PluginReceipt("failed", "refresh", "enable", "unknown", "", 7)
            var state = PluginDetailState(installed = plugin, receipt = receipt, restoreAvailable = true)
            var calls = 0
            fun menu() = restoreMenuAction(plugin.installationId, { state }) { captured, revision ->
                assertEquals(plugin.installationId, captured.installationId)
                assertEquals(7L, revision)
                calls++
            }
            assertFalse(state.switchChecked())
            val click = requireNotNull(menu())
            assertEquals(0, calls)
            click()
            click()
            assertEquals(1, calls)
            val original = state
            for (changed in listOf(original.copy(receipt = receipt.copy(revision = 8)),
                    original.copy(loading = "Saving…"), original.copy(receipt = receipt.copy(status = "waiting")),
                    original.copy(installed = plugin.copy(directory = File("replacement"))),
                    original.copy(restoreAvailable = false))) {
                state = original
                val stale = requireNotNull(menu())
                state = changed
                stale()
                assertEquals(1, calls)
            }
            assertNull(menu())
        }
    }

    @Test fun busyDisableCannotSuppressAndClearingEnabledAloneCannotRearm() {
        val store = PluginStore(temporary.newFolder())
        val p = install(store)
        store.claimRun("refresh").use {
            assertThrows(PluginBusy::class.java) {
                store.claimRun("refresh").use { store.suppressRefresh(p) }
            }
        }
        assertTrue(store.allowsRefresh(p, p.installationId))
        store.suppressRefresh(p)
        store.setEnabled("refresh", false)
        assertTrue(store.refreshSuppressed(requireNotNull(store.get("refresh"))))
    }
}
