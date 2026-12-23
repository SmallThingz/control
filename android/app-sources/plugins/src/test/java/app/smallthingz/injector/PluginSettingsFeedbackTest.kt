package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginSettingsFeedbackTest {
    private val installed = InstalledPlugin(PluginManifest.parse("""{
        "id":"plugin","name":"Fixture","version":"1","description":"Fixture",
        "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"}}
    """), java.io.File("current-generation"), java.io.File("state"), false)

    private fun failure(generation: String?) = PluginReceipt("old-request", "plugin", "enable", "fail",
        "Allow Screen awake notifications first.", 12, generation)

    @Test fun anotherInstallationsSettledFailureDoesNotBecomeCurrentPageFeedback() {
        val old = failure("old-generation")
        val state = PluginDetailState(installed = installed, receipt = old, error = true)
        assertNull(pluginSettingsFeedback(state, false))
        assertNull(pluginSettingsFeedback(state, true))
        assertSame(old, state.receipt)
        assertTrue(state.error)
        assertTrue(state.canRequestEnable)
        assertFalse(state.busy)
        assertFalse(state.waiting)
    }

    @Test fun currentOrUnknownProvenanceFailuresRemainVisible() {
        for (generation in listOf(installed.installationId, null, "", " ")) {
            val receipt = failure(generation)
            assertEquals(receipt.message, pluginSettingsFeedback(
                PluginDetailState(installed = installed, receipt = receipt, error = true), false))
        }
        val old = failure("old-generation")
        assertEquals(old.message, pluginSettingsFeedback(PluginDetailState(receipt = old, error = true), false))
        assertEquals(old.message, pluginSettingsFeedback(PluginDetailState(
            installed = installed, receipt = old.copy(id = "different-plugin"), error = true), false))
        assertEquals(old.message, pluginSettingsFeedback(PluginDetailState(
            installed = installed.copy(directory = java.io.File("")), receipt = old, error = true), false))
    }

    @Test fun otherGenerationsUnresolvedReceiptsKeepTheirMessageProgressAndGuards() {
        for (status in listOf("unknown", "running", "waiting")) {
            val receipt = failure("old-generation").copy(status = status)
            val state = PluginDetailState(installed = installed, receipt = receipt, error = status == "unknown")
            val expected = when (status) {
                "running" -> "Enabling…"
                "waiting" -> "Waiting for root"
                else -> receipt.message
            }
            assertEquals(expected, pluginSettingsFeedback(state, false))
            assertSame(receipt, state.receipt)
            assertEquals(status == "running", state.busy)
            assertEquals(status == "waiting", state.waiting)
            assertEquals(status == "unknown", state.error)
            assertEquals(status == "unknown", state.canToggle(false))
        }
    }

    @Test fun historicalFailureDoesNotHideIndependentCurrentErrorsOrProgress() {
        val state = PluginDetailState(installed = installed, receipt = failure("old-generation"), error = true)
        assertEquals("Current action failed", pluginSettingsFeedback(state.copy(message = "Current action failed"), false))
        assertEquals("Action failed", pluginSettingsFeedback(state.copy(message = ""), false))
        assertEquals("Could not read current inputs", pluginSettingsFeedback(state.copy(inputError = "Could not read current inputs"), false))
        assertEquals("Current refresh issue", pluginSettingsFeedback(state.copy(refreshIssue = "Current refresh issue"), false))
        assertEquals("Loading…", pluginSettingsFeedback(state.copy(loading = "Loading…"), false))
    }

    @Test fun oldConfigureFailureDoesNotLabelNewDraftsRejected() {
        val state = PluginDetailState(installed = installed,
            receipt = failure("old-generation").copy(event = "configure"), error = true)
        assertNull(pluginSettingsFeedback(state, true))
        assertEquals("Current input error", pluginSettingsFeedback(state.copy(inputError = "Current input error"), true))
    }

    @Test fun failedEditNamesTheFailureOnceAndDistinguishesRetainedDraftsFromSavedValues() {
        val saved = mapOf<String, Any>("value" to "last-applied")
        val failure = PluginReceipt("edit", "plugin", "configure", "fail", "No change control registered\ntrace", 7)
        val state = PluginDetailState(inputs = saved, receipt = failure, error = true)
        assertEquals("No change control registered\nDraft changes retained.", pluginSettingsFeedback(state, true))
        assertSame(saved, state.inputs)
        assertEquals("last-applied", state.inputs!!["value"])
        assertSame(failure, state.receipt)
    }

    @Test fun unknownDoesNotDescribeDraftsAsAppliedOrUnchanged() {
        val state = PluginDetailState(receipt = PluginReceipt("edit", "plugin", "configure", "unknown", "Inspect controller", 8))
        assertEquals("Inspect controller\nDraft changes retained.", pluginSettingsFeedback(state, true))
    }

    @Test fun laterReadFailureIsVisibleEvenWhenSavedControlsExist() {
        val state = PluginDetailState(inputs = mapOf("value" to "saved"), inputError = "Could not read settings\ntrace")
        assertEquals("Could not read settings", pluginSettingsFeedback(state, false))
    }

    @Test fun acknowledgedValuesHaveNoDraftOrSuccessEchoAndRunningHasOnlyProgress() {
        val receipt = PluginReceipt("edit", "plugin", "configure", "success", "Settings saved.", 9)
        assertNull(pluginSettingsFeedback(PluginDetailState(receipt = receipt), false))
        assertNull(pluginSettingsFeedback(PluginDetailState(receipt = receipt), true))
        assertEquals("Saving…", pluginSettingsFeedback(PluginDetailState(receipt = receipt, loading = "Saving…"), true))
        assertNull(pluginSettingsFeedback(PluginDetailState(), true))
    }

    @Test fun healthyTypingAndReadErrorsDoNotAcquireSubmissionStatus() {
        assertNull(pluginSettingsFeedback(PluginDetailState(inputs = mapOf("value" to "saved")), true))
        assertEquals("Could not read settings",
            pluginSettingsFeedback(PluginDetailState(inputError = "Could not read settings"), true))
        assertEquals("Invalid input", pluginSettingsFeedback(PluginDetailState(error = true, message = "Invalid input"), true))
    }

    @Test fun unrelatedFailureDoesNotDescribeNewTypingAsARejectedSubmission() {
        val receipt = PluginReceipt("enable", "plugin", "enable", "fail", "Enable failed", 10)
        assertEquals("Enable failed", pluginSettingsFeedback(PluginDetailState(receipt = receipt, error = true), true))
    }

    @Test fun explicitCancelledSubmissionRequiresAnExistingReason() {
        val receipt = PluginReceipt("edit", "plugin", "configure", "cancelled", "Cancelled", 11)
        assertNull(pluginSettingsFeedback(PluginDetailState(receipt = receipt), true))
        val state = PluginDetailState(receipt = receipt, error = true, message = "Settings change cancelled")
        assertEquals("Settings change cancelled\nDraft changes retained.", pluginSettingsFeedback(state, true))
        assertEquals("Settings change cancelled", pluginSettingsFeedback(state, false))
    }

    @Test fun refreshIssueSurvivesSkippedJobsButDoesNotHideAnExplicitRestoreFailure() {
        val skipped = PluginReceipt("job", MIUI_RETENTION_ID, "interval", "cancelled", REFRESH_UNVERIFIED, 10)
        val state = PluginDetailState(refreshIssue = REFRESH_BINDER_CAPACITY, receipt = skipped)
        assertEquals(REFRESH_BINDER_CAPACITY, pluginSettingsFeedback(state, false))
        assertEquals(REFRESH_BINDER_CAPACITY, pluginSettingsFeedback(state.copy(
            receipt = skipped.copy(event = "configure", status = "success", message = "Settings saved")), false))
        assertEquals("Restoration unconfirmed", pluginSettingsFeedback(state.copy(
            receipt = skipped.copy(event = "disable", status = "unknown", message = "Restoration unconfirmed")), false))
    }
}
