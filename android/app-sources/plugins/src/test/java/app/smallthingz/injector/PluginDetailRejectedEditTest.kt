package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import sun.misc.Unsafe

/** Exercise the real receipt handler without constructing Android services or dispatching work. */
class PluginDetailRejectedEditTest {
    private val manifest = PluginManifest.parse("""{
        "id":"rejected","name":"Rejected","version":"0.1.0","description":"Fixture",
        "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"},
        "ui":{"inputs":[
            {"id":"choice","label":"Choice","type":"choice","default":"old","options":[
                {"value":"old","label":"Old"},{"value":"submitted","label":"Submitted"},{"value":"newer","label":"Newer"}]},
            {"id":"toggle","label":"Toggle","type":"toggle","default":false},
            {"id":"slider","label":"Slider","type":"slider","min":0,"max":100,"default":10},
            {"id":"text","label":"Text","type":"text","default":""},
            {"id":"number","label":"Number","type":"number","default":1},
            {"id":"lower","label":"Lower","type":"slider","min":0,"max":100,"default":40},
            {"id":"upper","label":"Upper","type":"slider","min":0,"max":100,"default":80}],
            "ranges":[{"id":"limits","label":"Limits","lower":"lower","upper":"upper","minGap":1}]}
    }""")
    private val plugin = InstalledPlugin(manifest, File("installation-a"), File("state"), false)
    private val running = PluginReceipt("request", manifest.id, "configure", "running", "", 3)
    private val saved = manifest.ui!!.defaults()

    private fun field(name: String) = PluginDetailModel::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun set(model: PluginDetailModel, name: String, value: Any?) = field(name).set(model, value)
    @Suppress("UNCHECKED_CAST")
    private fun <T> get(model: PluginDetailModel, name: String) = field(name).get(model) as T

    private fun fixture(edits: Map<String, Any>, raw: Map<String, String> = emptyMap(), reset: Boolean = false): PluginDetailModel {
        val unsafeField = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val model = (unsafeField.get(null) as Unsafe).allocateInstance(PluginDetailModel::class.java) as PluginDetailModel
        set(model, "state", PluginDetailState(manifest = manifest, installed = plugin, inputs = saved,
            receipt = running, loading = "Saving…"))
        set(model, "observedId", manifest.id)
        // This is the delivery ordering while the submitting task still owns its worker slot.
        set(model, "busy", true)
        set(model, "inputDrafts", edits.toMutableMap())
        set(model, "rawInputDrafts", raw.toMutableMap())
        set(model, "pendingInputs", linkedMapOf<String, Any>())
        set(model, "committedInputs", linkedMapOf<String, Any>())
        val snapshots = edits.mapValues { (id, value) -> PluginInputDraftSnapshot(true, value, raw[id]) }
        val requestClass = PluginDetailModel::class.java.declaredClasses.single { it.simpleName == "InputRequest" }
        val constructor = requestClass.declaredConstructors.single { it.parameterCount == 4 }.apply { isAccessible = true }
        set(model, "inputRequest", constructor.newInstance(running.key, edits, snapshots, reset))
        return model
    }

    private fun deliver(model: PluginDetailModel, receipt: PluginReceipt) {
        PluginDetailModel::class.java.getDeclaredMethod("acceptReceipt", PluginReceipt::class.java)
            .apply { isAccessible = true }.invoke(model, receipt)
    }

    private fun queueNewer(model: PluginDetailModel, id: String, value: Any) {
        model.inputDrafts[id] = value
        val queuedClass = PluginDetailModel::class.java.declaredClasses.single { it.simpleName == "QueuedInput" }
        val constructor = queuedClass.declaredConstructors.single().apply { isAccessible = true }
        get<MutableMap<String, Any>>(model, "pendingInputs")[id] =
            constructor.newInstance(value, PluginInputDraftSnapshot(true, value, model.rawInputDrafts[id]))
    }

    @Test fun acknowledgedSaveStillCountsAsPendingWorkUntilSettingsReadback() {
        val model = fixture(mapOf("text" to "saved"))
        assertTrue(model.hasPendingInputWork)
        deliver(model, running.copy(status = "success", revision = 4))
        assertNull(get<Any?>(model, "inputRequest"))
        assertTrue(get<Boolean>(model, "refreshInputs"))
        // The receipt may clear loading before the follow-up input read starts.
        set(model, "state", model.state.copy(loading = null))
        assertTrue(model.hasPendingInputWork)
    }

