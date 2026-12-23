package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PluginSettingsRecoveryTest {
    private val manifest = PluginManifest.parse("""{
        "id":"recovery","name":"Recovery","version":"0.1.0","description":"Fixture",
        "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"},
        "ui":{"layout":"accordion","inputs":[{"id":"value","label":"Value","type":"text","default":""}]}
    }""")
    private val plugin = InstalledPlugin(manifest, File("installation-a"), File("saved-state"), false)
    private val healthy = PluginDetailState(manifest = manifest, installed = plugin, inputs = mapOf("value" to "saved"))

    @Test fun corruptSettingsOfferRecoveryWithoutRequiringAnEditor() {
        val corrupt = healthy.copy(inputs = null, corruptInputs = true, inputError = "Invalid saved settings")
        assertTrue(needsPluginSettingsRecovery(corrupt))
        assertNull(pluginSettingsRecoveryRejection(corrupt, plugin.installationId, false))
        assertNull(pluginSettingsRecoveryRejection(corrupt, plugin.installationId, true))
        // A retained editor must not hide recovery after a later read fails.
        assertTrue(needsPluginSettingsRecovery(corrupt.copy(inputs = healthy.inputs)))
    }

    @Test fun readFailureOffersRetryButNeverDestructiveReset() {
        val unreadable = healthy.copy(inputs = null, inputError = "Settings cannot be read")
        assertTrue(needsPluginSettingsRecovery(unreadable))
        assertNull(pluginSettingsRecoveryRejection(unreadable, plugin.installationId, false))
        assertNotNull(pluginSettingsRecoveryRejection(unreadable, plugin.installationId, true))
        assertFalse(needsPluginSettingsRecovery(healthy))
    }

    @Test fun staleConfirmationCannotResetSuccessorOrRecoveredSettings() {
        val corrupt = healthy.copy(inputs = null, corruptInputs = true)
        assertNotNull(pluginSettingsRecoveryRejection(corrupt.copy(installed = plugin.copy(directory = File("installation-b"))),
            plugin.installationId, true))
        assertNotNull(pluginSettingsRecoveryRejection(healthy, plugin.installationId, true))
        assertNotNull(pluginSettingsRecoveryRejection(corrupt.copy(removed = true), plugin.installationId, true))
    }

    @Test fun unknownReceiptAllowsOnlyReadRecoveryAndKeepsItsIdentity() {
        val unknown = PluginReceipt("unfinished", manifest.id, "configure", "unknown", "Inspect controller", 7)
        val corrupt = healthy.copy(inputs = null, corruptInputs = true, receipt = unknown)
        assertNull(pluginSettingsRecoveryRejection(corrupt, plugin.installationId, false))
        assertNotNull(pluginSettingsRecoveryRejection(corrupt, plugin.installationId, true))
        assertSame(unknown, corrupt.receipt)
    }

    @Test fun recoveryDoesNotCompeteWithPendingOrReplacingWork() {
        val corrupt = healthy.copy(inputs = null, corruptInputs = true)
        for (state in listOf(corrupt.copy(loading = "Saving…"), corrupt.copy(replacing = true),
                corrupt.copy(receipt = PluginReceipt("running", manifest.id, "configure", "running", "")),
                corrupt.copy(receipt = PluginReceipt("waiting", manifest.id, "configure", "waiting", "")))) {
            assertNotNull(pluginSettingsRecoveryRejection(state, plugin.installationId, false))
            assertNotNull(pluginSettingsRecoveryRejection(state, plugin.installationId, true))
        }
    }
}
