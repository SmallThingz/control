package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginRefreshOptOutTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun install(store: PluginStore): InstalledPlugin {
        val raw = """{"id":"refresh","name":"Refresh","version":"1","description":"Fixture",
            "backend":"app","runtime":"shell","triggers":{"boot":true,"intervalMinutes":15},
            "hooks":{"enable":"hook","disable":"hook","run":"hook"}}"""
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            for ((name, content) in mapOf("plugin.json" to raw, "hook" to "exit 0")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        store.install(archive.toByteArray().inputStream())
        store.setEnabled("refresh", true)
        return requireNotNull(store.get("refresh"))
    }

    @Test fun interruptionAfterRestoreDoesNotAdmitBootOrAlreadyQueuedInterval() {
        val root = temporary.newFolder()
        val store = PluginStore(root)
        val plugin = install(store)
        val generation = plugin.installationId
        assertEquals(listOf(plugin), store.bootCandidates())
        assertTrue(store.allowsRefresh(plugin, generation))
        val fixtureState = File(plugin.stateDirectory, "fixture-state")
        fixtureState.writeText("applied")
        store.claimRun("refresh").use {
            store.suppressRefresh(plugin)
            fixtureState.writeText("restored")
            // Process ends before setEnabled(false) or the terminal Disable receipt.
        }

        val restarted = PluginStore(root)
        val reopened = requireNotNull(restarted.get("refresh"))
        assertEquals("restored", fixtureState.readText())
        assertTrue(reopened.enabled)
        val unknown = PluginReceipt("stop", "refresh", "disable", "unknown", "Restore outcome unknown", 7)
        val state = PluginDetailState(installed = reopened, receipt = unknown, error = true)
        assertFalse(state.switchChecked())
        assertFalse(PluginDetailState().switchChecked(reopened)) // first Home render before model load
        assertTrue(state.canToggle(state.switchChecked()))
        assertTrue(state.canRequestEnable)
        assertTrue(state.installed!!.enabled)
        assertSame(unknown, state.receipt)
        assertTrue(state.error)
        assertTrue(state.copy(receipt = unknown.copy(event = "enable", status = "waiting")).switchChecked())
        assertFalse(state.copy(installed = reopened.copy(refreshSuppressed = false)).canRequestEnable)
        assertTrue(restarted.bootCandidates().isEmpty())
        assertFalse(restarted.allowsRefresh(reopened, generation))
        assertFalse(store.allowsRefresh(plugin, generation)) // queued worker's earlier snapshot

        restarted.claimRun("refresh").use {
            restarted.setEnabled("refresh", true)
            restarted.resumeRefresh(reopened)
        }
        assertEquals(listOf(reopened.copy(refreshSuppressed = false)), restarted.bootCandidates())
        assertTrue(restarted.allowsRefresh(reopened, generation))
        assertFalse(restarted.allowsRefresh(reopened, "old-generation"))
    }

    @Test fun restoreMenuInvokesExplicitDisableOnceEvenThoughBothToggleStatesAreOff() {
        val installed = install(PluginStore(temporary.newFolder()))
        for (plugin in listOf(installed.copy(refreshSuppressed = true), installed.copy(enabled = false))) {
            val receipt = PluginReceipt("failed", "refresh", "enable", "unknown", "", 7)
            var state = PluginDetailState(installed = plugin, receipt = receipt, restoreAvailable = true)
            var calls = 0
            fun menu() = restoreMenuAction(plugin.installationId, { state }) { captured, revision ->
                assertEquals(plugin.installationId, captured.installationId)
                assertEquals(7L, revision)
                calls++
            }
            assertFalse(state.switchChecked())
            val click = requireNotNull(menu())
            assertEquals(0, calls)
            click()
            click()
            assertEquals(1, calls)
            val original = state
            for (changed in listOf(original.copy(receipt = receipt.copy(revision = 8)),
                    original.copy(loading = "Saving…"), original.copy(receipt = receipt.copy(status = "waiting")),
                    original.copy(installed = plugin.copy(directory = File("replacement"))),
                    original.copy(restoreAvailable = false))) {
                state = original
                val stale = requireNotNull(menu())
                state = changed
                stale()
                assertEquals(1, calls)
            }
            assertNull(menu())
        }
    }

    @Test fun busyDisableCannotSuppressAndClearingEnabledAloneCannotRearm() {
        val store = PluginStore(temporary.newFolder())
        val p = install(store)
        store.claimRun("refresh").use {
            assertThrows(PluginBusy::class.java) {
                store.claimRun("refresh").use { store.suppressRefresh(p) }
            }
        }
        assertTrue(store.allowsRefresh(p, p.installationId))
        store.suppressRefresh(p)
        store.setEnabled("refresh", false)
        assertTrue(store.refreshSuppressed(requireNotNull(store.get("refresh"))))
    }
}