    @Test fun rejectionReturnsDiscreteControlsToSavedWhileKeepingTextAndNumberDrafts() {
        val model = fixture(mapOf("choice" to "submitted", "toggle" to true, "slider" to 20,
            "text" to "keep text", "number" to 2.0), mapOf("text" to "keep text", "number" to "2.00"))
        val failed = running.copy(status = "fail", message = "No change control registered", revision = 4)
        deliver(model, failed)
        assertEquals(mapOf<String, Any?>("text" to "keep text", "number" to 2.0), model.inputDrafts)
        assertEquals(mapOf("text" to "keep text", "number" to "2.00"), model.rawInputDrafts)
        assertSame(saved, model.state.inputs)
        assertSame(failed, model.state.receipt)
        assertTrue(model.state.error)
        assertNull(get<Any?>(model, "inputRequest"))
    }

    @Test fun priorRejectionKeepsNewerEditAndItsQueuedRequest() {
        val model = fixture(mapOf("choice" to "submitted", "slider" to 20))
        queueNewer(model, "choice", "newer")
        deliver(model, running.copy(status = "fail", revision = 4))
        assertEquals("newer", model.inputDrafts["choice"])
        assertEquals(setOf("choice"), get<Map<String, Any>>(model, "pendingInputs").keys)
        assertFalse(model.inputDrafts.containsKey("slider"))
    }

    @Test fun staleSameRequestFailureCannotRetireDraftOrSubmission() {
        val model = fixture(mapOf("choice" to "submitted"))
        val request = get<Any>(model, "inputRequest")
        deliver(model, running.copy(status = "fail", revision = 2))
        assertEquals("submitted", model.inputDrafts["choice"])
        assertSame(request, get<Any>(model, "inputRequest"))
        assertSame(running, model.state.receipt)
    }

    @Test fun unknownOutcomeKeepsDraftEvidenceAndDoesNotQueueAnAutomaticRetry() {
        val model = fixture(mapOf("choice" to "submitted"))
        queueNewer(model, "slider", 30)
        val unknown = running.copy(status = "unknown", message = "Controller outcome is unconfirmed", revision = 4)
        deliver(model, unknown)
        assertEquals(mapOf<String, Any?>("choice" to "submitted", "slider" to 30), model.inputDrafts)
        assertSame(saved, model.state.inputs)
        assertSame(unknown, model.state.receipt)
        assertTrue(get<Map<String, Any>>(model, "pendingInputs").isEmpty())
    }

    @Test fun newerRangeEndpointPreservesBothDraftEndpoints() {
        val model = fixture(mapOf("lower" to 60, "upper" to 90))
        queueNewer(model, "lower", 65)
        deliver(model, running.copy(status = "fail", revision = 4))
        assertEquals(65, model.inputDrafts["lower"])
        assertEquals(90, model.inputDrafts["upper"])
    }

    @Test fun sliderWithTypedRawDraftAndFailedResetKeepTheirEvidence() {
        val typed = fixture(mapOf("slider" to 20), mapOf("slider" to "020"))
        deliver(typed, running.copy(status = "fail", revision = 4))
        assertEquals(20, typed.inputDrafts["slider"])
        assertEquals("020", typed.rawInputDrafts["slider"])
        val reset = fixture(mapOf("choice" to "submitted"), reset = true)
        deliver(reset, running.copy(status = "fail", revision = 4))
        assertEquals("submitted", reset.inputDrafts["choice"])
    }

    @Test fun successorRetiresTheActualModelQueueAndIgnoresLateOldReceipts() {
        val model = fixture(mapOf("choice" to "submitted"))
        queueNewer(model, "slider", 30)
        val accepted = PluginDetailModel::class.java
            .getDeclaredMethod("acceptInstallationObservation", String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(model, manifest.id, "installation-b") as Boolean
        assertFalse(accepted)
        assertTrue(model.state.removed)
        assertNull(model.state.installed)
        assertNull(model.state.inputs)
        assertNull(get<Any?>(model, "inputRequest"))
        assertTrue(get<Map<String, Any>>(model, "pendingInputs").isEmpty())
        val retired = model.state
        deliver(model, running.copy(status = "fail", revision = 4))
        assertSame(retired, model.state)
        assertSame(running, model.state.receipt)
    }
}
