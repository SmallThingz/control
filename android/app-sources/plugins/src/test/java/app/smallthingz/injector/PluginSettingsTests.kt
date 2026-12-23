package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginDetailSettingsTest {
    @Test fun rejectsReadsSpanningConfigureEvenIfItsReceiptHasNotAdvanced() {
        assertEquals(14L, settingsReadRevision(14, 14, false, false))
        assertNull(settingsReadRevision(14, 15, false, false))
        assertNull(settingsReadRevision(14, 14, true, false))
        assertNull(settingsReadRevision(14, 14, false, true))
    }

    @Test fun rejectsPostedReadOlderThanObservedCommit() {
        assertFalse(isCurrentSettingsRead(null, 0))
        assertFalse(isCurrentSettingsRead(14, 15))
        assertTrue(isCurrentSettingsRead(15, 15))
        assertTrue(isCurrentSettingsRead(16, 15))
    }

    @Test fun laterRawEditWithSameParsedValueIsADifferentDraft() {
        val queued = PluginInputDraftSnapshot(true, 1.0, "1.0")
        assertNotEquals(queued, queued.copy(raw = "1.00"))
        assertNotEquals(queued, queued.copy(parsed = null, raw = "-"))
        assertNotEquals(PluginInputDraftSnapshot(true, null, null), PluginInputDraftSnapshot(false, null, null))
        assertEquals(queued, queued.copy())
    }

    @Test fun foreignTerminalCanDrainButUnknownCannotRedispatch() {
        for (status in listOf("success", "fail", "cancelled")) assertTrue(drainsSettingsAfterReceipt(status))
        for (status in listOf("running", "waiting", "unknown")) assertFalse(drainsSettingsAfterReceipt(status))
    }
}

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

class PluginSettingsFeedbackTest {
    private val installed = InstalledPlugin(PluginManifest.parse("""{
        "id":"plugin","name":"Fixture","version":"1","description":"Fixture",
        "backend":"app","runtime":"shell","hooks":{"enable":"hook","disable":"hook"}}
    """), java.io.File("current-generation"), java.io.File("state"), false)

    private fun failure(generation: String?) = PluginReceipt("old-request", "plugin", "enable", "fail",
        "Allow Screen awake notifications first.", 12, generation)

    @Test fun anotherInstallationsSettledFailureDoesNotBecomeCurrentPageFeedback() {
        val old = failure("old-generation")
        val state = PluginDetailState(installed = installed, receipt = old, error = true)
        assertNull(pluginSettingsFeedback(state, false))
        assertNull(pluginSettingsFeedback(state, true))
        assertSame(old, state.receipt)
        assertTrue(state.error)
        assertTrue(state.canRequestEnable)
        assertFalse(state.busy)
        assertFalse(state.waiting)
    }

    @Test fun currentOrUnknownProvenanceFailuresRemainVisible() {
        for (generation in listOf(installed.installationId, null, "", " ")) {
            val receipt = failure(generation)
            assertEquals(receipt.message, pluginSettingsFeedback(
                PluginDetailState(installed = installed, receipt = receipt, error = true), false))
        }
        val old = failure("old-generation")
        assertEquals(old.message, pluginSettingsFeedback(PluginDetailState(receipt = old, error = true), false))
        assertEquals(old.message, pluginSettingsFeedback(PluginDetailState(
            installed = installed, receipt = old.copy(id = "different-plugin"), error = true), false))
        assertEquals(old.message, pluginSettingsFeedback(PluginDetailState(
            installed = installed.copy(directory = java.io.File("")), receipt = old, error = true), false))
    }

    @Test fun otherGenerationsUnresolvedReceiptsKeepTheirMessageProgressAndGuards() {
        for (status in listOf("unknown", "running", "waiting")) {
            val receipt = failure("old-generation").copy(status = status)
            val state = PluginDetailState(installed = installed, receipt = receipt, error = status == "unknown")
            val expected = when (status) {
                "running" -> "Enabling…"
                "waiting" -> "Waiting for root"
                else -> receipt.message
            }
            assertEquals(expected, pluginSettingsFeedback(state, false))
            assertSame(receipt, state.receipt)
            assertEquals(status == "running", state.busy)
            assertEquals(status == "waiting", state.waiting)
            assertEquals(status == "unknown", state.error)
            assertEquals(status == "unknown", state.canToggle(false))
        }
    }

    @Test fun historicalFailureDoesNotHideIndependentCurrentErrorsOrProgress() {
        val state = PluginDetailState(installed = installed, receipt = failure("old-generation"), error = true)
        assertEquals("Current action failed", pluginSettingsFeedback(state.copy(message = "Current action failed"), false))
        assertEquals("Action failed", pluginSettingsFeedback(state.copy(message = ""), false))
        assertEquals("Could not read current inputs", pluginSettingsFeedback(state.copy(inputError = "Could not read current inputs"), false))
        assertEquals("Current refresh issue", pluginSettingsFeedback(state.copy(refreshIssue = "Current refresh issue"), false))
        assertEquals("Loading…", pluginSettingsFeedback(state.copy(loading = "Loading…"), false))
    }

