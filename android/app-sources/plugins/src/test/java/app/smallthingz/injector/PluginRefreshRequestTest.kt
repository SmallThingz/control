package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PluginRefreshRequestTest {
    private val manifest = PluginManifest.parse("""{
        "id":"miui-activity-retention","name":"Refresh","version":"0.1.0","description":"Fixture",
        "backend":"root","runtime":"shell","hooks":{"enable":"hook","disable":"hook","run":"hook"},
        "triggers":{"intervalMinutes":15,"packageChanges":true},
        "ui":{"inputs":[{"id":"query","label":"Query","type":"text","default":""}]}
    }""")
    private val initial = PluginDetailState(manifest = manifest, inputs = mapOf("query" to ""),
        installed = InstalledPlugin(manifest, File("generation-a"), File("state"), true), inputRevision = 4)

    @Test fun flushWaitsForAllQueuedSavesAndRunsExactlyOnce() {
        val request = PluginRefreshRequest()
        var state = initial
        var runs = 0
        fun dispatch(saving: Boolean) = request.dispatch(state, true, saving,
            state.canRefreshApplications(hasUnsettledInputs = saving)) { runs++ }

        request.request(state) {
            state = state.copy(loading = "Saving…")
            dispatch(true) // save publishes synchronously inside flush
            assertEquals(0, runs)
        }
        dispatch(true)
        request.request(initial) { fail("A repeated press must not flush twice") }
        state = state.copy(loading = null, inputRevision = 5)
        dispatch(true) // another queued edit still owns the save transaction
        assertEquals(0, runs)
        state = state.copy(inputRevision = 6, inputs = mapOf("query" to "saved"))
        dispatch(false)
        dispatch(false)
        assertEquals(1, runs)
    }

    @Test fun failedUnknownAndInvalidEditsCannotRunLater() {
        for (outcome in listOf("fail", "unknown", "invalid")) {
            val request = PluginRefreshRequest()
            var runs = 0
            request.request(initial) {}
            request.dispatch(initial.copy(loading = "Saving…"), true, true, false) { runs++ }
            val failed = initial.copy(error = true,
                receipt = PluginReceipt("save", manifest.id, "configure", outcome, "", 1))
            request.dispatch(failed, true, false, false) { runs++ }
            request.dispatch(initial.copy(inputRevision = 5), true, false, true) { runs++ }
            assertEquals(outcome, 0, runs)
        }
    }

    @Test fun failedSettingsReadbackCancelsEvenWhileReadbackRemainsPending() {
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(initial) {}
        request.dispatch(initial, true, true, false) { runs++ }
        request.dispatch(initial.copy(inputError = "Readback failed"), true, true, false) { runs++ }
        request.dispatch(initial.copy(inputRevision = 5), true, false, true) { runs++ }
        assertEquals(0, runs)
    }

    @Test fun pauseGenerationChangeAndExplicitCancellationRetireThePress() {
        for (reason in listOf("pause", "generation", "cancel")) {
            val request = PluginRefreshRequest()
            var runs = 0
            request.request(initial) {}
            request.dispatch(initial, true, true, false) { runs++ }
            if (reason == "cancel") request.cancel()
            val changed = if (reason == "generation") initial.copy(
                installed = initial.installed!!.copy(directory = File("generation-b"))) else initial
            request.dispatch(changed.copy(inputRevision = 5), reason != "pause", false, true) { runs++ }
            request.dispatch(initial.copy(inputRevision = 6), true, false, true) { runs++ }
            assertEquals(reason, 0, runs)
        }
    }

    @Test fun cleanInputsRunImmediatelyAndInvalidUncommittedDraftsDoNotRun() {
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(initial) {}
        request.dispatch(initial, true, false, true) { runs++ }
        assertEquals(1, runs)
        request.request(initial) {}
        request.dispatch(initial, true, false, false) { runs++ }
        request.dispatch(initial, true, false, true) { runs++ }
        assertEquals(1, runs)
    }

    @Test fun inactiveAccordionPressCannotFlushOrRunAfterReopening() {
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(initial, active = false) { fail("A hidden or background card must not flush") }
        request.dispatch(initial, false, false, true) { runs++ }
        request.dispatch(initial, true, false, true) { runs++ }
        assertEquals(0, runs)

        request.request(initial, active = true) {}
        request.dispatch(initial, true, true, false) { runs++ }
        request.dispatch(initial, false, true, false) { runs++ } // collapse during save
        request.dispatch(initial.copy(inputRevision = 5), true, false, true) { runs++ }
        assertEquals(0, runs)
        request.request(initial.copy(inputRevision = 5), active = true) {}
        request.dispatch(initial.copy(inputRevision = 5), true, false, true) { runs++ }
        assertEquals(1, runs)
    }

    @Test fun descriptionOnlyAccordionRefreshNeedsNoInputEditor() {
        val noInputs = PluginManifest.parse("""{
            "id":"miui-activity-retention","name":"Refresh","version":"0.1.0","description":"Fixture",
            "backend":"root","runtime":"shell","hooks":{"enable":"hook","disable":"hook","run":"hook"},
            "triggers":{"intervalMinutes":15,"packageChanges":true},"ui":{"layout":"accordion"}
        }""")
        val state = PluginDetailState(manifest = noInputs,
            installed = InstalledPlugin(noInputs, File("generation-a"), File("state"), true))
        assertNull(state.inputs)
        assertTrue(state.showsApplicationRefresh)
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(state, active = true) {} // no editor exists to flush
        repeat(2) {
            request.dispatch(state, true, false, state.canRefreshApplications(false)) { runs++ }
        }
        assertEquals(1, runs)
    }

    @Test fun disableWhileAccordionSaveIsPendingRetiresRefresh() {
        val request = PluginRefreshRequest()
        var runs = 0
        request.request(initial, active = true) {}
        request.dispatch(initial, true, true, false) { runs++ }
        val disabled = initial.copy(installed = initial.installed!!.copy(enabled = false), inputRevision = 5)
        request.dispatch(disabled, true, false, disabled.canRefreshApplications(false)) { runs++ }
        request.dispatch(initial.copy(inputRevision = 6), true, false, true) { runs++ }
        assertEquals(0, runs)
    }

    @Test fun unresolvedRefreshCancelsQueuedPressAndPreservesEnabledState() {
        val blocked = initial.copy(refreshIssue = REFRESH_BINDER_CAPACITY)
        assertTrue(blocked.installed!!.enabled)
        assertFalse(blocked.canRefreshApplications(false))
        assertEquals(REFRESH_BINDER_CAPACITY, pluginSettingsFeedback(blocked, false))
        val request = PluginRefreshRequest()
        var dispatched = 0
        request.request(blocked) { fail("Blocked refresh must not flush or dispatch") }
        request.request(initial) {}
        request.dispatch(blocked, true, false, false) { dispatched++ }
        request.dispatch(initial, true, false, true) { dispatched++ }
        assertEquals(0, dispatched)
    }
}
