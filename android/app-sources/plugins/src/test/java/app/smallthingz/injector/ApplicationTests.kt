package app.smallthingz.injector

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class ApplicationAvailabilityTest {
    private val manifest = PluginManifest.parse("""{
        "id":"internet-blocker","name":"Internet blocker","version":"0.1.0","description":"Fixture",
        "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"}
    }""")
    private val plugin = InstalledPlugin(manifest, File("installation-a"), File("state"), false)
    private val ready = PluginDetailState(installed = plugin, inputs = emptyMap())
    private fun reason(state: PluginDetailState) = applicationSessionUnavailableReason(state, plugin.installationId)
    private fun receipt(status: String) = PluginReceipt("request", manifest.id, "configure", status, "")

    @Test fun everySessionAvailabilityGateHasItsOwnReason() {
        val cases = listOf(
            ready.copy(removed = true) to "This plugin installation is no longer available. Reopen the plugin to use its current installation.",
            ready.copy(replacing = true) to "This plugin is being replaced. App selection will be available after replacement finishes.",
            ready.copy(installed = null) to "The plugin installation has not been loaded. Reopen the plugin before changing app selection.",
            ready.copy(installed = plugin.copy(directory = File("installation-b"))) to
                "The plugin installation has changed. Reopen the plugin before changing app selection.",
            ready.copy(corruptInputs = true) to "The saved plugin settings could not be read because they are invalid. Recover the settings before changing app selection.",
            ready.copy(receipt = receipt("unknown")) to
                "The outcome of the previous plugin action is unconfirmed. Resolve that action in the plugin before changing app selection.",
            ready.copy(inputs = null, inputError = "Settings file could not be opened.") to
                "The plugin settings could not be read: Settings file could not be opened.",
            ready.copy(inputs = null) to "The plugin settings are not available yet. Wait for them to load or retry before changing app selection.",
        )
        cases.forEach { (state, message) -> assertEquals(message, reason(state)?.message) }
        assertEquals(cases.size, cases.map { reason(it.first) }.distinct().size)
    }

    @Test fun explanationsMatchTheSessionPredicateAcrossOverlappingGates() {
        for (installed in listOf(null, plugin, plugin.copy(directory = File("other"))))
            for (hasInputs in listOf(false, true)) for (removed in listOf(false, true))
                for (replacing in listOf(false, true)) for (corrupt in listOf(false, true))
                    for (status in listOf(null, "running", "waiting", "unknown")) {
                        val state = ready.copy(installed = installed, inputs = if (hasInputs) emptyMap() else null,
                            removed = removed, replacing = replacing, corruptInputs = corrupt,
                            receipt = status?.let(::receipt))
                        val available = state.installed?.installationId == plugin.installationId && state.inputs != null &&
                            !state.removed && !state.replacing && !state.corruptInputs && state.receipt?.status != "unknown"
                        assertEquals("State: $state", available, reason(state) == null)
                    }
    }

    @Test fun pendingWorkAndPausedPluginsDoNotDisableUnrelatedCells() {
        for (state in listOf(ready, ready.copy(loading = "Saving…"), ready.copy(receipt = receipt("running")),
            ready.copy(receipt = receipt("waiting")), ready.copy(error = true, inputError = "Earlier save failed"))) {
            assertNull(reason(state))
        }
    }

    @Test fun coreReasonIsAboutUidIsolationAndSeparatesInternetFromRawSensors() {
        for (uid in listOf(1000, 9999, 101000, 109999)) for (filter in listOf("internet", "sensors")) {
            val app = SelectableApplication("test.core", "Core", uid, true, SensorEvidence.NONE, setOf("test.core"))
            val access = if (filter == "sensors") "raw sensor access" else "internet access"
            val expected = "This app runs under a core Android UID ($uid). This plugin's UID-based backend does not block " +
                "$access for core UIDs because doing so could affect essential Android services."
            assertEquals(expected, coreApplicationUnavailableReason(app, filter)?.message)
            assertEquals(expected + " This UID is shared by 2 apps; a UID-based restriction would affect all of them.",
                coreApplicationUnavailableReason(app.copy(sharedPackages = setOf("test.core", "test.sibling")), filter)?.message)
            assertNull(coreApplicationUnavailableReason(app.copy(uid = 10000), filter))
            assertNull(coreApplicationUnavailableReason(app.copy(uid = 110000), filter))
        }
    }
}

