package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginSessionManifestTest {
    @get:Rule val folder = TemporaryFolder()
    private fun source() = JSONObject("""{"id":"charge-test","name":"Charge test","version":"0.1","description":"Owned charge window","backend":"root","runtime":"shell","hooks":{"enable":"hook.sh","disable":"hook.sh","run":"hook.sh"},"session":{"protocol":"stdin-lease-v1","hook":"monitor.sh"}}""")

    @Test fun declaresOnlyExplicitRootSession() {
        val parsed = PluginManifest.parse(source().toString())
        assertEquals(PluginSessionSpec("stdin-lease-v1", "monitor.sh"), parsed.session)
        assertFalse(parsed.triggers.boot)
        assertNull(parsed.triggers.intervalMinutes)
        assertFalse(parsed.triggers.waitForRoot)
        assertNull(PluginManifest.parse(source().apply { remove("session") }.toString()).session)
    }

    @Test fun acceptsBinaryRootSessionWithDirectMonitorAndRestoreHooks() {
        val manifest = source().put("runtime", "binary")
            .put("hooks", JSONObject().put("enable", "worker").put("disable", "worker"))
            .put("session", JSONObject().put("protocol", "stdin-lease-v1").put("hook", "worker"))
        val parsed = PluginManifest.parse(manifest.toString())
        assertEquals("root", parsed.backend)
        assertEquals("binary", parsed.runtime)
        assertEquals(PluginSessionSpec("stdin-lease-v1", "worker"), parsed.session)
        assertEquals("worker", parsed.hooks.disable)
        for (backend in listOf("app", "shizuku")) {
            assertThrows(IllegalArgumentException::class.java) {
                PluginManifest.parse(manifest.put("backend", backend).toString())
            }
        }
    }

    @Test fun rejectsUnsupportedLifecycleAndBackend() {
        val bad = listOf(
            source().put("backend", "app"), source().put("backend", "shizuku"),
            source().put("runtime", "native"),
            source().put("triggers", JSONObject().put("boot", true)),
            source().put("triggers", JSONObject().put("intervalMinutes", 15)),
            source().put("triggers", JSONObject().put("waitForRoot", true)),
            source().apply { getJSONObject("hooks").remove("disable") },
        )
        bad.forEach { assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(it.toString()) } }
    }

    @Test fun rejectsMalformedProtocolAndHook() {
        val descriptors = listOf<Any>(true, "monitor.sh", JSONObject(),
            JSONObject().put("protocol", "unknown").put("hook", "monitor.sh"),
            JSONObject().put("protocol", "stdin-lease-v1").put("hook", "../monitor.sh"),
            JSONObject().put("protocol", "stdin-lease-v1").put("hook", "/monitor.sh"),
            JSONObject().put("protocol", "stdin-lease-v1").put("hook", "monitor.sh").put("restart", true))
        descriptors.forEach { assertThrows(IllegalArgumentException::class.java) {
            PluginManifest.parse(source().put("session", it).toString())
        } }
    }

    @Test fun cancellationTargetsOnlyStartedSessionEnable() {
        val manifest = PluginManifest.parse(source().toString())
        val receipt = PluginReceipt("test", manifest.id, "enable", "running", "Submitted", 1)
        val state = PluginDetailState(manifest = manifest, receipt = receipt)
        assertTrue(state.canCancelSessionStart)
        assertFalse(state.copy(manifest = manifest.copy(session = null)).canCancelSessionStart)
        assertFalse(state.copy(loading = "Saving…").canCancelSessionStart)
        assertFalse(state.copy(receipt = receipt.copy(event = "disable")).canCancelSessionStart)
        assertFalse(state.copy(receipt = receipt.copy(status = "unknown")).canCancelSessionStart)
    }

    @Test fun restartFallbackIsExplicitAndRequiresSupervisedStartAndRestore() {
        assertNull(PluginManifest.parse(source().toString()).settings)
        val declared = source().put("settings", JSONObject().put("fallback", "restart-session"))
        assertEquals(PluginSettingsSpec("restart-session"), PluginManifest.parse(declared.toString()).settings)
        for (invalid in listOf(
            JSONObject(declared.toString()).apply { remove("session") },
            JSONObject(declared.toString()).apply { getJSONObject("hooks").remove("enable") },
            JSONObject(declared.toString()).apply { getJSONObject("hooks").remove("disable") },
            source().put("settings", JSONObject().put("fallback", "restart")),
            source().put("settings", JSONObject().put("fallback", "restart-session").put("retryUnknown", true)),
            source().put("settings", JSONObject()),
        )) assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(invalid.toString()) }
    }

    @Test fun nativeSettingsKeepTheirInternalServiceContract() {
        val native = source().apply {
            remove("session")
            put("runtime", "native"); put("backend", "app")
        }
        assertNull(PluginManifest.parse(native.toString()).also { it.validateSettingsContract() }.settings)
        assertThrows(IllegalArgumentException::class.java) {
            PluginManifest.parse(native.put("settings", JSONObject().put("fallback", "restart-session")).toString())
        }
    }

    @Test fun missingSettingsContractIsRejectedBeforePublicationButLegacyStillLoads() {
        val manifest = source().put("ui", JSONObject("""{"inputs":[
            {"id":"enabled","label":"Option","type":"toggle","default":true}]}"""))
        fun archive(json: JSONObject): ByteArray = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                for ((name, text) in listOf("plugin.json" to json.toString(), "hook.sh" to "exit 0", "monitor.sh" to "exit 0")) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
                }
            }
        }.toByteArray()
        val store = PluginStore(folder.newFolder())
        // Old installed descriptors remain parseable, but a new candidate cannot publish silently.
        assertNull(PluginManifest.parse(manifest.toString()).hooks.configure)
        assertThrows(IllegalArgumentException::class.java) { store.install(archive(manifest).inputStream()) }
        assertTrue(store.list().isEmpty())
        val declared = JSONObject(manifest.toString()).put("settings", JSONObject().put("fallback", "restart-session"))
        val installed = store.install(archive(declared).inputStream())
        assertThrows(IllegalArgumentException::class.java) { store.install(archive(manifest).inputStream(), replace = true) }
        assertEquals(installed.installationId, store.get(installed.manifest.id)?.installationId)

        val oldDescriptor = File(installed.directory, "plugin.json")
        check(oldDescriptor.setWritable(true))
        oldDescriptor.writeText(manifest.toString())
        store.setEnabled(installed.manifest.id, true)
        val legacy = requireNotNull(store.get(installed.manifest.id))
        assertTrue(legacy.enabled)
        assertNull(legacy.manifest.settings)
        assertNull(legacy.manifest.hooks.configure)
    }

    @Test fun runOnlyOfflineEditsRemainValidButEnableRequiresASettingsHandler() {
        val raw = """{"id":"run-only","name":"Run","version":"0.1.0","description":"Fixture",
            "backend":"app","runtime":"shell","hooks":{"run":"run.sh"},
            "ui":{"inputs":[{"id":"note","label":"Note","type":"text","default":""}]}}"""
        val manifest = PluginManifest.parse(raw)
        manifest.validateSettingsContract()
        assertThrows(IllegalArgumentException::class.java) { manifest.validateSettingsContract(enabling = true) }
        val withHandler = manifest.copy(hooks = manifest.hooks.copy(configure = "configure.sh"))
        withHandler.validateSettingsContract(enabling = true)
    }

    @Test fun supervisedRunOnlyAlsoRequiresSettingsContractForEnable() {
        val raw = source().apply {
            getJSONObject("hooks").remove("enable")
            put("ui", JSONObject("""{"inputs":[{"id":"option","label":"Option","type":"toggle","default":true}]}"""))
        }
        val manifest = PluginManifest.parse(raw.toString())
        assertNotNull(manifest.session)
        manifest.validateSettingsContract()
        assertThrows(IllegalArgumentException::class.java) { manifest.validateSettingsContract(enabling = true) }
        manifest.copy(hooks = manifest.hooks.copy(configure = manifest.session!!.hook))
            .validateSettingsContract(enabling = true)
    }
}
