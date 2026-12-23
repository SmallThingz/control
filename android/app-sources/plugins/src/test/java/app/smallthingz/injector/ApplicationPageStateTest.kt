package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ApplicationPageStateTest {
    private val a = setOf("test.a")
    private val b = setOf("test.b")

    @Test fun rapidTapsAccumulateWhileOlderSelectionIsApplying() {
        var desired = ApplicationSelection.toggle(emptySet(), a)
        desired = ApplicationSelection.toggle(desired, b)
        assertEquals(setOf("test.a", "test.b"), desired)
        assertEquals(ApplicationTileState(true, true, false),
            applicationTileState(b, desired, a, enabled = true, working = true))
        assertEquals(ApplicationTileState(true, false, true),
            applicationTileState(a, desired, a, enabled = true, working = true))
    }

    @Test fun reversingFirstTapDoesNotLoseTheSecondApp() {
        var desired = ApplicationSelection.toggle(emptySet(), a)
        desired = ApplicationSelection.toggle(desired, b)
        desired = ApplicationSelection.toggle(desired, a)
        assertEquals(b, desired)
        assertEquals(ApplicationTileState(false, true, true),
            applicationTileState(a, desired, a, enabled = true, working = true))
    }

    @Test fun pausedSelectionsAreNotReportedAsBlockedOrPermanentlyPending() {
        assertEquals(ApplicationTileState(true, false, false),
            applicationTileState(a, a, a, enabled = false, working = false))
        assertEquals(ApplicationTileState(true, true, false),
            applicationTileState(a, a, a, enabled = false, working = true))
    }

    @Test fun selectingStartsBlockingButDeselectingWhilePausedDoesNotResumeOtherApps() {
        assertTrue(applicationSelectionEdit(a, emptySet(), enabled = false).enable)
        val removal = applicationSelectionEdit(a, a + b, enabled = false)
        assertFalse(removal.enable)
        assertEquals("test.b", removal.value)
        assertFalse(applicationSelectionEdit(b, a, enabled = true).enable)
    }

    @Test fun sharedUidSelectionHasOneConsistentState() {
        val siblings = setOf("test.a", "test.sibling")
        val selected = ApplicationSelection.toggle(emptySet(), siblings)
        assertEquals(ApplicationTileState(true, false, true),
            applicationTileState(siblings, selected, selected, enabled = true, working = false))
        assertTrue(ApplicationSelection.toggle(selected, siblings).isEmpty())
    }

    private fun app(name: String, system: Boolean = false, shared: Set<String> = setOf(name)) =
        SelectableApplication(name, name, 10123, system, SensorEvidence.CODE, shared)

    @Test fun absentSavedSelectionsSurviveCatalogPresentationUntilExplicitRemoval() {
        val selected = linkedSetOf("test.missing", "test.a", "test.b")
        val catalog = ApplicationCatalog(listOf(app("test.a"), app("test.b")), null)
        val missing = applicationPageUnavailableSelections(selected, catalog, loading = false, failed = false)
        assertEquals(setOf("test.missing"), missing)
        assertEquals(setOf("test.missing", "test.a", "test.b"), selected)

        // The row explicitly submits the missing subset through the existing session edit path.
        for (enabled in listOf(false, true)) {
            val removal = applicationSelectionEdit(missing, selected, enabled)
            assertEquals("test.a,test.b", removal.value)
            assertFalse(removal.enable)
        }
    }

    @Test fun partialFailedAndAbsentCatalogsNeverOfferSelectionsForRemoval() {
        val selected = a + b
        val partial = ApplicationCatalog(listOf(app("test.a")), null)
        assertTrue(applicationPageUnavailableSelections(selected, null, false, false).isEmpty())
        assertTrue(applicationPageUnavailableSelections(selected, partial, true, false).isEmpty())
        assertTrue(applicationPageUnavailableSelections(selected, partial, false, true).isEmpty())
        assertEquals(b, applicationPageUnavailableSelections(selected, partial, false, false))
        assertEquals(a + b, selected)
    }

    @Test fun completeEmptyCatalogOffersAllSelectionsWithoutDroppingThem() {
        val selected = (a + b).toMutableSet()
        val missing = applicationPageUnavailableSelections(selected, ApplicationCatalog(emptyList(), null), false, false)
        assertEquals(selected, missing)
        assertEquals(a + b, selected)
        assertEquals("", applicationSelectionEdit(missing, selected, enabled = true).value)
    }

    @Test fun unavailableSelectionDetectionIncludesOtherSectionsAndSharedUidMembers() {
        // The page passes the full inventory, even when a query or the Installed tab hides these rows.
        val catalog = ApplicationCatalog(listOf(app("test.system", system = true),
            app("test.a", shared = setOf("test.a", "test.sibling"))), null)
        val selected = setOf("test.system", "test.sibling", "test.missing")
        assertEquals(setOf("test.missing"),
            applicationPageUnavailableSelections(selected, catalog, false, false))
    }

    private fun settingsState(): PluginDetailState {
        val manifest = PluginManifest.parse("""{
            "id":"sensor-blocker","name":"Sensors","version":"0.1.0","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"},
            "ui":{"inputs":[{"id":"applications","label":"Applications","type":"applications",
                "applicationFilter":"sensors","default":""}]}
        }""")
        return PluginDetailState(manifest = manifest,
            installed = InstalledPlugin(manifest, File("installation-a"), File("state"), false))
    }

    @Test fun initialSettingsReadAndWaitingReadAreLoadingRatherThanFailures() {
        val initial = settingsState()
        for (state in listOf(PluginDetailState(loading = "Loading…"),
            initial.copy(loading = "Loading…"),
            initial.copy(loading = "Loading…", error = true, message = "Earlier read failed"),
            initial.copy(receipt = PluginReceipt("request", "sensor-blocker", "configure", "waiting", "")))) {
            assertEquals("Loading settings…" to false, applicationPageSettingsFeedback(state, null, false))
        }
        assertEquals(null to false,
            applicationPageSettingsFeedback(initial.copy(inputs = mapOf("applications" to "test.a")), null, false))
    }

    @Test fun actualSettingsFailuresRetainSpecificFeedbackEvenDuringRetry() {
        val initial = settingsState()
        for (loading in listOf(null, "Loading…")) {
            assertEquals("Settings file could not be opened." to true,
                applicationPageSettingsFeedback(initial.copy(loading = loading,
                    inputError = "Settings file could not be opened."), null, false))
            assertEquals("Could not read plugin settings." to true,
                applicationPageSettingsFeedback(initial.copy(loading = loading, corruptInputs = true), null, false))
        }
        assertEquals("Could not read plugin settings." to true,
            applicationPageSettingsFeedback(initial, null, false))
        assertEquals("Choose fewer applications." to true,
            applicationPageSettingsFeedback(initial.copy(inputs = emptyMap()), "Choose fewer applications.", false))
        assertEquals("Installation could not be read." to true,
            applicationPageSettingsFeedback(PluginDetailState(error = true,
                message = "Installation could not be read."), null, false))
    }

    @Test fun catalogFailureRetainsItsExplanationAndRetryAlongsideSettingsFailure() {
        val catalogError = "Apps could not be read. Tap to retry."
        val state = settingsState().copy(inputError = "Settings file could not be opened.")
        for (selectionError in listOf(null, "Choose fewer applications.")) {
            val settings = applicationPageSettingsFeedback(state, selectionError, false)
            val feedback = applicationPageStatus(settings, catalogError, "No matching apps.")
            assertEquals("${settings.first}\n$catalogError", feedback.message)
            assertTrue(feedback.failure)
            assertTrue(feedback.retryCatalog)
        }
    }

    @Test fun catalogFailureDuringSettingsLoadIsExplainedRatherThanOnlyColoringLoadingAsError() {
        val settings = applicationPageSettingsFeedback(settingsState().copy(loading = "Loading…"), null, false)
        val feedback = applicationPageStatus(settings, "Apps could not be read. Tap to retry.", "Loading apps…")
        assertEquals("Loading settings…\nApps could not be read. Tap to retry.", feedback.message)
        assertTrue(feedback.failure)
        assertTrue(feedback.retryCatalog)
    }

    @Test fun catalogRecoveryRemovesOnlyCatalogFeedbackAndRetry() {
        val state = settingsState().copy(inputError = "Settings file could not be opened.")
        val settings = applicationPageSettingsFeedback(state, null, false)
        assertEquals(ApplicationPageStatus(settings.first, true, false),
            applicationPageStatus(settings, null, "No matching apps."))
        val ready = applicationPageSettingsFeedback(state.copy(inputError = null, inputs = emptyMap()), null, false)
        assertEquals(ApplicationPageStatus("Apps could not be read. Tap to retry.", true, true),
            applicationPageStatus(ready, "Apps could not be read. Tap to retry.", "No matching apps."))
        assertEquals(ApplicationPageStatus("No matching apps.", false, false),
            applicationPageStatus(ready, null, "No matching apps."))
        assertEquals(ApplicationPageStatus(null, false, false), applicationPageStatus(ready, null, null))
    }

    @Test fun identicalFailuresAreShownOnceWhileCatalogRetryRemainsAvailable() {
        val error = "Could not read data."
        assertEquals(ApplicationPageStatus(error, true, true),
            applicationPageStatus(error to true, error, "No matching apps."))
    }

    @Test fun clearActionRechecksCurrentSelectionsWithoutReaddingOrRemovingNewerChoices() {
        val offered = setOf("test.removed", "test.stillMissing", "test.returned")
        val current = mutableSetOf("test.stillMissing", "test.returned", "test.newMissing", "test.visible")
        val catalog = ApplicationCatalog(listOf(app("test.returned"), app("test.visible")), null)
        var submissions = 0
        val submit: (Set<String>) -> Unit = { removal ->
            submissions++
            val edit = applicationSelectionEdit(removal, current, enabled = false)
            assertFalse(edit.enable)
            current.clear()
            current.addAll(ApplicationSelection.entries(edit.value))
        }
        fun activate() = clearUnavailableApplicationSelections(offered, true,
            applicationPageUnavailableSelections(current, catalog, false, false), submit)

        activate()
        assertEquals(setOf("test.returned", "test.newMissing", "test.visible"), current)
        assertEquals(1, submissions)
        activate() // A retained callback cannot toggle an already removed selection back on.
        assertEquals(1, submissions)
        assertEquals(setOf("test.returned", "test.newMissing", "test.visible"), current)
    }

    @Test fun clearActionDoesNotSubmitAfterAdmissionLossOrInventoryRefresh() {
        val catalog = ApplicationCatalog(emptyList(), null)
        val rejected: (Set<String>) -> Unit = { fail("Unavailable clear action submitted a selection edit") }
        // The production caller supplies session.available, including installation and unknown-receipt gates.
        clearUnavailableApplicationSelections(a, false,
            applicationPageUnavailableSelections(a, catalog, false, false), rejected)
        clearUnavailableApplicationSelections(a, true,
            applicationPageUnavailableSelections(a, catalog, true, false), rejected)
        clearUnavailableApplicationSelections(a, true,
            applicationPageUnavailableSelections(a, catalog, false, true), rejected)
    }
}