class ApplicationCatalogDiffTest {
    private fun app(name: String, uid: Int = 10001) = SelectableApplication(
        name, name, uid, false, SensorEvidence.NONE, setOf(name),
    )

    private class Changes : ListUpdateCallback {
        val events = mutableListOf<String>()
        val changed = mutableListOf<Int>()
        override fun onInserted(position: Int, count: Int) { events += "insert:$position:$count" }
        override fun onRemoved(position: Int, count: Int) { events += "remove:$position:$count" }
        override fun onMoved(fromPosition: Int, toPosition: Int) {
            events += "move:$fromPosition:$toPosition"
        }
        override fun onChanged(position: Int, count: Int, payload: Any?) {
            events += "change:$position:$count"; changed += position
        }
    }

    @Test fun sharedUidPackagesRetainDistinctIdentityAndRenamedAppsRebind() {
        val a = app("test.a")
        val b = app("test.b") // Same UID does not make this the same displayed app.
        val c = app("test.c", 10002)
        val previous = listOf(a, b, c)
        val next = listOf(c, b.copy(label = "Renamed"), app("test.d", 10003))
        val changes = applicationCatalogChanges(previous, next)
        assertEquals(DiffUtil.DiffResult.NO_POSITION, changes.convertOldPositionToNew(0))
        assertEquals(1, changes.convertOldPositionToNew(1))
        assertEquals(0, changes.convertOldPositionToNew(2))
        val events = Changes()
        changes.dispatchUpdatesTo(events)
        assertTrue("Renamed app must rebind", events.changed.isNotEmpty())
    }

    @Test fun filteringToEmptyAndBackDispatchesOnlyRemovalAndInsertion() {
        val entries = listOf(app("test.a"), app("test.b"))
        val events = Changes()
        applicationCatalogChanges(entries, emptyList()).dispatchUpdatesTo(events)
        applicationCatalogChanges(emptyList(), entries).dispatchUpdatesTo(events)
        assertEquals(listOf("remove:0:2", "insert:0:2"), events.events)
    }

    @Test fun partialEmptyAndFailedCatalogsRetainAnchorAcrossAnotherSave() {
        val original = Any()
        val state = PendingApplicationScroll(original)
        assertNull(state.candidate(loading = true, failed = false, hasCatalog = false))
        assertNull(state.candidate(loading = true, failed = false, hasCatalog = true))
        assertNull(state.candidate(loading = false, failed = true, hasCatalog = true))
        assertNull(state.candidate(loading = false, failed = false, hasCatalog = false))
        val resaved = state.savedOr { fail("A placeholder must not replace an unplaced anchor"); Any() }
        assertSame(original, resaved)
        val recreated = PendingApplicationScroll(resaved)
        assertSame(original, recreated.candidate(loading = false, failed = false, hasCatalog = true))
    }

    @Test fun OfferingAnchorDoesNotConsumeItUntilValidPlacement() {
        val original = Any()
        val current = Any()
        val state = PendingApplicationScroll(original)
        val offered = requireNotNull(state.candidate(loading = false, failed = false, hasCatalog = true))
        assertTrue(state.isPending)
        assertSame(original, state.savedOr { current })
        state.placed(offered, valid = false)
        assertSame(original, state.savedOr { current })
        state.placed(Any(), valid = true)
        assertTrue("A stale callback cannot consume this anchor", state.isPending)
        state.placed(offered, valid = true)
        assertFalse(state.isPending)
        assertSame(current, state.savedOr { current })
    }

