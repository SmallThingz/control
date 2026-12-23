package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PluginDetailToggleStateTest {
    private fun receipt(event: String, status: String) = PluginReceipt("request", "plugin", event, status, "", 1)

    @Test fun failedEnableDoesNotOverrideAppliedStateDuringUnrelatedLoading() {
        for (loading in listOf("Loading plugin…", "Saving…", "Replacing…")) {
            val state = PluginDetailState(receipt = receipt("enable", "fail"), loading = loading)
            assertTrue("Regression requires an unrelated busy state", state.busy)
            assertNull("$loading must not display old Enable intent", state.requestedEnabled)
        }
    }

    @Test fun pendingEnableAndDisableExposeIntentWhileRunningOrWaiting() {
        for (status in listOf("running", "waiting")) {
            for (loading in listOf(null, "Enabling…", "Disabling…", "Loading plugin…")) {
                assertEquals("enable/$status/$loading", true,
                    PluginDetailState(receipt = receipt("enable", status), loading = loading).requestedEnabled)
                assertEquals("disable/$status/$loading", false,
                    PluginDetailState(receipt = receipt("disable", status), loading = loading).requestedEnabled)
            }
        }
    }

    @Test fun terminalReceiptsNeverOverrideAppliedEnablement() {
        for (status in listOf("success", "fail", "unknown", "cancelled")) {
            for (event in listOf("enable", "disable")) {
                for (loading in listOf(null, "Saving…", "Replacing…")) {
                    assertNull("$event/$status/$loading",
                        PluginDetailState(receipt = receipt(event, status), loading = loading).requestedEnabled)
                }
            }
        }
    }

    @Test fun applicationRefreshRequiresTheEnabledMiuiPackageChangeHook() {
        val state = applicationRefreshState()
        val plugin = requireNotNull(state.installed)
        assertTrue(state.showsApplicationRefresh)
        assertTrue(state.canRefreshApplications(hasUnsettledInputs = false))
        val manifest = plugin.manifest
        val ineligiblePlugins = listOf(
            null,
            plugin.copy(enabled = false),
            plugin.copy(refreshSuppressed = true),
            plugin.copy(manifest = manifest.copy(id = "another-plugin")),
            plugin.copy(manifest = manifest.copy(triggers = manifest.triggers.copy(packageChanges = false))),
            plugin.copy(manifest = manifest.copy(hooks = manifest.hooks.copy(run = null))),
        )
        for (ineligible in ineligiblePlugins) {
            val hidden = state.copy(installed = ineligible)
            assertFalse(hidden.showsApplicationRefresh)
            assertFalse(hidden.canRefreshApplications(hasUnsettledInputs = false))
        }
    }

    @Test fun applicationRefreshWaitsForActionAndSettingsStateToSettle() {
        val state = applicationRefreshState()
        val blocked = listOf(
            state.copy(loading = "Saving…"),
            state.copy(receipt = receipt("run", "running")),
            state.copy(receipt = receipt("run", "waiting")),
            state.copy(receipt = receipt("configure", "unknown")),
            state.copy(replacing = true),
            state.copy(staleUpdateOffer = true),
            state.copy(corruptInputs = true),
            state.copy(inputError = "Could not read settings"),
        )
        blocked.forEach { assertFalse(it.toString(), it.canRefreshApplications(hasUnsettledInputs = false)) }
        assertFalse(state.canRefreshApplications(hasUnsettledInputs = true))
        assertTrue(state.copy(receipt = receipt("run", "fail")).canRefreshApplications(hasUnsettledInputs = false))
    }

    private fun applicationRefreshState(): PluginDetailState {
        val manifest = PluginManifest.parse("""{
            "id":"miui-activity-retention","name":"Refresh","version":"0.1.0","description":"Fixture",
            "backend":"root","runtime":"shell","hooks":{"enable":"hook","disable":"hook","run":"hook"},
            "triggers":{"intervalMinutes":15,"packageChanges":true}
        }""")
        return PluginDetailState(manifest = manifest,
            installed = InstalledPlugin(manifest, File("installation"), File("state"), enabled = true))
    }

    @Test fun MissingReceiptAndOtherPendingEventsHaveNoEnableIntent() {
        assertNull(PluginDetailState(loading = "Loading plugin…").requestedEnabled)
        for (status in listOf("running", "waiting")) {
            for (event in listOf("run", "boot", "interval")) {
                assertNull(PluginDetailState(receipt = receipt(event, status)).requestedEnabled)
            }
        }
    }
}
