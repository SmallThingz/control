package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginInputsTest {
    @get:Rule val temp = TemporaryFolder()

    private val manifest = """{"id":"floating","name":"Floating","version":"1","description":"Example","backend":"app","runtime":"shell","hooks":{"run":"run.sh"}}"""
    private val ui = """
        {"groups":[{"id":"windows","label":"Windows"}],"futureLayout":true,"inputs":[
            {"id":"limit","label":"Window limit","type":"slider","group":"windows","min":1,"max":10,"step":2,"default":3},
            {"id":"enabled","label":"Enabled","type":"toggle","default":true},
            {"id":"note","label":"Note","type":"text","default":""},
            {"id":"scale","label":"Scale","type":"number","min":0,"default":1.5},
            {"id":"mode","label":"Mode","type":"choice","default":"","options":[{"value":"","label":"Automatic"}]}
        ]}
    """.trimIndent()

    @Test fun parsesOrderedSchemaAndKeepsLegacyManifestsValid() {
        assertNull(PluginManifest.parse(manifest).ui)
        val schema = checkNotNull(PluginManifest.parse(withUi(ui)).ui)
        assertEquals(listOf(PluginInputGroup("windows", "Windows")), schema.groups)
        assertEquals(listOf("limit", "enabled", "note", "scale", "mode"), schema.defaults().keys.toList())
        val json = PluginInputs.toJson(schema.defaults())
        assertEquals(3, json.getInt("limit"))
        assertTrue(json.getBoolean("enabled"))
        assertEquals("", json.getString("note"))
        assertEquals(1.5, json.getDouble("scale"), 0.0)
        assertEquals("", json.getString("mode"))
        assertEquals(10, schema.inputs.first().max)
    }

    @Test fun invalidDefaultIdentifiesAffectedField() {
        val error = assertThrows(PluginInputValidationException::class.java) {
            PluginInputs.parse(JSONObject(ui.replace("\"default\":3", "\"default\":4")))
        }
        assertEquals("limit", error.inputId)
        assertTrue(error.message.orEmpty().contains("steps of 2"))
    }

    @Test fun savesPartialEditsAndRevalidatesAfterReplacement() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val plugin = store.install(archive(ui).inputStream())
        assertEquals(3, PluginInputs.load(plugin).getInt("limit"))
        assertEquals(7, PluginInputs.save(plugin, JSONObject().put("limit", 7)).getInt("limit"))
        val reopened = PluginStore(root)
        val error = assertThrows(PluginInputValidationException::class.java) {
            PluginInputs.save(reopened, plugin, mapOf("note" to "ignored", "limit" to 8))
        }
        assertEquals("limit", error.inputId)
        assertEquals("", PluginInputs.loadValues(plugin)["note"])
        assertEquals(7, PluginInputs.save(reopened, plugin, mapOf("note" to "saved"))["limit"])

        val replacement = reopened.install(archive(ui.replace("\"max\":10", "\"max\":5")).inputStream(), replace = true)
        assertEquals(3, PluginInputs.load(replacement).getInt("limit"))
        assertEquals("saved", PluginInputs.load(replacement).getString("note"))
        assertThrows(IllegalStateException::class.java) {
            PluginInputs.save(store, plugin, mapOf("note" to "stale"))
        }
        store.remove(plugin.manifest.id)
        val fresh = store.install(archive(ui).inputStream())
        assertEquals("", PluginInputs.load(fresh).getString("note"))
    }

    @Test fun rejectedEditsAndCorruptStateLeaveFileIntactUntilExplicitReset() {
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive(ui).inputStream())
        PluginInputs.save(store, plugin, mapOf("note" to "saved"))
        val state = File(plugin.stateDirectory, ".injector-inputs.json")
        val original = state.readText()
        val oversized = assertThrows(IllegalArgumentException::class.java) {
            PluginInputs.save(store, plugin, mapOf("note" to "\u00e9".repeat(16384)))
        }
        assertTrue(oversized.message.orEmpty().contains("32768 bytes"))
        val nul = assertThrows(PluginInputValidationException::class.java) {
            PluginInputs.save(store, plugin, mapOf("note" to "bad\u0000value"))
        }
        assertEquals("note", nul.inputId)
        assertEquals(original, state.readText())

        for (bad in listOf("{broken", " ".repeat(32769), "{\"note\":\"\\u0000\"}")) {
            state.writeText(bad)
            assertThrows(PluginInputStateException::class.java) { PluginInputs.load(plugin) }
            assertThrows(PluginInputStateException::class.java) {
                PluginInputs.save(store, plugin, mapOf("note" to "try again"))
            }
            assertEquals(bad, state.readText())
            assertEquals("", PluginInputs.reset(store, plugin)["note"])
            assertTrue(!state.exists())
        }
    }

    @Test fun configureStagesCompleteValuesAndPublishesOnlyAfterAcknowledgement() {
        val store = PluginStore(temp.newFolder())
        val plugin = store.install(archive(ui).inputStream())
        PluginInputs.save(store, plugin, mapOf("note" to "keep"))
        store.claimRun(plugin.manifest.id).use {
            val original = PluginInputs.loadValues(plugin)
            assertThrows(IllegalArgumentException::class.java) {
                PluginInputs.changeClaimed(plugin, mapOf("limit" to 7), false) { old, proposed ->
                    assertEquals(original, old)
                    assertEquals(original + ("limit" to 7), proposed)
                    assertEquals(original, PluginInputs.loadValues(plugin))
                    throw IllegalArgumentException("Worker rejected settings")
                }
            }
            assertEquals(original, PluginInputs.loadValues(plugin))
            assertThrows(PluginInputValidationException::class.java) {
                PluginInputs.changeClaimed(plugin, mapOf("limit" to 8), false) { _, _ -> error("Invalid edit dispatched") }
            }
            val saved = PluginInputs.changeClaimed(plugin, mapOf("limit" to 9), false) { _, _ ->
                assertEquals(original, PluginInputs.loadValues(plugin))
            }
            assertEquals(saved, PluginInputs.loadValues(plugin))
            assertEquals(9, saved["limit"])
            assertTrue(plugin.stateDirectory.list().orEmpty().none { it.startsWith(".injector-inputs-") })
        }
        store.setEnabled(plugin.manifest.id, true)
        assertThrows(IllegalStateException::class.java) { PluginInputs.save(store, plugin, mapOf("limit" to 7)) }
        assertThrows(IllegalStateException::class.java) { PluginInputs.reset(store, plugin) }
        assertEquals(9, PluginInputs.loadValues(plugin)["limit"])
    }

    @Test fun republishesAcknowledgedValuesAfterFinalMoveFails() {
        val store = PluginStore(temp.newFolder())
        val installed = store.install(archive(ui).inputStream())
        val original = PluginInputs.save(store, installed, mapOf("note" to "keep"))
        store.setEnabled(installed.manifest.id, true)
        val plugin = checkNotNull(store.get(installed.manifest.id))
        val state = File(plugin.stateDirectory, ".injector-inputs.json")
        val saved = state.readText()
        var applyCalls = 0
        var acknowledged: Map<String, Any>? = null
        store.claimRun(plugin.manifest.id).use {
            assertThrows(PluginUnknown::class.java) {
                PluginInputs.changeClaimed(plugin, mapOf("limit" to 7), reset = false) { _, candidate ->
                    applyCalls++
                    val pending = plugin.stateDirectory.listFiles().orEmpty().single {
                        it.name.startsWith(".injector-inputs-")
                    }
                    assertEquals(PluginInputs.toJson(candidate).toString(), pending.readText())
                    assertTrue(pending.delete())
                    acknowledged = candidate
                }
            }
            assertEquals(saved, state.readText())
        }
        store.claimRun(plugin.manifest.id).use {
            val candidate = checkNotNull(acknowledged)
            assertEquals(original + ("limit" to 7), candidate)
            PluginInputs.publishAcknowledged(plugin, candidate, reset = false)
            assertEquals(candidate, PluginInputs.loadValues(plugin))
        }
        assertEquals(1, applyCalls)
    }

    @Test fun rejectsInvalidAcknowledgedCandidatesAndCanResetCorruptState() {
        val store = PluginStore(temp.newFolder())
        val schema = JSONObject(ui)
        val inputs = schema.getJSONArray("inputs")
        val lower = inputs.getJSONObject(0).put("max", 9)
        inputs.put(JSONObject(lower.toString()).put("id", "upper").put("default", 9))
        schema.put("ranges", JSONArray().put(
            JSONObject("""{"id":"range","label":"Range","lower":"limit","upper":"upper","minGap":2}""")
        ))
        val plugin = store.install(archive(schema.toString()).inputStream())
        val saved = PluginInputs.save(store, plugin, mapOf("note" to "keep"))
        val state = File(plugin.stateDirectory, ".injector-inputs.json")
        val original = state.readText()
        store.claimRun(plugin.manifest.id).use {
            for (invalid in listOf(saved - "note", saved + ("extra" to true), saved + ("limit" to 8),
                saved + ("upper" to 3), saved + ("note" to "\u00e9".repeat(16384)))) {
                assertThrows(IllegalArgumentException::class.java) {
                    PluginInputs.publishAcknowledged(plugin, invalid, reset = false)
                }
                assertEquals(original, state.readText())
            }
            assertThrows(IllegalArgumentException::class.java) {
                PluginInputs.publishAcknowledged(plugin, saved, reset = true)
            }
            assertEquals(original, state.readText())
            state.writeText("{broken")
            val defaults = checkNotNull(plugin.manifest.ui).defaults()
            PluginInputs.publishAcknowledged(plugin, defaults, reset = true)
            assertTrue(!state.exists())
            assertEquals(defaults, PluginInputs.loadValues(plugin))
        }
    }

    private fun presentation(metadata: Any, schema: JSONObject = JSONObject(ui)): PluginPresentationSpec =
        checkNotNull(PluginManifest.parse(withUi(schema.put("presentation", metadata).toString())).presentation)

    @Test fun presentationIsOptionalAndIgnoresFutureKeys() {
        assertNull(PluginManifest.parse(manifest).presentation)
        assertNull(PluginManifest.parse(withUi(ui)).presentation)
        assertEquals(PluginPresentationSpec(PluginPresentationIcon.PLUGIN, null, emptyMap(), null),
            presentation(JSONObject().put("future", true)))
        for (icon in PluginPresentationIcon.values()) {
            assertEquals(icon, presentation(JSONObject().put("icon", icon.name.lowercase())).icon)
        }
    }

    @Test fun rendersHeadlineAndPreservesSuffixSpacing() {
        val spec = presentation(JSONObject().put("headline", "{mode} {limit}/{scale} {enabled} {limit}")
            .put("description", "Adjust frequency").put("sliderUnits", JSONObject().put("limit", " MHz")))
        assertEquals("Adjust frequency", spec.description)
        assertEquals(mapOf("limit" to " MHz"), spec.sliderUnits)
        val headline = checkNotNull(spec.headline)
        assertEquals(setOf("mode", "limit", "scale", "enabled"), headline.inputIds)
        val values = mapOf("mode" to "{limit}", "limit" to "3", "scale" to "1.5", "enabled" to "On")
        assertEquals("{limit} 3/1.5 On 3", headline.render(values))
        assertNull(headline.render(values - "scale"))
        assertEquals("Static", presentation(JSONObject().put("headline", "Static")).headline?.render(emptyMap()))
    }

    @Test fun comparesPresentationByValueForCatalogInstall() {
        val schema = JSONObject(ui).put("presentation", JSONObject().put("headline", "{limit} windows"))
        val expected = PluginManifest.parse(withUi(schema.toString()))
        val store = PluginStore(temp.newFolder())
        val installed = store.installChecked(archive(schema.toString()).inputStream(), replace = false, expected = expected)
        assertEquals(expected, installed.manifest)
    }

    @Test fun rejectsMalformedPresentationFieldsAndReferences() {
        val invalid = listOf("{", "}", "{}", "{{limit}}", "{limit", "{1a}", "{missing}", "{note}",
            "{limit}".repeat(9), "x".repeat(121), "x\ny", "\u0001x", "x\u2028y", "  ")
        for (template in invalid) {
            assertThrows(IllegalArgumentException::class.java) { presentation(JSONObject().put("headline", template)) }
        }
        for (metadata in listOf(JSONObject.NULL, false, JSONObject().put("icon", "CPU"),
            JSONObject().put("headline", false), JSONObject().put("description", JSONObject.NULL),
            JSONObject().put("description", "x".repeat(241)), JSONObject().put("sliderUnits", false))) {
            assertThrows(IllegalArgumentException::class.java) { presentation(metadata) }
        }
        for ((id, suffix) in listOf("missing" to "%", "scale" to "%", "limit" to "x".repeat(17),
            "limit" to "\tMHz", "limit" to 4)) {
            assertThrows(IllegalArgumentException::class.java) {
                presentation(JSONObject().put("sliderUnits", JSONObject().put(id, suffix)))
            }
        }
    }

    @Test fun acceptsBoundaryLengthsAndLimitsUnitEntries() {
        val schema = JSONObject(ui)
        val inputs = schema.getJSONArray("inputs")
        val units = JSONObject()
        for (i in 1..17) {
            inputs.put(JSONObject(inputs.getJSONObject(0).toString()).put("id", "slider$i"))
            if (i <= 16) units.put("slider$i", "x".repeat(16))
        }
        val metadata = JSONObject().put("sliderUnits", units).put("description", "x".repeat(240))
            .put("headline", "{limit}".repeat(8).padEnd(120, '!'))
        assertEquals(16, presentation(metadata, schema).sliderUnits.size)
        units.put("slider17", "%")
        assertThrows(IllegalArgumentException::class.java) { presentation(metadata, schema) }
    }

    @Test fun boundsOnlyReferencedChoiceLabels() {
        val schema = JSONObject(ui)
        val option = schema.getJSONArray("inputs").getJSONObject(4).getJSONArray("options").getJSONObject(0)
        val metadata = JSONObject().put("headline", "{mode}")
        option.put("label", "x".repeat(64))
        assertEquals(setOf("mode"), presentation(metadata, schema).headline?.inputIds)
        for (label in listOf("x".repeat(65), "x\ny", "x\u007fy", "x\u2029y")) {
            option.put("label", label)
            assertThrows(IllegalArgumentException::class.java) { presentation(metadata, schema) }
            assertNull(presentation(JSONObject(), schema).headline)
        }
    }

    private fun withUi(schema: String) = manifest.dropLast(1) + ",\"ui\":$schema}"

    private fun archive(schema: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, content) in listOf("plugin.json" to withUi(schema), "run.sh" to "exit 0")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