    @Test fun ExplicitNavigationCancelsPendingAndLatePlacementCannotRestoreIt() {
        val original = Any()
        val current = Any()
        val state = PendingApplicationScroll(original)
        state.cancel()
        state.placed(original, valid = true)
        assertFalse(state.isPending)
        assertNull(state.candidate(loading = false, failed = false, hasCatalog = true))
        assertSame(current, state.savedOr { current })
    }

    @Test fun successfulTerminalEmptyCatalogPermitsFocusedQueryAfterHeaderPlacement() {
        val original = Any()
        val headerPosition = Any()
        val state = PendingApplicationScroll(original)
        // An empty catalog is present both during loading and at successful completion.
        assertNull(state.candidate(loading = true, failed = false, hasCatalog = true))
        assertFalse(state.canRestoreSearchFocus(requested = true))
        assertNull(state.candidate(loading = false, failed = true, hasCatalog = true))
        val offered = requireNotNull(state.candidate(loading = false, failed = false, hasCatalog = true))
        state.placed(offered, valid = false) // No usable header viewport yet.
        assertSame(original, state.savedOr { headerPosition })
        assertFalse(state.canRestoreSearchFocus(requested = true))
        state.placed(offered, valid = true)
        assertSame(headerPosition, state.savedOr { headerPosition })
        assertTrue(state.canRestoreSearchFocus(requested = true))
        assertFalse(state.canRestoreSearchFocus(requested = false))
    }
}

class ApplicationCatalogSnapshotTest {
    private class QueuedDispatcher : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun runNext() = tasks.removeFirst().run()
    }

    private class Inventory : AutoCloseable {
        val dispatcher = QueuedDispatcher()
        private val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val state = MutableStateFlow(ApplicationCatalogState())
        var job: Job? = null
        var loads = 0
        var load: suspend (suspend (ApplicationCatalog) -> Unit) -> ApplicationCatalog = {
            throw IOException("Inventory unavailable")
        }

        fun observe() {
            job = startApplicationCatalogLoad(job, state, scope) { publish ->
                loads++
                load(publish)
            }
        }

        fun read(refresh: Boolean = false) =
            readApplicationCatalogSnapshot(state, job != null, refresh, ::observe)

        override fun close() = scope.cancel()
    }

    @Test fun firstReadStartsOnceAndFailedInitialLoadStaysVisibleAcrossPolls() {
        Inventory().use { inventory ->
            assertTrue(inventory.read().loading)
            val firstJob = inventory.job
            repeat(3) {
                assertTrue(inventory.read().loading)
                assertSame(firstJob, inventory.job)
            }
            assertEquals(1, inventory.dispatcher.tasks.size)
            inventory.dispatcher.runNext()
            val failed = inventory.state.value
            assertNull(failed.catalog)
            assertFalse(failed.loading)
            assertEquals("Apps could not be read.", failed.error)
            repeat(3) { assertSame(failed, inventory.read()) }
            assertSame(firstJob, inventory.job)
            assertEquals(1, inventory.loads)
            assertTrue(inventory.dispatcher.tasks.isEmpty())
        }
    }

    @Test fun explicitRefreshRetriesFailureAndSuccessfulEmptyInventoryDoesNotReload() {
        Inventory().use { inventory ->
            inventory.read()
            inventory.dispatcher.runNext()
            val failedJob = inventory.job
            val empty = ApplicationCatalog(emptyList(), null)
            inventory.load = { empty }
            val refreshing = inventory.read(refresh = true)
            assertTrue(refreshing.loading)
            assertNull(refreshing.error)
            assertNotSame(failedJob, inventory.job)
            // An explicit refresh while the retry is active still uses the existing worker.
            val retry = inventory.job
            inventory.read(refresh = true)
            assertSame(retry, inventory.job)
            assertEquals(1, inventory.dispatcher.tasks.size)
            inventory.dispatcher.runNext()
            repeat(3) {
                val loaded = inventory.read()
                assertSame(empty, loaded.catalog)
                assertFalse(loaded.loading)
                assertNull(loaded.error)
            }
            assertEquals(2, inventory.loads)
            assertTrue(inventory.dispatcher.tasks.isEmpty())
        }
    }

    @Test fun partialFailureRemainsVisibleAndExplicitUiObserveCanStillRetry() {
        Inventory().use { inventory ->
            val app = SelectableApplication("example.app", "Example", 10001, false,
                SensorEvidence.CODE, setOf("example.app"))
            val partial = ApplicationCatalog(listOf(app), "Cached results")
            inventory.load = { publish ->
                publish(partial)
                throw IOException("Remaining apps unavailable")
            }
            inventory.read()
            inventory.dispatcher.runNext()
            val failed = inventory.state.value
            repeat(3) {
                assertSame(failed, inventory.read())
                assertSame(partial, inventory.read().catalog)
            }
            assertFalse(failed.loading)
            assertNotNull(failed.error)
            assertTrue(inventory.dispatcher.tasks.isEmpty())
            inventory.load = { partial }
            inventory.observe()
            assertTrue(inventory.state.value.loading)
            assertNull(inventory.state.value.error)
            assertSame(partial, inventory.state.value.catalog)
            inventory.dispatcher.runNext()
            assertEquals(2, inventory.loads)
            assertEquals(ApplicationCatalogState(partial, loading = false), inventory.read())
        }
    }
}

