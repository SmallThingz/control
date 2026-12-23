package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PluginTilesTest {
    private val binding = PluginTileBinding("custom", "lineage")
    private val reserved = PluginTileReservation(binding, "token", TileReservationPhase.CONFIRMED)
    private val state = PluginRuntimeState("custom", "generation", false, null)
    private val request = PluginTileRequest(binding, "token", "generation")

    private fun manifest() = PluginManifest.parse("""
        {"id":"custom","name":"Custom plugin","version":"1","description":"Test",
         "backend":"app","runtime":"shell","hooks":{"run":"run.sh"},
         "ui":{"presentation":{"icon":"sensors"}}}
    """.trimIndent())

    @Test fun pluginsWithoutTileMetadataGetOnlyTheOrdinaryToggle() {
        val plugin = manifest()
        for (backend in listOf("app", "root", "shizuku")) {
            val withoutMetadata = plugin.copy(backend = backend)
            val tile = withoutMetadata.resolvedTileSpec()
            assertNull(withoutMetadata.quickSettings)
            assertEquals(withoutMetadata.resolvedTileIcon(), tile.icon)
            assertEquals(PluginTileAction("enable"), tile.action(false, null, null, 100, null))
            assertEquals(PluginTileAction("disable"), tile.action(true, null, null, 101, null))
            assertNull(tile.durationInput)
            assertTrue(tile.durations.isEmpty())
            val taps = ArrayDeque<Long>()
            tile.enqueuePendingTap(taps, 200)
            assertTrue(taps.isEmpty())
        }
        assertEquals("Custom plugin", plugin.tileLabel())
        assertEquals(PluginIconSpec.Builtin.SENSORS, plugin.resolvedTileSpec().icon)
    }

    @Test fun fallbackDoesNotChangeManifestHooksInputsOrDeferredRootPolicy() {
        val json = JSONObject("""
            {"id":"custom","name":"Custom","version":"1","description":"Test",
             "backend":"root","runtime":"shell","hooks":{"enable":"on.sh","disable":"off.sh"},
             "triggers":{"waitForRoot":true}}
        """.trimIndent())
        val plugin = PluginManifest.parse(json.toString())
        val before = plugin.copy()
        assertEquals(PluginTileAction("enable"), plugin.resolvedTileSpec().action(false, null, null, 0, null))
        assertEquals(before, plugin)
        assertTrue(plugin.triggers.waitForRoot)
        assertNull(plugin.quickSettings)
        assertNull(plugin.ui)
    }

    @Test fun runOnlyNativeAndForegroundSessionManifestsAlsoResolveOrdinaryToggles() {
        val native = PluginManifest.parse("""
            {"id":"custom","name":"Native","version":"1","description":"Test",
             "backend":"app","runtime":"native","hooks":{"run":"acquire.json","disable":"release.json"}}
        """.trimIndent())
        val session = PluginManifest.parse("""
            {"id":"custom","name":"Session","version":"1","description":"Test",
             "backend":"root","runtime":"shell","hooks":{"enable":"start.sh","disable":"restore.sh"},
             "session":{"protocol":"stdin-lease-v1","hook":"session.sh"}}
        """.trimIndent())
        for (plugin in listOf(native, session)) {
            assertNull(plugin.quickSettings)
            assertEquals(PluginTileAction("enable"), plugin.resolvedTileSpec().action(false, null, null, 0, null))
            assertEquals(PluginTileAction("disable"), plugin.resolvedTileSpec().action(true, null, null, 1, null))
        }
        // Resolving the tile must not invent a Run fallback for a missing Enable hook.
        assertNull(native.hooks.enable)
    }

    @Test fun existingValidatedCycleAndExplicitIconRemainAuthoritative() {
        val icon = PluginIconSpec.LocalPng("art/tile.png")
        val declared = PluginTileSpec(icon, "duration", listOf("300", "900", "indefinite"))
        val plugin = manifest().copy(quickSettings = declared)
        assertSame(declared, plugin.resolvedTileSpec())
        assertEquals(icon, plugin.resolvedTileIcon())
        assertEquals(PluginTileAction("enable", "300", 0),
            plugin.resolvedTileSpec().action(false, null, null, 0, null))
    }

    @Test fun addTileAvailabilityReflectsTheSystemConfirmationApi() {
        assertFalse(canRequestPluginTile(28))
        assertFalse(canRequestPluginTile(32))
        assertTrue(canRequestPluginTile(33))
        assertTrue(canRequestPluginTile(36))
    }

    @Test fun legacyNamesHaveTheSameBoundedSingleLineLabelInPromptAndTile() {
        val plugin = manifest()
        assertEquals("Custom plugin", plugin.tileLabel())
        assertEquals("Customplugin", plugin.copy(name = "  Custom\nplugin\u0000  ").tileLabel())
        assertEquals(120, plugin.copy(name = "x".repeat(150)).tileLabel().length)
        assertEquals("x".repeat(119), plugin.copy(name = "x".repeat(119) + "\uD83D\uDE00").tileLabel())
        assertEquals(plugin.id, plugin.copy(name = "\n\u0000").tileLabel())
    }

    @Test fun tileShowsAppliedStateDuringRunningAndFailedRequests() {
        fun display(snapshot: PluginRuntimeState) = pluginTileState(reserved, "generation", snapshot, true, false)
        assertEquals(PluginTileState.INACTIVE, display(state))
        assertEquals(PluginTileState.ACTIVE, display(state.copy(enabled = true)))
        for (status in listOf("running", "fail", "cancelled")) {
            assertEquals(PluginTileState.INACTIVE, display(state.copy(
                receipt = PluginReceipt("enable", "custom", "enable", status, "Test"))))
            assertEquals(PluginTileState.ACTIVE, display(state.copy(enabled = true,
                receipt = PluginReceipt("disable", "custom", "disable", status, "Test"))))
        }
    }

    @Test fun unconfirmedRemovedUnapprovedWaitingAndStaleGenerationsAreUnavailable() {
        fun display(slot: PluginTileReservation? = reserved, generation: String? = "generation",
                    snapshot: PluginRuntimeState? = state, approved: Boolean = true, unknown: Boolean = false) =
            pluginTileState(slot, generation, snapshot, approved, unknown)
        assertEquals(PluginTileState.UNAVAILABLE, display(slot = null))
        assertEquals(PluginTileState.UNAVAILABLE, display(slot = reserved.copy(phase = TileReservationPhase.PENDING)))
        assertEquals(PluginTileState.UNAVAILABLE, display(slot = reserved.copy(phase = TileReservationPhase.BLOCKED)))
        assertEquals(PluginTileState.UNAVAILABLE, display(generation = null))
        assertEquals(PluginTileState.UNAVAILABLE, display(snapshot = null))
        assertEquals(PluginTileState.UNAVAILABLE, display(generation = "replacement"))
        assertEquals(PluginTileState.UNAVAILABLE, display(snapshot = state.copy(id = "other")))
        assertEquals(PluginTileState.UNAVAILABLE, display(approved = false))
        assertEquals(PluginTileState.UNAVAILABLE, display(unknown = true))
        assertEquals(PluginTileState.UNAVAILABLE, display(snapshot = state.copy(
            receipt = PluginReceipt("waiting", "custom", "enable", "waiting", "Waiting for root"))))
    }

    @Test fun requestsCannotConfirmAReplacementReinstallOrReusedSlot() {
        assertTrue(request.confirmed(reserved, "generation"))
        assertFalse(request.confirmed(reserved, null))
        assertFalse(request.confirmed(reserved, "replacement"))
        assertFalse(request.confirmed(null, "generation"))
        assertFalse(request.confirmed(reserved.copy(token = "new-token"), "generation"))
        assertFalse(request.confirmed(reserved.copy(binding = binding.copy(lineage = "reinstall")), "generation"))
        assertFalse(request.confirmed(reserved.copy(binding = binding.copy(pluginId = "other")), "generation"))
        for (phase in listOf(TileReservationPhase.PENDING, TileReservationPhase.BLOCKED)) {
            assertFalse(request.confirmed(reserved.copy(phase = phase), "generation"))
        }
        // A verified replacement retains the slot, but only a fresh request targets its generation.
        assertTrue(request.copy(installationId = "replacement").confirmed(reserved, "replacement"))
    }

    @Test fun tapsAndQueuedWorkMustMatchExactDisplayedStateAndReservation() {
        val selected = PluginTileTarget(request, state)
        assertTrue(selected.matches(reserved, "generation", state))
        for (changed in listOf(
            state.copy(enabled = true), state.copy(inputRevision = 1), state.copy(refreshSuppressed = true),
            state.copy(installationId = "replacement"), state.copy(id = "other"),
            state.copy(receipt = PluginReceipt("new", "custom", "enable", "running", "Submitted")),
        )) assertFalse(selected.matches(reserved, "generation", changed))
        assertFalse(selected.matches(reserved, "replacement", state))
        assertFalse(selected.matches(reserved.copy(token = "reassigned"), "generation", state))
        assertFalse(selected.matches(null, "generation", state))
    }

    @Test fun allSixteenSlotsStayReservedUntilAnUnambiguousRelease() {
        val slots = MutableList<PluginTileReservation?>(16) { null }
        repeat(16) { index ->
            val next = PluginTileBinding("plugin-$index", "lineage-$index")
            val slot = tileSlot(slots, next)
            assertTrue(slot in slots.indices)
            assertNull(slots[slot])
            slots[slot] = PluginTileReservation(next, "token-$index")
            assertEquals(slot, tileSlot(slots, next))
        }
        val extra = PluginTileBinding("extra", "extra-lineage")
        assertEquals(-1, tileSlot(slots, extra))
        val original = requireNotNull(slots[7])
        slots[7] = original.afterPrompt(TilePromptOutcome.UNKNOWN, recovering = false)
        assertEquals(-1, tileSlot(slots, extra))
        slots[7] = original.afterPrompt(TilePromptOutcome.NOT_ADDED, recovering = false)
        assertEquals(7, tileSlot(slots, extra))
        slots[7] = PluginTileReservation(extra, "extra-token")
        assertFalse(PluginTileRequest(original.binding, original.token, "old").owns(requireNotNull(slots[7])))
        assertEquals(-1, tileSlot(slots, original.binding))
    }
}
