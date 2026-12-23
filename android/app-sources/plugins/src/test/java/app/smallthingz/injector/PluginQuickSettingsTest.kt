package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginQuickSettingsTest {
    @get:Rule val temp = TemporaryFolder()

    private val native = """
        {"id":"caffeine","name":"Caffeine","version":"1","description":"Keep awake",
         "backend":"app","runtime":"native","hooks":{"enable":"on","disable":"off","run":"on"},
         "quickSettings":{"icon":"coffee","behavior":"cycle","durationInput":"duration"},
         "ui":{"inputs":[{"id":"duration","label":"Duration","type":"choice","default":"1800",
                          "options":[{"value":"indefinite","label":"Unlimited"},{"value":"18000","label":"5 h"},
                                     {"value":"1800","label":"30 min"},{"value":"3600","label":"1 h"}]}]}}
    """.trimIndent()

    private val toggle = """
        {"id":"toggle","name":"Toggle","version":"1","description":"Test",
         "backend":"app","runtime":"shell","hooks":{"enable":"on","disable":"off"},
         "quickSettings":{"icon":"battery","behavior":"toggle"}}
    """.trimIndent()

    @Test fun cycleStartsAtSavedChoiceAdvancesQuicklyAndStopsAtTheEnd() {
        val acquire = """{"action":"keep-screen-on","operation":"acquire","durationInput":"duration"}"""
        val release = """{"action":"keep-screen-on","operation":"release"}"""
        val plugin = PluginStore(temp.newFolder()).install(archive(native, mapOf("on" to acquire, "off" to release)).inputStream())
        val spec = requireNotNull(plugin.manifest.quickSettings)
        PluginInputs.save(plugin, JSONObject().put("duration", "indefinite"))
        val savedFile = plugin.stateDirectory.resolve(".injector-inputs.json")
        val unlimitedBytes = savedFile.readBytes()

        assertEquals(listOf("1800", "3600", "18000", "indefinite"), spec.durations)
        assertEquals(PluginTileAction("enable", "indefinite", 3), spec.action(false, null, null, 100, null,
            PluginInputs.loadValues(plugin).getValue("duration") as String))
        assertEquals(PluginTileAction("disable"),
            spec.action(true, "unlimited", PluginTileCycle("unlimited", 3, 100), 200, "indefinite"))
        assertArrayEquals(unlimitedBytes, savedFile.readBytes())
        PluginInputs.save(plugin, JSONObject().put("duration", "3600"))
        val timedBytes = savedFile.readBytes()
        assertEquals(PluginTileAction("enable", "3600", 1), spec.action(false, null, null, 100, null,
            PluginInputs.loadValues(plugin).getValue("duration") as String))
        val first = PluginTileCycle("first", 1, 100)
        assertEquals(PluginTileAction("run", "18000", 2), spec.action(true, "first", first, 3100, "3600"))
        assertEquals(PluginTileAction("disable"), spec.action(true, "first", first, 3101, "3600"))
        assertEquals(PluginTileAction("disable"), spec.action(true, "different owner", first, 110, "3600"))
        val second = PluginTileCycle("second", 1, 3100)
        assertEquals(PluginTileAction("run", "18000", 2), spec.action(true, "second", second, 3200, "3600"))
        val third = PluginTileCycle("third", 2, 3200)
        assertEquals(PluginTileAction("run", "indefinite", 3), spec.action(true, "third", third, 3300, "18000"))
        val last = PluginTileCycle("last", 3, 3300)
        assertEquals(PluginTileAction("disable"), spec.action(true, "last", last, 3400, "indefinite"))
        assertEquals(PluginTileAction("disable"), spec.action(true, "last", last, 6600, "indefinite"))
        assertEquals(PluginTileAction("enable", "3600", 1), spec.action(false, null, last, 3400, null,
            PluginInputs.loadValues(plugin).getValue("duration") as String))
        assertEquals("3600", PluginInputs.loadValues(plugin)["duration"])
        assertArrayEquals(timedBytes, savedFile.readBytes())
    }

    @Test fun absentOrUnsupportedSavedChoiceFallsBackWithoutAddingGenericDurationMetadata() {
        val spec = requireNotNull(PluginManifest.parse(native).quickSettings)
        for (saved in listOf(null, "removed", "7200")) {
            assertEquals(PluginTileAction("enable", "1800", 0),
                spec.action(false, null, null, 100, null, saved))
        }
        val generic = requireNotNull(PluginManifest.parse(toggle).quickSettings)
        assertEquals(PluginTileAction("enable"), generic.action(false, null, null, 100, null, "3600"))
        // Saved inputs have no authority over an already-active cycle/Stop decision.
        val cycle = PluginTileCycle("active", 1, 100)
        assertEquals(PluginTileAction("run", "18000", 2), spec.action(true, "active", cycle, 200, "3600", "indefinite"))
        assertEquals(PluginTileAction("disable"), spec.action(true, "active", cycle, 200, "indefinite", "3600"))
    }

    @Test fun subtitleTracksLiveDurationAcrossHotEditsAndRecoveredSessions() {
        val manifest = PluginManifest.parse(native)
        assertEquals("30 min", manifest.tileDurationLabel("1800"))
        assertEquals("Unlimited", manifest.tileDurationLabel("indefinite"))
        assertEquals("5 h", manifest.tileDurationLabel("18000"))
        assertNull(manifest.tileDurationLabel(null))
        assertNull(manifest.tileDurationLabel("300"))
        assertNull(PluginManifest.parse(toggle).tileDurationLabel("1800"))
    }

    @Test fun sameOwnerDurationEditEndsTheTapBurst() {
        val spec = requireNotNull(PluginManifest.parse(native).quickSettings)
        val first = PluginTileCycle("same-session", 0, 100)
        assertEquals(PluginTileAction("run", "3600", 1), spec.action(true, first.owner, first, 200, "1800"))
        assertEquals(PluginTileAction("disable"), spec.action(true, first.owner, first, 200, "indefinite"))
        assertEquals(PluginTileAction("disable"), spec.action(true, first.owner, first, 200, null))
    }

    @Test fun pendingBurstRetainsEveryRemainingPresetAndOffInOrder() {
        val spec = requireNotNull(PluginManifest.parse(native).quickSettings)
        val queue = ArrayDeque<Long>()
        for (tap in 200L..700L step 100) spec.enqueuePendingTap(queue, tap)

        val actions = mutableListOf(spec.action(false, null, null, 100, null))
        var cycle = PluginTileCycle("initial", 0, 100)
        while (queue.isNotEmpty()) {
            val tap = queue.removeFirst()
            val action = spec.action(true, cycle.owner, cycle, tap, spec.durations[cycle.step])
            actions.add(action)
            action.step?.let { cycle = PluginTileCycle("session-$it", it, tap) }
        }
        assertEquals(listOf(
            PluginTileAction("enable", "1800", 0),
            PluginTileAction("run", "3600", 1),
            PluginTileAction("run", "18000", 2),
            PluginTileAction("run", "indefinite", 3),
            PluginTileAction("disable"),
        ), actions)
        val toggleSpec = requireNotNull(PluginManifest.parse(toggle).quickSettings)
        toggleSpec.enqueuePendingTap(queue, 800)
        assertTrue(queue.isEmpty())
    }

    @Test fun toggleUsesInstalledInputsAndHasNoRapidOrDurationBehavior() {
        val spec = requireNotNull(PluginManifest.parse(toggle).quickSettings)
        assertEquals(PluginTileAction("enable"), spec.action(false, null, null, 100, null))
        assertEquals(PluginTileAction("disable"), spec.action(true, null, null, 101, null))
        assertEquals(PluginTileAction("disable"), spec.action(true, null, null, 50_000, null))
    }

    @Test fun rejectsUnsafeIconsAndUnsupportedBehavior() {
        for (raw in listOf(
            toggle.replace("battery", "content://example/icon"),
            toggle.replace("\"behavior\":\"toggle\"", "\"behavior\":\"unknown\""),
            toggle.replace("\"behavior\":\"toggle\"", "\"behavior\":\"toggle\",\"hook\":\"secret\""),
            toggle.replace(",\"disable\":\"off\"", ""),
            toggle.replace("\"quickSettings\":", "\"triggers\":{\"waitForRoot\":true},\"quickSettings\":"),
            native.replace("\"durationInput\":\"duration\"", "\"durationInput\":\"missing\""),
            native.replace("\"18000\"", "\"7200\""),
        )) {
            assertThrows(IllegalArgumentException::class.java) { PluginManifest.parse(raw) }
        }
    }

    @Test fun cycleInputMustMatchTheInstalledNativeAction() {
        val json = JSONObject(native)
        val inputs = json.getJSONObject("ui").getJSONArray("inputs")
        inputs.put(JSONObject(inputs.getJSONObject(0).toString()).put("id", "other"))
        val manifest = PluginManifest.parse(json.toString())
        val acquire = """{"action":"keep-screen-on","operation":"acquire","durationInput":"duration"}"""
        assertEquals("duration", PluginNativeAction.parse(acquire, manifest, "run").durationInput)
        assertThrows(IllegalArgumentException::class.java) {
            PluginNativeAction.parse(acquire.replace(":\"duration\"", ":\"other\""), manifest, "enable")
        }
    }

    @Test fun bindingSurvivesVerifiedReplacementButNeverAdoptsAReinstall() {
        val store = PluginStore(temp.newFolder())
        val original = store.install(archive(toggle).inputStream())
        val binding = PluginTileBinding(original.manifest.id, original.stateDirectory.name)
        val updated = toggle.replace("\"version\":\"1\"", "\"version\":\"2\"")
        val replacement = store.installChecked(archive(updated).inputStream(), true, PluginManifest.parse(updated),
            original.installationId)
        assertNotEquals(original.installationId, replacement.installationId)
        assertTrue(binding.matches(replacement.manifest.id, replacement.stateDirectory.name))
        store.remove(replacement.manifest.id)
        assertNull(store.get(binding.pluginId))
        val fresh = store.install(archive(toggle).inputStream())
        assertFalse(binding.matches(fresh.manifest.id, fresh.stateDirectory.name))
        assertFalse(binding.matches("other-plugin", replacement.stateDirectory.name))
    }

    @Test fun repeatedKnownDeclinesReleaseTheSlotForTheNextPlugin() {
        val slots = MutableList<PluginTileReservation?>(4) { null }
        repeat(20) { tap ->
            val binding = PluginTileBinding("plugin$tap", "lineage$tap")
            val slot = tileSlot(slots, binding)
            assertTrue(slot in slots.indices)
            val reserved = PluginTileReservation(binding, "token$tap")
            slots[slot] = reserved
            assertEquals(slot, tileSlot(slots, binding))
            slots[slot] = reserved.afterPrompt(TilePromptOutcome.NOT_ADDED, recovering = false)
        }
        assertTrue(slots.all { it == null })
    }

    @Test fun servicePresenceAndUncertainResultsKeepTheOriginalBinding() {
        val reserved = PluginTileReservation(PluginTileBinding("original", "lineage"), "token")
        assertSame(reserved, reserved.afterPrompt(TilePromptOutcome.UNKNOWN, recovering = false))
        assertNull(reserved.afterPrompt(TilePromptOutcome.REJECTED_BEFORE_PROMPT, recovering = false))
        assertSame(reserved, reserved.afterPrompt(TilePromptOutcome.REJECTED_BEFORE_PROMPT, recovering = true))
        assertNull(reserved.afterPrompt(TilePromptOutcome.NOT_ADDED, recovering = true))
        val observed = reserved.copy(observed = true)
        assertSame(observed, observed.afterPrompt(TilePromptOutcome.NOT_ADDED, recovering = false))
        val live = requireNotNull(reserved.afterPrompt(TilePromptOutcome.ADDED, recovering = false))
        assertEquals(TileReservationPhase.CONFIRMED, live.phase)
        assertSame(live, live.afterPrompt(TilePromptOutcome.NOT_ADDED, recovering = true))
    }

    @Test fun anUnexpectedAlreadyAddedCannotActivateANewBinding() {
        val reserved = PluginTileReservation(PluginTileBinding("reserved", "lineage"), "token")
        val blocked = requireNotNull(reserved.afterPrompt(TilePromptOutcome.ALREADY_ADDED, recovering = false))
        assertEquals(TileReservationPhase.BLOCKED, blocked.phase)
        assertSame(blocked, blocked.afterPrompt(TilePromptOutcome.ALREADY_ADDED, recovering = true))
        assertSame(reserved, reserved.afterPrompt(TilePromptOutcome.ALREADY_ADDED, recovering = true))
        val recovered = requireNotNull(reserved.copy(observed = true)
            .afterPrompt(TilePromptOutcome.ALREADY_ADDED, recovering = true))
        assertEquals(TileReservationPhase.CONFIRMED, recovered.phase)
        assertEquals(reserved.binding, recovered.binding)
    }

    @Test fun allocatorNeverReassignsAnOccupiedComponent() {
        val old = PluginTileBinding("plugin", "old lineage")
        val reinstall = PluginTileBinding("plugin", "new lineage")
        val slots = MutableList<PluginTileReservation?>(2) { null }
        val originalSlot = tileSlot(slots, old)
        slots[originalSlot] = PluginTileReservation(old, "original", TileReservationPhase.CONFIRMED)
        val next = tileSlot(slots, reinstall)
        assertNotEquals(originalSlot, next)
        slots[next] = PluginTileReservation(reinstall, "new")
        assertEquals(-1, tileSlot(slots, PluginTileBinding("another", "another lineage")))
        assertEquals(originalSlot, tileSlot(slots, old))
    }

    @Test fun customIconAcceptsOnlyAnInstalledRelativePngPath() {
        fun manifestWithIcon(icon: JSONObject) =
            JSONObject(toggle).apply { getJSONObject("quickSettings").put("icon", icon) }.toString()
        val local = JSONObject().put("path", "art/monochrome.png")
        val parsed = requireNotNull(PluginManifest.parse(manifestWithIcon(local)).quickSettings)
        assertEquals(PluginIconSpec.LocalPng("art/monochrome.png"), parsed.icon)
        for (path in listOf("../other.png", "/absolute.png", "https://example/icon.png", "art/image.svg")) {
            assertThrows(IllegalArgumentException::class.java) {
                PluginManifest.parse(manifestWithIcon(JSONObject().put("path", path)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginManifest.parse(manifestWithIcon(JSONObject().put("path", "icon.png").put("url", "https://example")))
        }
    }

    @Test fun iconBoundsRejectInvalidMimeAndOversizedDimensionsBeforePixelDecoding() {
        assertTrue(validTilePngBounds("image/png", 512, 1))
        assertFalse(validTilePngBounds("image/png", 513, 1))
        assertFalse(validTilePngBounds("image/png", 1, 513))
        assertFalse(validTilePngBounds("image/png", 0, 48))
        assertFalse(validTilePngBounds("image/jpeg", 48, 48))
        assertFalse(validTilePngBounds(null, -1, -1))
    }

    private fun archive(raw: String, hooks: Map<String, String> = mapOf("on" to "exit 0", "off" to "exit 0")): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in (mapOf("plugin.json" to raw) + hooks)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