class ApplicationInventoryCacheTest {
    private fun withCache(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("inventory-test").toFile()
        try { block(File(dir, "inventory.json")) } finally { dir.deleteRecursively() }
    }
    @Test fun unchangedAppsNeverRescanAcrossRestartsIncludingIncompleteAndNegativeResults() = withCache { file ->
        var scans = 0
        val cache = ApplicationInventoryCache(file)
        val evidence = listOf(SensorEvidence.CODE, SensorEvidence.NONE, SensorEvidence.UNKNOWN)
        repeat(300) { index ->
            cache.resolve("app.$index", "revision1", "App $index", false, false) {
                scans++; evidence[index % evidence.size]
            }
        }
        cache.save()
        val restored = ApplicationInventoryCache(file)
        repeat(300) { index ->
            val value = restored.resolve("app.$index", "revision1", "App $index", false, false) {
                fail("Unchanged APK reopened"); SensorEvidence.UNKNOWN
            }
            assertEquals(evidence[index % evidence.size], value.evidence)
        }
        assertEquals(300, scans)
    }
    @Test fun versionUidSplitOrScannerRevisionChangeInvalidatesOnlyThatApp() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        cache.resolve("app.a", "v1", "A", false, false) { SensorEvidence.UNKNOWN }
        cache.resolve("app.b", "v1", "B", false, false) { SensorEvidence.CODE }
        cache.save()
        val restored = ApplicationInventoryCache(file)
        var scans = 0
        assertEquals(SensorEvidence.NONE, restored.resolve("app.a", "v2", "A", false, false) {
            scans++; SensorEvidence.NONE
        }.evidence)
        restored.resolve("app.b", "v1", "B", false, false) { fail("Unchanged neighbor"); SensorEvidence.NONE }
        assertEquals(1, scans)
    }
    @Test fun declaredAndObservedAppsDoNotOpenApks() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        assertEquals(SensorEvidence.DECLARED, cache.resolve("a", "v1", "A", true, false) {
            fail("Declared APK scanned"); SensorEvidence.UNKNOWN
        }.evidence)
        assertTrue(cache.resolve("b", "v1", "B", false, true) {
            fail("Observed APK scanned"); SensorEvidence.UNKNOWN
        }.observed)
        cache.save()
        assertTrue(ApplicationInventoryCache(file).resolve("b", "v1", "B", false, false) {
            fail("Historical observation rescanned"); SensorEvidence.UNKNOWN
        }.observed)
    }
    @Test fun observationCanPromoteNegativeCacheWithoutDiscardingEvidence() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        cache.resolve("a", "v1", "A", false, false) { SensorEvidence.NONE }
        val entry = cache.resolve("a", "v1", "A", false, true) { error("scan") }
        assertTrue(entry.observed)
        assertEquals(SensorEvidence.NONE, entry.evidence)
        assertFalse(cache.resolve("a", "v2", "A", false, false) { SensorEvidence.NONE }.observed)
    }
    @Test fun removalPrunesOnlyMissingPackages() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        listOf("a", "b").forEach { cache.resolve(it, "v1", it, false, false) { SensorEvidence.CODE } }
        cache.retain(setOf("b")); cache.save()
        val restored = ApplicationInventoryCache(file)
        assertNull(restored.get("a", "v1")); assertNotNull(restored.get("b", "v1"))
    }
    @Test fun corruptAndUnsupportedCachesRegenerate() = withCache { file ->
        for (data in listOf("broken", """{"schema":999,"apps":{}}""")) {
            file.writeText(data)
            val cache = ApplicationInventoryCache(file)
            var scanned = false
            cache.resolve("a", "v1", "A", false, false) { scanned = true; SensorEvidence.CODE }
            assertTrue(scanned)
            cache.save()
            assertEquals(SensorEvidence.CODE, ApplicationInventoryCache(file).get("a", "v1")!!.evidence)
        }
    }
    @Test fun interruptedWriteCannotReplaceLastCompleteSnapshot() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        cache.resolve("a", "v1", "A", false, false) { SensorEvidence.CODE }; cache.save()
        File(file.parentFile, file.name + ".pending").writeText("partial")
        assertEquals(SensorEvidence.CODE, ApplicationInventoryCache(file).get("a", "v1")!!.evidence)
    }
    @Test fun eachCompletedResultSurvivesBeforeInventoryFinishes() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        cache.resolve("a", "v1", "A", false, false) { SensorEvidence.UNKNOWN }; cache.save()
        // Next APK is still being scanned when the process dies.
        val restored = ApplicationInventoryCache(file)
        assertEquals(SensorEvidence.UNKNOWN, restored.get("a", "v1")!!.evidence)
        assertNull(restored.get("b", "v1"))
    }
}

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

