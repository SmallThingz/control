package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PluginDetailInstallationTest {
    private val manifest = PluginManifest.parse("""{
        "id":"selection","name":"Selection","version":"0.1.0","description":"Fixture",
        "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"}
    }""")
    private val plugin = InstalledPlugin(manifest, File("installation-a"), File("state"), false)
    private val unknown = PluginReceipt("unfinished", manifest.id, "configure", "unknown", "Unconfirmed", 7)
    private val selected = PluginDetailState(manifest = manifest, installed = plugin, inputs = mapOf("value" to "old"),
        receipt = unknown, error = true, restoreAvailable = true)

    @Test fun successorRetiresControlsWithoutAdoptingItOrDiscardingUnknownReceipt() {
        val retired = detailInstallationObservation(selected, manifest.id, "installation-b")
        assertTrue(retired.removed)
        assertNull(retired.installed)
        assertNull(retired.inputs)
        assertFalse(retired.restoreAvailable)
        assertSame(unknown, retired.receipt)
        assertTrue(retired.error)
        assertSame(retired, detailInstallationObservation(retired, manifest.id, plugin.installationId))
    }

    @Test fun removalOnResumeRetiresTheSelectionAndPendingToggleIntent() {
        val retired = detailInstallationObservation(selected.copy(loading = "Enabling…", loadingEnabled = true),
            manifest.id, null)
        assertTrue(retired.removed)
        assertNull(retired.loading)
        assertNull(retired.requestedEnabled)
        assertNull(retired.installed)
    }

    @Test fun sameInstallationAndUnrelatedPluginEventsRetainDraftOwner() {
        assertSame(selected, detailInstallationObservation(selected, manifest.id, plugin.installationId))
        assertSame(selected, detailInstallationObservation(selected, "other-plugin", "installation-b"))
        val unopened = PluginDetailState()
        assertSame(unopened, detailInstallationObservation(unopened, manifest.id, null))
    }

    @Test fun ownReplacementWaitsForAdoptionThenChecksIdentityWithoutReplayingIt() {
        val replacing = selected.copy(replacing = true, loading = "Replacing…")
        assertSame(replacing, detailInstallationObservation(replacing, manifest.id, "installation-b"))
        val successor = plugin.copy(directory = File("installation-b"))
        val adopted = selected.copy(installed = successor)
        assertSame(adopted, detailInstallationObservation(adopted, manifest.id, successor.installationId))
        // A failed publication leaving the old UI must still retire when B is actually active.
        assertTrue(detailInstallationObservation(selected, manifest.id, successor.installationId).removed)
    }
}
