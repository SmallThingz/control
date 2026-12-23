package app.smallthingz.injector

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginPresentationUpdateTest {
    @get:Rule val temp = TemporaryFolder()
    private val state by lazy { temp.newFolder() }
    private val raw = """{"id":"fixture","name":"Before","version":"1","description":"Before","backend":"app","runtime":"shell",
        "hooks":{"enable":"hook","disable":"hook"},"ui":{"inputs":[{"id":"apps","label":"Old","type":"text","default":""}]}}"""
    private val updated = raw.replace("Before", "After").replace("Old", "Apps").replace("\"text\"", "\"activities\"")
    private fun plugin(json: String): InstalledPlugin {
        val folder = temp.newFolder()
        File(folder, "plugin.json").writeText(json)
        File(folder, "hook").writeText("exit 0")
        File(folder, "asset").writeBytes(byteArrayOf(42, 0, -1))
        return InstalledPlugin(PluginManifest.parse(json), folder, state, true)
    }

    @Test fun acceptsPresentationAndPreservesExactActivitySetting() {
        val settings = File(state, ".injector-inputs.json")
        val saved = """{"apps":"example.app/.MainActivity","old":"keep"}"""
        settings.writeText(saved)
        requirePresentationOnlyUpdate(plugin(raw), plugin(updated))
        assertEquals(saved, settings.readText())
    }

    @Test fun acceptsOnlyManualToggleAdditionOrIconChange() {
        fun tile(icon: String) = JSONObject(updated).put("quickSettings",
            JSONObject().put("icon", icon).put("behavior", "toggle")).toString()
        requirePresentationOnlyUpdate(plugin(raw), plugin(tile("windows")))
        requirePresentationOnlyUpdate(plugin(tile("windows")), plugin(tile("plugin")))
        for (bad in listOf(tile("windows").replace("toggle", "cycle"),
            tile("windows").replace("\"behavior\"", "\"future\":true,\"behavior\""),
            tile("windows").replace("\"disable\":\"hook\"", "\"disable\":\"asset\""))) {
            assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(plugin(raw), plugin(bad)) }
        }
        fun automatic(value: String) = JSONObject(value).put("triggers", JSONObject().put("boot", true)).toString()
        assertThrows(IllegalArgumentException::class.java) {
            requirePresentationOnlyUpdate(plugin(automatic(raw)), plugin(automatic(tile("windows"))))
        }
        assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(plugin(tile("windows")), plugin(raw)) }
    }

    @Test fun rejectsInvalidActivityEvenWhenNewSchemaWouldFallBack() {
        File(state, ".injector-inputs.json").writeText("""{"apps":"free form"}""")
        assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(plugin(raw), plugin(updated)) }
    }

    @Test fun rejectsPayloadChangesIncludingSameSizeAndNonHookFiles() {
        val before = plugin(raw)
        for (mutate in listOf<(File) -> Unit>(
            { File(it, "asset").writeBytes(byteArrayOf(42, 1, -1)) },
            { File(it, "asset").delete() }, { File(it, "extra").writeText("") },
            { File(it, "hook").writeText("exit 1") }
        )) {
            val next = plugin(updated)
            mutate(next.directory)
            assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(before, next) }
        }
    }

    @Test fun rejectsNewUnknownFieldsCapabilitiesAndInputs() {
        val before = plugin(raw)
        val mutations = listOf(updated.replace("\"version\"", "\"futureExecution\":true,\"version\""),
            updated.replace("\"ui\"", "\"triggers\":{\"boot\":true},\"ui\""),
            updated.replace("\"app\"", "\"root\""), updated.replace("\"enable\":\"hook\"", "\"enable\":\"asset\""),
            updated.replace("\"apps\"", "\"other\""), updated.replace("\"default\"", "\"future\":true,\"default\""))
        for (json in mutations) {
            assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(before, plugin(json)) }
        }
    }

    @Test fun rejectsEvenIdenticalBinaryNativeAndSessionContracts() {
        val session = JSONObject(raw).put("backend", "root")
            .put("session", JSONObject().put("protocol", "stdin-lease-v1").put("hook", "hook")).toString()
        for (json in listOf(raw.replace("shell", "binary"), raw.replace("shell", "native"), session)) {
            assertThrows(IllegalArgumentException::class.java) { requirePresentationOnlyUpdate(plugin(json), plugin(json)) }
        }
    }
}
