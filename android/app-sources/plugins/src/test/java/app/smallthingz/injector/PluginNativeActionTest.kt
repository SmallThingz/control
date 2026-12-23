package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginNativeActionTest {
    private fun source() = JSONObject("""{"id":"caffeine","name":"Caffeine","version":"0.1","description":"Awake session","backend":"app","runtime":"native","hooks":{"enable":"acquire.json","disable":"release.json"},"ui":{"inputs":[{"id":"duration","label":"Duration","type":"choice","default":"1800","options":[{"value":"1800","label":"30 min"},{"value":"indefinite","label":"Indefinite"}]}]}}""")
    private val acquire = """{"action":"keep-screen-on","operation":"acquire","durationInput":"duration"}"""
    private val release = """{"action":"keep-screen-on","operation":"release"}"""

    @Test fun acceptsDeclaredAcquireAndRelease() {
        val manifest = PluginManifest.parse(source().toString())
        assertEquals("duration", PluginNativeAction.parse(acquire, manifest, "enable").durationInput)
        assertNull(PluginNativeAction.parse(release, manifest, "disable").durationInput)
    }

    @Test fun acceptsFiveHourScreenAwakeChoice() {
        val manifest = PluginManifest.parse(source().toString().replace("1800", "18000"))
        assertEquals("duration", PluginNativeAction.parse(acquire, manifest, "enable").durationInput)
    }

    @Test fun readsOnlyDeclaredScreenOffBehaviorAndDefaultsLegacyHooksToTurnOff() {
        val json = source()
        val inputs = json.getJSONObject("ui").getJSONArray("inputs")
        inputs.put(JSONObject("""{"id":"screen_off_behavior","label":"Screen off","type":"choice","default":"turn_off","options":[{"value":"turn_off","label":"Turn off"},{"value":"pause","label":"Pause"},{"value":"restart","label":"Restart"}]}"""))
        val manifest = PluginManifest.parse(json.toString())
        val legacy = PluginNativeAction.parse(acquire, manifest, "enable")
        assertEquals("turn_off", legacy.screenOffBehavior(mapOf("screen_off_behavior" to "restart")))
        val raw = JSONObject(acquire).put("screenOffBehaviorInput", "screen_off_behavior").toString()
        val action = PluginNativeAction.parse(raw, manifest, "enable")
        for (choice in listOf("turn_off", "pause", "restart"))
            assertEquals(choice, action.screenOffBehavior(mapOf("duration" to "1800", "screen_off_behavior" to choice)))
        assertThrows(IllegalArgumentException::class.java) {
            PluginNativeAction.parse(raw, PluginManifest.parse(json.toString().replace("restart", "unsupported")), "enable")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginNativeAction.parse(JSONObject(release).put("screenOffBehaviorInput", "screen_off_behavior").toString(),
                manifest, "disable")
        }
    }

    @Test fun rejectsMismatchedHookAndUnknownAction() {
        val manifest = PluginManifest.parse(source().toString())
        for ((raw, event) in listOf(acquire to "disable", release to "enable",
            acquire.replace("keep-screen-on", "unknown") to "enable",
            acquire.replace("\"durationInput\":\"duration\"", "\"durationInput\":\"absent\"") to "enable")) {
            assertThrows(IllegalArgumentException::class.java) { PluginNativeAction.parse(raw, manifest, event) }
        }
    }

    @Test fun rejectsUnsupportedDurationsAndExtraOptions() {
        val manifest = PluginManifest.parse(source().toString().replace("1800", "1"))
        assertThrows(IllegalArgumentException::class.java) { PluginNativeAction.parse(acquire, manifest, "enable") }
        assertThrows(IllegalArgumentException::class.java) {
            PluginNativeAction.parse(release.dropLast(1) + ",\"arbitrary\":true}", PluginManifest.parse(source().toString()), "disable")
        }
    }

    @Test fun rejectsAutomaticOrPrivilegedNativeSessions() {
        val variants = listOf(source().put("backend", "root"),
            source().put("triggers", JSONObject().put("boot", true)),
            source().put("triggers", JSONObject().put("intervalMinutes", 15)),
            source().put("triggers", JSONObject().put("waitForRoot", true)),
            source().put("hooks", JSONObject().put("enable", "acquire.json")))
        variants.forEach { json ->
            assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(json.toString()) }
        }
    }
}
