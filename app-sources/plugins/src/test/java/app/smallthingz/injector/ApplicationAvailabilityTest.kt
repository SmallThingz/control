package app.smallthingz.injector

import java.io.File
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
