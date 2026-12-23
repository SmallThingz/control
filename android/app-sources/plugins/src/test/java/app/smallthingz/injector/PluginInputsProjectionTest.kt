package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginInputsProjectionTest {
    @Test fun orderedNativeFormContractRoundTripsThroughToolSchema() {
        val manifestUi = JSONObject("""
            {
              "layout":"accordion",
              "groups":[{"id":"targets","label":"Targets"}],
              "inputs":[
                {"id":"lower","label":"Start","type":"slider","group":"targets","min":0,"max":100,"step":5,"default":25},
                {"id":"upper","label":"Stop","type":"slider","group":"targets","min":0,"max":100,"step":5,"default":75},
                {"id":"duration","label":"Duration","type":"choice","choiceLayout":"grid","default":"15",
                 "options":[{"value":"15","label":"15 minutes"},{"value":"30","label":"30 minutes"}]}
              ],
              "ranges":[{"id":"targetRange","label":"Target range","lower":"lower","upper":"upper","unit":"%","minGap":10}]
            }
        """.trimIndent())
        val form = PluginInputs.parse(manifestUi)
        val schema = form.publicSchema()
        assertEquals("accordion", schema.getString("layout"))
        assertEquals("grid", schema.getJSONArray("inputs").getJSONObject(2).getString("choiceLayout"))
        assertEquals(10, schema.getJSONArray("ranges").getJSONObject(0).getInt("minGap"))
        val roundTrip = PluginInputs.parse(schema)
        assertEquals(form, roundTrip)
        assertThrows(PluginInputValidationException::class.java) {
            roundTrip.validateRanges(roundTrip.defaults() + mapOf("lower" to 75, "upper" to 75))
        }
        assertEquals(listOf("lower", "upper", "duration"), PluginInputs.parse(schema).inputs.map { it.id })
    }

    @Test fun capabilityHintsRoundTripWithoutChangingDefaults() {
        val form = PluginInputs.parse(JSONObject("""
            {
              "monitor":"cpu",
              "groups":[{"id":"policy","label":"CPU","cpuMembers":[0,1]}],
              "inputs":[{"id":"enabled","label":"Turbo","type":"toggle","group":"policy","default":false}]
            }
        """.trimIndent()))
        val schema = form.publicSchema()
        assertEquals("detail", schema.getString("layout"))
        assertEquals("cpu", schema.getString("monitor"))
        assertFalse(schema.has("ranges"))
        assertEquals(listOf(0, 1), schema.getJSONArray("groups").getJSONObject(0)
            .getJSONArray("cpuMembers").let { members -> (0 until members.length()).map(members::getInt) })
        assertEquals(form, PluginInputs.parse(schema))
        assertEquals(form.defaults(), PluginInputs.parse(schema).defaults())
    }
    @Test fun emptyAndFiniteNumberFormsPreserveTheirMeaning() {
        val empty = PluginInputs.parse(JSONObject())
        assertEquals(empty, PluginInputs.parse(empty.publicSchema()))
        assertFalse(empty.publicSchema().has("values"))
        val form = PluginInputs.parse(JSONObject("""{"inputs":[
            {"id":"scale","label":"Scale","type":"number","min":0.25,"max":2.75,"default":1.5},
            {"id":"note","label":"Note","type":"text","default":""},
            {"id":"enabled","label":"Enabled","type":"toggle","default":false}
        ]}"""))
        val decoded = PluginInputs.parse(form.publicSchema())
        assertEquals(form, decoded)
        assertThrows(PluginInputValidationException::class.java) { decoded.inputs.first().validate(3.0) }
        assertEquals(form.defaults(), decoded.defaults())
    }

    @Test fun dynamicInputsUseObservedChoicesWithoutCreatingSavedDefaults() {
        val temporaryRoot = java.nio.file.Files.createDirectories(java.nio.file.Path.of(".tmp"))
        val directory = java.nio.file.Files.createTempDirectory(temporaryRoot, "cpu-public-inputs-").toFile()
        val oldClock = CpuPolicyProjection.elapsedMillis
        var now = 100L
        CpuPolicyProjection.elapsedMillis = { now }
        val manifest = PluginManifest.parse("""{"id":"cpu-read","name":"CPU","version":"1","description":"CPU",
            "backend":"root","runtime":"binary","hooks":{"enable":"worker"},
            "ui":{"monitor":"cpu","cpuPolicies":true}}""")
        val plugin = InstalledPlugin(manifest, java.io.File(directory, java.util.UUID.randomUUID().toString()), directory, false)
        val reader = CpuPolicyProjection.openReader(plugin)
        try {
            val unavailable = plugin.publicInputs()
            assertEquals("unavailable", unavailable.getString("schema_status"))
            assertTrue(unavailable.getJSONObject("schema").getBoolean("cpuPolicies"))
            assertEquals(0, unavailable.getJSONObject("schema").getJSONArray("inputs").length())
            val observed = CpuPolicyProjection.project(requireNotNull(manifest.ui), listOf(
                "P|policy12|12 13|920000|performance schedutil|500000 920000|500000|1000000|1|1|performance"))
            reader.publish(observed)
            val ready = plugin.publicInputs()
            assertEquals("ready", ready.getString("schema_status"))
            val inputs = ready.getJSONObject("schema").getJSONArray("inputs")
            assertEquals(listOf("policy12_governor", "policy12_max_khz"),
                (0 until inputs.length()).map { inputs.getJSONObject(it).getString("id") })
            assertEquals(0, ready.getJSONObject("values").length())
            assertEquals("unavailable", plugin.copy(directory = java.io.File(directory, "new-gen"))
                .publicInputs().getString("schema_status"))
            now += 10_000L
            assertEquals("unavailable", plugin.publicInputs().getString("schema_status"))
            assertTrue(directory.listFiles().isNullOrEmpty())
        } finally {
            reader.invalidate()
            reader.close()
            CpuPolicyProjection.elapsedMillis = oldClock
            directory.deleteRecursively()
        }
    }

}