    @Test fun oldConfigureFailureDoesNotLabelNewDraftsRejected() {
        val state = PluginDetailState(installed = installed,
            receipt = failure("old-generation").copy(event = "configure"), error = true)
        assertNull(pluginSettingsFeedback(state, true))
        assertEquals("Current input error", pluginSettingsFeedback(state.copy(inputError = "Current input error"), true))
    }

    @Test fun failedEditNamesTheFailureOnceAndDistinguishesRetainedDraftsFromSavedValues() {
        val saved = mapOf<String, Any>("value" to "last-applied")
        val failure = PluginReceipt("edit", "plugin", "configure", "fail", "No change control registered\ntrace", 7)
        val state = PluginDetailState(inputs = saved, receipt = failure, error = true)
        assertEquals("No change control registered\nDraft changes retained.", pluginSettingsFeedback(state, true))
        assertSame(saved, state.inputs)
        assertEquals("last-applied", state.inputs!!["value"])
        assertSame(failure, state.receipt)
    }

    @Test fun unknownDoesNotDescribeDraftsAsAppliedOrUnchanged() {
        val state = PluginDetailState(receipt = PluginReceipt("edit", "plugin", "configure", "unknown", "Inspect controller", 8))
        assertEquals("Inspect controller\nDraft changes retained.", pluginSettingsFeedback(state, true))
    }

    @Test fun laterReadFailureIsVisibleEvenWhenSavedControlsExist() {
        val state = PluginDetailState(inputs = mapOf("value" to "saved"), inputError = "Could not read settings\ntrace")
        assertEquals("Could not read settings", pluginSettingsFeedback(state, false))
    }

    @Test fun acknowledgedValuesHaveNoDraftOrSuccessEchoAndRunningHasOnlyProgress() {
        val receipt = PluginReceipt("edit", "plugin", "configure", "success", "Settings saved.", 9)
        assertNull(pluginSettingsFeedback(PluginDetailState(receipt = receipt), false))
        assertNull(pluginSettingsFeedback(PluginDetailState(receipt = receipt), true))
        assertEquals("Saving…", pluginSettingsFeedback(PluginDetailState(receipt = receipt, loading = "Saving…"), true))
        assertNull(pluginSettingsFeedback(PluginDetailState(), true))
    }

    @Test fun healthyTypingAndReadErrorsDoNotAcquireSubmissionStatus() {
        assertNull(pluginSettingsFeedback(PluginDetailState(inputs = mapOf("value" to "saved")), true))
        assertEquals("Could not read settings",
            pluginSettingsFeedback(PluginDetailState(inputError = "Could not read settings"), true))
        assertEquals("Invalid input", pluginSettingsFeedback(PluginDetailState(error = true, message = "Invalid input"), true))
    }

    @Test fun unrelatedFailureDoesNotDescribeNewTypingAsARejectedSubmission() {
        val receipt = PluginReceipt("enable", "plugin", "enable", "fail", "Enable failed", 10)
        assertEquals("Enable failed", pluginSettingsFeedback(PluginDetailState(receipt = receipt, error = true), true))
    }

    @Test fun explicitCancelledSubmissionRequiresAnExistingReason() {
        val receipt = PluginReceipt("edit", "plugin", "configure", "cancelled", "Cancelled", 11)
        assertNull(pluginSettingsFeedback(PluginDetailState(receipt = receipt), true))
        val state = PluginDetailState(receipt = receipt, error = true, message = "Settings change cancelled")
        assertEquals("Settings change cancelled\nDraft changes retained.", pluginSettingsFeedback(state, true))
        assertEquals("Settings change cancelled", pluginSettingsFeedback(state, false))
    }

    @Test fun refreshIssueSurvivesSkippedJobsButDoesNotHideAnExplicitRestoreFailure() {
        val skipped = PluginReceipt("job", MIUI_RETENTION_ID, "interval", "cancelled", REFRESH_UNVERIFIED, 10)
        val state = PluginDetailState(refreshIssue = REFRESH_BINDER_CAPACITY, receipt = skipped)
        assertEquals(REFRESH_BINDER_CAPACITY, pluginSettingsFeedback(state, false))
        assertEquals(REFRESH_BINDER_CAPACITY, pluginSettingsFeedback(state.copy(
            receipt = skipped.copy(event = "configure", status = "success", message = "Settings saved")), false))
        assertEquals("Restoration unconfirmed", pluginSettingsFeedback(state.copy(
            receipt = skipped.copy(event = "disable", status = "unknown", message = "Restoration unconfirmed")), false))
    }
}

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
