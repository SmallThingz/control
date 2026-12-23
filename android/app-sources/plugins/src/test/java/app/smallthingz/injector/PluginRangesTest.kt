package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginRangesTest {
    @get:Rule val temp = TemporaryFolder()
    private fun schema() = JSONObject("""{
      "layout":"accordion",
      "inputs":[
        {"id":"resume","label":"Resume","type":"slider","min":0,"max":100,"default":40},
        {"id":"stop","label":"Stop","type":"slider","min":0,"max":100,"default":80}],
      "ranges":[{"id":"window","label":"Charge window","lower":"resume","upper":"stop","unit":"%","minGap":1}]
    }""")

    @Test fun rangeKeepsTwoScalarHookInputsAndDeclaresAccordion() {
        val ui = PluginInputs.parse(schema())
        assertEquals("accordion", ui.layout)
        assertEquals(listOf(PluginInputRange("window", "Charge window", "resume", "stop", "%", 1)), ui.ranges)
        assertEquals(mapOf("resume" to 40, "stop" to 80), ui.defaults())
        assertEquals("detail", PluginInputs.parse(JSONObject("{\"inputs\":[]}")).layout)
    }

    @Test fun rejectsAmbiguousOrIncompatibleRangeDeclarations() {
        val changes: List<(JSONObject) -> Unit> = listOf(
            { it.put("layout", "unknown") },
            { it.getJSONArray("ranges").getJSONObject(0).put("upper", "missing") },
            { it.getJSONArray("ranges").getJSONObject(0).put("upper", "resume") },
            { it.getJSONArray("ranges").put(it.getJSONArray("ranges").getJSONObject(0)) },
            { it.getJSONArray("inputs").getJSONObject(1).put("max", 90) },
            { it.getJSONArray("inputs").getJSONObject(1).put("step", 2) },
            { it.getJSONArray("ranges").getJSONObject(0).put("minGap", -1) },
            { it.getJSONArray("inputs").getJSONObject(0).put("default", 80) },
        )
        changes.forEach { change -> assertThrows(IllegalArgumentException::class.java) {
            PluginInputs.parse(schema().also(change))
        } }
    }

    @Test fun pairCommitsTogetherAndRejectedCrossingDoesNotChangeSavedBytes() {
        val store = PluginStore(temp.newFolder())
        val plugin = install(store)
        PluginInputs.save(store, plugin, mapOf("resume" to 20, "stop" to 40))
        val file = File(plugin.stateDirectory, ".injector-inputs.json")
        val before = file.readBytes()
        assertThrows(PluginInputValidationException::class.java) {
            PluginInputs.save(store, plugin, mapOf("resume" to 50))
        }
        assertArrayEquals(before, file.readBytes())
        assertEquals(mapOf("resume" to 50, "stop" to 80),
            PluginInputs.save(store, plugin, mapOf("resume" to 50, "stop" to 80)))
        assertEquals(50, PluginInputs.loadValues(plugin)["resume"])
        assertThrows(PluginInputValidationException::class.java) {
            PluginInputs.save(store, plugin, mapOf("stop" to 50))
        }
        assertEquals(80, PluginInputs.loadValues(plugin)["stop"])
    }

    @Test fun invalidSavedPairRequiresExplicitResetWithoutErasingItOnRead() {
        val store = PluginStore(temp.newFolder())
        val plugin = install(store)
        val file = File(plugin.stateDirectory, ".injector-inputs.json")
        val invalid = "{\"resume\":90,\"stop\":20}"
        file.writeText(invalid)
        assertThrows(PluginInputStateException::class.java) { PluginInputs.loadValues(plugin) }
        assertEquals(invalid, file.readText())
        assertEquals(mapOf("resume" to 40, "stop" to 80), PluginInputs.reset(store, plugin))
        assertFalse(file.exists())
    }

    private fun install(store: PluginStore): InstalledPlugin {
        val manifest = JSONObject("""{"id":"range-check","name":"Range check","version":"1",
          "description":"Fixture","backend":"app","runtime":"shell","hooks":{"run":"run.sh"}}""")
          .put("ui", schema()).toString()
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, content) in listOf("plugin.json" to manifest, "run.sh" to "exit 0")) {
                zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()); zip.closeEntry()
            }
        }
        return store.install(bytes.toByteArray().inputStream())
    }
}