class ApplicationSelectionTest {
    @Test fun packageSelectionRejectsCommandsDuplicatesAndComponents() {
        assertTrue(ApplicationSelection.valid(""))
        assertTrue(ApplicationSelection.valid("android,com.example.one"))
        for (value in listOf("com.a,com.a", "com.a/.Main", "com.a;id", "com.a\n", ",com.a", "com.a,")) {
            assertFalse(value, ApplicationSelection.valid(value))
        }
    }
    @Test fun sharedUidSelectionIsAtomic() {
        val siblings = setOf("com.a", "com.b")
        assertEquals(setOf("com.a", "com.b", "com.other"),
            ApplicationSelection.toggle(setOf("com.other"), siblings))
        assertEquals(setOf("com.other"),
            ApplicationSelection.toggle(setOf("com.a", "com.other"), siblings))
    }
    @Test fun cameraAndMicrophoneAreNotSensorEvidence() {
        assertFalse(SensorAppEvidence.declared(
            listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO"),
            listOf("android.hardware.camera", "android.hardware.microphone")))
        assertTrue(SensorAppEvidence.declared(emptyList(), listOf("android.hardware.sensor.gyroscope")))
        assertTrue(SensorAppEvidence.declared(listOf("android.permission.HIGH_SAMPLING_RATE_SENSORS"), emptyList()))
    }
    @Test fun codeScanFindsSignaturesAcrossChunkBoundaries() {
        val input = ByteArray(32760) + "Landroid/hardware/SensorManager;".toByteArray()
        assertTrue(SensorAppEvidence.scan(ByteArrayInputStream(input), input.size.toLong()).first)
        assertFalse(SensorAppEvidence.scan(ByteArrayInputStream("android.hardware.Camera".toByteArray()), 100).first)
        assertFalse(SensorAppEvidence.scan(ByteArrayInputStream(input), 100).first)
    }
    @Test fun observationsUseUidNotAttributionClassName() {
        assertEquals(setOf(10123, 10124), SensorAppEvidence.observedUids(
            "uid=10123 package: android.view.OrientationEventListener\nuid: 10124\nuid=1000"))
    }
}
