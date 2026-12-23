package app.smallthingz.injector

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ControlApplicationDetailsTest {
    private val app = SelectableApplication("example.app", "Example", 10001, false,
        SensorEvidence.OBSERVED, setOf("example.app", "example.sibling"))
    private val emptyDetails = SensorApplicationDetailsResult.Ready(SensorApplicationDeclarations(emptyList(), emptyList()))

    private fun plugin(filter: String = "sensors", generation: String = "installation-a") = InstalledPlugin(
        PluginManifest.parse("""{
            "id":"sensor-blocker","name":"Sensor blocker","version":"0.1.0","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"},
            "ui":{"inputs":[{"id":"applications","label":"Applications","type":"applications",
                "applicationFilter":"$filter","default":""}]}
        }"""), File(generation), File("state"), false)

    private inner class Source : ControlApplicationDetailsSource {
        var installed: InstalledPlugin? = plugin()
        var snapshot = PluginRuntimeState("sensor-blocker", "installation-a", false, null, inputRevision = 7)
        var values: Map<String, Any> = mapOf("applications" to "example.sibling")
        var inputFailure: Exception? = null
        var catalogState = ApplicationCatalogState(ApplicationCatalog(listOf(app), "Live sensor usage unavailable."), false)
        var declaration: Deferred<SensorApplicationDetailsResult> = CompletableDeferred(emptyDetails)
        var declarationCalls = 0
        var historyAvailable = true
        var lastLookup: Pair<String, Int>? = null
        var readInputs: () -> Unit = {}
        var readCatalog: () -> Unit = {}
        override fun plugin(id: String) = installed
        override fun runtime(id: String) = snapshot.takeIf { historyAvailable }
        override fun inputs(plugin: InstalledPlugin): Map<String, Any> {
            readInputs()
            inputFailure?.let { throw it }
            return values
        }
        override fun catalog(filter: String): ApplicationCatalogState { readCatalog(); return catalogState }
        override fun declarations(packageName: String, uid: Int): Deferred<SensorApplicationDetailsResult> {
            declarationCalls++
            lastLookup = packageName to uid
            return declaration
        }
    }

    private fun args(packageName: String = app.packageName) = JSONObject()
        .put("plugin_id", "sensor-blocker").put("package_name", packageName)
    private fun reader(source: Source, polls: ControlApplicationDeclarationReads = ControlApplicationDeclarationReads { 0L }) =
        ControlApplicationDetails(source, polls)
    private fun settings(source: Source, betweenSnapshots: () -> Unit = {}): ControlApplicationSettingsProjection {
        val plugin = requireNotNull(source.installed)
        return readControlApplicationSettings(source, plugin, plugin.manifest.ui!!.inputs.single(), betweenSnapshots)
    }

    @Test fun savedSelectionIsSharedUidIntentEvenWhilePluginIsDisabled() {
        val source = Source()
        val result = reader(source).read(args())
        assertEquals("ready", result.getString("status"))
        assertEquals("installation-a", result.getString("installation_id"))
        assertEquals(7, result.getLong("settings_revision").toInt())
        assertEquals("saved_inputs", result.getString("selection_source"))
        assertTrue(result.getBoolean("selected"))
        assertTrue(result.isNull("unavailable_reason"))
        assertFalse(result.has("blocked"))
        assertFalse(result.has("effective"))
        assertFalse(result.has("pending"))
        assertEquals(app.packageName to app.uid, source.lastLookup)
        val item = controlApplicationDetailsItem(app, "sensors", setOf("example.sibling"))
        item.keys().forEach { assertEquals(it, item.get(it).toString(), result.get(it).toString()) }
    }

    @Test fun coreUidExplanationWinsOverSessionErrorExactlyAsInGrid() {
        val core = app.copy(uid = 1000)
        val item = controlApplicationDetailsItem(core, "sensors", null, ApplicationUnavailableReason("Session unavailable"))
        assertTrue(item.isNull("selected"))
        assertEquals(coreApplicationUnavailableReason(core, "sensors")!!.message, item.getString("unavailable_reason"))
        assertTrue(item.getString("unavailable_reason").contains("shared by 2 apps"))
        assertEquals("Session unavailable", controlApplicationDetailsItem(app, "sensors", emptySet(),
            ApplicationUnavailableReason("Session unavailable")).getString("unavailable_reason"))
    }

    @Test fun declarationStructureUsesUiEvidenceGrantStatesAndSections() {
        val source = Source()
        val declarations = SensorApplicationDeclarations(listOf(
            SensorDeclaredPermission("android.permission.BODY_SENSORS", false),
            SensorDeclaredPermission("android.permission.ACTIVITY_RECOGNITION", true),
            SensorDeclaredPermission("android.permission.HIGH_SAMPLING_RATE_SENSORS", null)),
            listOf(SensorDeclaredFeature("android.hardware.sensor.gyroscope", false),
                SensorDeclaredFeature("android.hardware.sensor.accelerometer", true)))
        source.declaration = CompletableDeferred(SensorApplicationDetailsResult.Ready(declarations))
        val sensor = reader(source).read(args()).getJSONObject("sensor_details")
        assertEquals("ready", sensor.getString("status"))
        assertEquals("observed", sensor.getString("evidence"))
        assertEquals(sensorApplicationEvidence(app.evidence), sensor.getString("evidence_description"))
        assertEquals(SENSOR_APPLICATION_BLOCKING_SCOPE, sensor.getString("blocking_scope"))
        assertTrue(sensor.getBoolean("observed_use_may_be_shared"))
        assertFalse(sensor.getBoolean("truncated"))
        val permissions = sensor.getJSONArray("permissions")
        assertTrue(permissions.getJSONObject(0).getBoolean("granted"))
        assertFalse(permissions.getJSONObject(1).getBoolean("granted"))
        assertTrue(permissions.getJSONObject(2).isNull("granted"))
        assertTrue(sensor.getJSONArray("features").getJSONObject(0).getBoolean("required"))
        val sections = sensor.getJSONArray("sections")
        sensorApplicationDeclarationSections(declarations).forEachIndexed { index, section ->
            assertEquals(section.title, sections.getJSONObject(index).getString("title"))
            assertEquals(section.text, sections.getJSONObject(index).getString("text"))
        }
    }

    @Test fun internetGridDoesNotStartSensorRead() {
        val internet = plugin("internet")
        val source = Source().apply { installed = internet }
        val result = reader(source).read(args())
        assertEquals("ready", result.getString("status"))
        assertEquals("internet", result.getString("filter"))
        assertTrue(result.isNull("sensor_details"))
        assertEquals(0, source.declarationCalls)
    }

    @Test fun missingPluginGridAndCatalogDoNotReadArbitraryPackages() {
        val source = Source().apply { installed = null }
        assertEquals("not_found", reader(source).read(args()).getString("status"))
        source.installed = plugin().let { it.copy(manifest = PluginManifest.parse("""{
            "id":"sensor-blocker","name":"Fixture","version":"0.1.0","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"}
        }""")) }
        assertEquals("unavailable", reader(source).read(args()).getString("status"))
        source.installed = plugin()
        source.catalogState = ApplicationCatalogState()
        assertEquals("loading", reader(source).read(args()).getString("status"))
        source.catalogState = ApplicationCatalogState(ApplicationCatalog(emptyList(), null), false)
        assertEquals("not_found", reader(source).read(args()).getString("status"))
        source.catalogState = source.catalogState.copy(error = "Apps could not be read.")
        val failed = reader(source).read(args())
        assertEquals("unavailable", failed.getString("status"))
        assertEquals("Apps could not be read.", failed.getString("catalog_error"))
        assertEquals(0, source.declarationCalls)
    }

    @Test fun missingCatalogRowNeverInfersUidSelectionFromExactSavedMembership() {
        for (loading in listOf(false, true)) for (saved in listOf("example.app", "example.sibling", "")) {
            val source = Source().apply {
                values = mapOf("applications" to saved)
                catalogState = ApplicationCatalogState(ApplicationCatalog(emptyList(), null), loading)
            }
            val result = reader(source).read(args())
            assertEquals(if (loading) "loading" else "not_found", result.getString("status"))
            assertTrue(result.isNull("selected"))
            assertEquals(saved == "example.app", result.getBoolean("exact_saved_package"))
            assertEquals("saved_inputs", result.getString("selection_source"))
            assertEquals(0, source.declarationCalls)
        }
        val source = Source().apply {
            catalogState = ApplicationCatalogState(ApplicationCatalog(emptyList(), null), false)
            inputFailure = PluginInputStateException("Invalid settings")
        }
        val unknown = reader(source).read(args())
        assertTrue(unknown.isNull("selected"))
        assertTrue(unknown.isNull("exact_saved_package"))
        assertTrue(unknown.isNull("settings_revision"))
    }

    @Test fun sharedSettingsProjectionGuardsConfigureBeforeAndAfterRead() {
        for (status in listOf("running", "waiting")) for (startsDuringRead in listOf(false, true)) {
            val source = Source()
            val configure = source.snapshot.copy(receipt = PluginReceipt("key", "sensor-blocker", "configure", status, ""))
            if (!startsDuringRead) source.snapshot = configure
            val projection = settings(source) { if (startsDuringRead) source.snapshot = configure }
            assertEquals("ready", projection.status)
            assertEquals("installation-a", projection.installationId)
            assertNull(projection.savedSelection)
            assertNull(projection.settingsRevision)
            assertTrue(projection.sessionUnavailable!!.message.contains("not available yet"))
            val item = controlApplicationDetailsItem(app, "sensors", projection.savedSelection, projection.sessionUnavailable)
            assertTrue(item.isNull("selected"))
            assertEquals(projection.sessionUnavailable.message, item.getString("unavailable_reason"))
        }
    }

    @Test fun sharedSettingsProjectionKeepsUnknownReceiptSeparateFromVerifiedSavedIntent() {
        val source = Source().apply {
            snapshot = snapshot.copy(receipt = PluginReceipt("key", "sensor-blocker", "configure", "unknown", ""))
        }
        val projection = settings(source)
        assertEquals("ready", projection.status)
        assertEquals(7L, projection.settingsRevision)
        assertEquals(setOf("example.sibling"), projection.savedSelection)
        assertTrue(projection.sessionUnavailable!!.message.contains("unconfirmed"))
        val item = controlApplicationDetailsItem(app, "sensors", projection.savedSelection, projection.sessionUnavailable)
        assertTrue(item.getBoolean("selected"))
        val detail = reader(source).read(args())
        assertEquals(item.getString("unavailable_reason"), detail.getString("unavailable_reason"))
        assertEquals(projection.settingsRevision, detail.getLong("settings_revision"))
    }

    @Test fun sharedSettingsProjectionDoesNotExposeFailedInvalidOrMissingInputsAsEmptySelection() {
        for (failure in listOf(PluginInputStateException("Corrupt settings"), IllegalStateException("Storage unavailable"))) {
            val source = Source().apply { inputFailure = failure }
            val projection = settings(source)
            assertNull(projection.savedSelection)
            assertNull(projection.settingsRevision)
            assertNotNull(projection.sessionUnavailable)
            assertEquals(reader(source).read(args()).getString("unavailable_reason"), projection.sessionUnavailable!!.message)
        }
        for (values in listOf(emptyMap<String, Any>(), mapOf("applications" to 5), mapOf("applications" to "bad package"))) {
            val source = Source().apply { this.values = values }
            val projection = settings(source)
            assertNull(projection.savedSelection)
            assertNull(projection.settingsRevision)
            assertNotNull(projection.sessionUnavailable)
        }
    }

    @Test fun sharedSettingsProjectionRejectsReplacementRemovalAndChangingRevisions() {
        for (replacement in listOf<InstalledPlugin?>(plugin(generation = "installation-b"), null)) {
            val source = Source()
            val projection = settings(source) { source.installed = replacement }
            assertEquals("conflict", projection.status)
            assertNull(projection.savedSelection)
            assertNull(projection.settingsRevision)
            assertNotNull(projection.sessionUnavailable)
        }
        val source = Source()
        val changed = settings(source) { source.snapshot = source.snapshot.copy(inputRevision = 8) }
        assertNull(changed.savedSelection)
        assertNull(changed.settingsRevision)
        source.historyAvailable = false
        val unavailable = settings(source)
        assertEquals("unavailable", unavailable.status)
        assertNull(unavailable.savedSelection)
        assertNull(unavailable.settingsRevision)
        assertTrue(unavailable.sessionUnavailable!!.message.contains("history is unavailable"))
    }

    @Test fun corruptOrRacingSettingsNeverReportFalseSelection() {
        for (failure in listOf(PluginInputStateException("Bad settings"), IllegalStateException("Read failed"))) {
            val source = Source().apply { inputFailure = failure }
            val result = reader(source).read(args())
            assertTrue(result.isNull("selected"))
            val expected = applicationSessionUnavailableReason(PluginDetailState(installed = source.installed,
                inputError = failure.message, corruptInputs = failure is PluginInputStateException), "installation-a")
            assertEquals(expected!!.message, result.getString("unavailable_reason"))
        }
        val source = Source().apply { readInputs = { snapshot = snapshot.copy(inputRevision = 8) } }
        val result = reader(source).read(args())
        assertTrue(result.isNull("selected"))
        assertTrue(result.isNull("settings_revision"))
        assertTrue(result.getString("unavailable_reason").contains("not available yet"))
    }

    @Test fun unavailableHistoryAndSettingsChangesDuringCatalogReadCannotClaimSavedSelection() {
        val source = Source().apply { historyAvailable = false }
        val unavailable = reader(source).read(args())
        assertEquals("unavailable", unavailable.getString("status"))
        assertTrue(unavailable.isNull("selected"))
        assertEquals(0, source.declarationCalls)
        source.historyAvailable = true
        source.readCatalog = { source.snapshot = source.snapshot.copy(inputRevision = 8) }
        val changed = reader(source).read(args())
        assertTrue(changed.isNull("selected"))
        assertTrue(changed.isNull("settings_revision"))
    }

    @Test fun inFlightConfigureAndUnknownOutcomeMatchUiAvailability() {
        for (status in listOf("running", "waiting", "unknown")) {
            val source = Source().apply {
                snapshot = snapshot.copy(receipt = PluginReceipt("key", "sensor-blocker", "configure", status, ""))
            }
            val result = reader(source).read(args())
            if (status == "unknown") {
                assertTrue(result.getBoolean("selected"))
                assertTrue(result.getString("unavailable_reason").contains("unconfirmed"))
            } else {
                assertTrue(result.isNull("selected"))
                assertTrue(result.isNull("settings_revision"))
            }
        }
    }

    @Test fun runtimeOrFinalInstallationChangeCannotPublishDetailsFromOldGeneration() {
        val source = Source().apply { snapshot = snapshot.copy(installationId = "other") }
        assertEquals("conflict", reader(source).read(args()).getString("status"))
        assertEquals(0, source.declarationCalls)
        source.snapshot = source.snapshot.copy(installationId = "installation-a")
        source.readInputs = { source.snapshot = source.snapshot.copy(installationId = "other") }
        assertEquals("conflict", reader(source).read(args()).getString("status"))
        source.readInputs = {}
        source.snapshot = source.snapshot.copy(installationId = "installation-a")
        source.readCatalog = { source.installed = plugin(generation = "installation-b") }
        val result = reader(source).read(args())
        assertEquals("conflict", result.getString("status"))
        assertFalse(result.has("sensor_details"))
        assertFalse(result.has("selected"))
    }

    @Test fun unfinishedReadReturnsLoadingWithoutWaitingAndSurvivesNewHelperInstances() {
        val source = Source()
        val deferred = CompletableDeferred<SensorApplicationDetailsResult>()
        source.declaration = deferred
        val polls = ControlApplicationDeclarationReads { 0L }
        repeat(3) {
            assertEquals("loading", reader(source, polls).read(args()).getJSONObject("sensor_details").getString("status"))
        }
        assertEquals(1, source.declarationCalls)
        deferred.complete(emptyDetails)
        assertEquals("ready", reader(source, polls).read(args()).getJSONObject("sensor_details").getString("status"))
        assertEquals(1, source.declarationCalls)
    }

    @Test fun timeoutPreservesAdmissionAndNeverCancelsExternalWorker() {
        var time = 0L
        val polls = ControlApplicationDeclarationReads { time }
        val key = ControlApplicationDeclarationKey("sensor-blocker", "installation-a", app.packageName, app.uid)
        val pending = CompletableDeferred<SensorApplicationDetailsResult>()
        assertNull(polls.read(key) { pending })
        time = 3_000
        repeat(3) { assertEquals(SensorApplicationDetailsResult.Failure.TIMEOUT, polls.read(key) { error("Duplicate read") }) }
        assertFalse(pending.isCancelled)
        assertEquals(SensorApplicationDetailsResult.Failure.BUSY,
            polls.read(key.copy(packageName = "other.app")) { error("Queued read") })
        pending.complete(emptyDetails)
        assertEquals(SensorApplicationDetailsResult.Failure.TIMEOUT, polls.read(key) { error("Late result") })
        assertEquals(emptyDetails, polls.read(key) { CompletableDeferred(emptyDetails) })
    }

    @Test fun delayedPollingDoesNotTurnTimelyCompletionIntoTimeout() {
        var time = 0L
        val polls = ControlApplicationDeclarationReads { time }
        val key = ControlApplicationDeclarationKey("sensor-blocker", "installation-a", app.packageName, app.uid)
        val pending = CompletableDeferred<SensorApplicationDetailsResult>()
        assertNull(polls.read(key) { pending })
        time = 100
        pending.complete(emptyDetails)
        time = 20_000
        assertEquals(emptyDetails, polls.read(key) { error("Must consume completed read") })
    }

    @Test fun generationAndUidChangesNeverReuseOldDeclarationResult() {
        for (change in listOf<(ControlApplicationDeclarationKey) -> ControlApplicationDeclarationKey>(
            { it.copy(installationId = "installation-b") }, { it.copy(uid = 20001) },
            { it.copy(pluginId = "other-plugin") }, { it.copy(packageName = "other.app") })) {
            val key = ControlApplicationDeclarationKey("sensor-blocker", "installation-a", app.packageName, app.uid)
            val polls = ControlApplicationDeclarationReads { 0L }
            val pending = CompletableDeferred<SensorApplicationDetailsResult>()
            assertNull(polls.read(key) { pending })
            assertEquals(SensorApplicationDetailsResult.Failure.BUSY, polls.read(change(key)) { error("Must not queue") })
            pending.complete(emptyDetails)
            assertEquals(SensorApplicationDetailsResult.Failure.IDENTITY_CHANGED,
                polls.read(change(key)) { CompletableDeferred(SensorApplicationDetailsResult.Failure.IDENTITY_CHANGED) })
        }
    }

    @Test fun readerFailuresRemainStructuredAndDoNotLeakExceptionDetails() {
        val source = Source()
        for (failure in SensorApplicationDetailsResult.Failure.entries) {
            source.declaration = CompletableDeferred(failure)
            val sensor = reader(source).read(args()).getJSONObject("sensor_details")
            assertEquals(failure.name.lowercase(java.util.Locale.ROOT), sensor.getString("status"))
            assertEquals(failure.message, sensor.getString("error"))
            assertFalse(sensor.has("permissions"))
        }
        source.declaration = CompletableDeferred<SensorApplicationDetailsResult>().apply {
            completeExceptionally(SecurityException("Private service data"))
        }
        assertEquals("unavailable", reader(source).read(args()).getJSONObject("sensor_details").getString("status"))
    }

    @Test fun largeUnicodeDeclarationsAndLabelsFitBothStructuredAndTextRpcCopies() {
        val source = Source()
        val declarations = SensorApplicationDeclarations(sensorApplicationPermissionLabels.keys.map { SensorDeclaredPermission(it, null) },
            List(256) { SensorDeclaredFeature("android.hardware.sensor.$it" + "😀".repeat(80), false) })
        source.declaration = CompletableDeferred(SensorApplicationDetailsResult.Ready(declarations))
        source.catalogState = ApplicationCatalogState(ApplicationCatalog(listOf(app.copy(label = "😀\u0001".repeat(2000),
            sharedPackages = (0..255).map { "example." + "x".repeat(220) + it }.toSet())), "\u0001".repeat(9000)),
            loading = false, error = "\u0001".repeat(9000))
        val result = reader(source).read(args())
        assertTrue(result.getBoolean("name_truncated"))
        assertTrue(result.getBoolean("shared_packages_truncated"))
        assertEquals(256, result.getInt("shared_package_count"))
        val sensor = result.getJSONObject("sensor_details")
        assertTrue(sensor.getBoolean("truncated"))
        val sections = sensor.getJSONArray("sections")
        assertEquals("Partial details", sections.getJSONObject(sections.length() - 1).getString("title"))
        assertTrue(sensor.toString().toByteArray(Charsets.UTF_8).size <= 6144)
        assertTrue(result.toString().toByteArray(Charsets.UTF_8).size <= 12 * 1024)
        val rpc = JSONObject().put("jsonrpc", "2.0").put("id", "1").put("result", JSONObject()
            .put("structuredContent", result).put("content", JSONArray().put(JSONObject()
                .put("type", "text").put("text", result.toString()))))
        assertTrue(rpc.toString().toByteArray(Charsets.UTF_8).size < 64 * 1024)
        assertFalse(result.getString("name").last().isHighSurrogate())
    }
}
