package app.smallthingz.injector

import java.io.File
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal fun pluginFixtures(): File {
    val root = System.getenv("CONTROL_PLUGIN_SOURCE")?.let(::File)
        ?: generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .firstOrNull { File(it, "plugins/battery-charge-limit/hook.sh").isFile }
    org.junit.Assume.assumeTrue("Set CONTROL_PLUGIN_SOURCE to the injector-plugins checkout", root != null)
    return File(root, "plugins")
}

class PluginUiIconsTest {
    @Test fun everyBundledPluginDeclaresItsIdentityIcon() {
        val manifests = pluginFixtures().listFiles().orEmpty()
            .map { File(it, "plugin.json") }.filter { it.isFile }
        assertTrue("Bundled plugin inventory must not be empty", manifests.isNotEmpty())
        for (file in manifests) {
            val plugin = PluginManifest.parse(file.readText())
            assertNotNull("${plugin.id} must declare its icon", plugin.presentation)
            assertNotEquals("${plugin.id} must have its own glyph", R.drawable.ic_plugin_generic, pluginIcon(plugin))
        }
    }

    private fun manifest(id: String, icon: String? = "plugin") = PluginManifest.parse(JSONObject()
        .put("id", id).put("name", id).put("version", "0.1.0").put("description", "Test")
        .put("backend", "app").put("runtime", "shell").put("hooks", JSONObject().put("run", "run.sh"))
        .apply { if (icon != null) put("ui", JSONObject().put("presentation", JSONObject().put("icon", icon))) }
        .toString())

    private fun catalog(id: String, icon: String) = CatalogDocument.parse(JSONObject()
        .put("name", "Test").put("description", "Test")
        .put("plugins", JSONArray().put(JSONObject().put("name", id).put("description", "Test").put("icon", icon)
            .put("release", GithubReleasePin("https://github.com/example/plugins", "a".repeat(40), "initial",
                "$id.zip", "b".repeat(64), "plugins/$id/plugin.json").toJson()))).toString()).entries.single()

    @Test fun oldInstalledManifestsGetDistinctBundledIconsWithoutReplacement() {
        val ids = listOf("caffeine", "internet-blocker", "sensor-blocker", "battery-charge-limit", "cpu-control",
            "miui-activity-retention", "animation-speed", "display-timeout", "system-summary")
        val icons = ids.map { pluginIcon(manifest(it)) }
        assertEquals(ids.size, icons.toSet().size)
        assertFalse(icons.contains(R.drawable.ic_plugin_generic))
        for (id in ids) assertEquals(pluginIcon(manifest(id)), pluginIcon(manifest(id, null)))
        assertEquals(R.drawable.ic_plugin_animation, pluginIcon(manifest("animation-speed", "windows")))
    }

    @Test fun catalogHomeAndTilesAcceptTheSameGlyphVocabulary() {
        for (glyph in PluginPresentationIcon.entries) {
            val wire = glyph.name.lowercase()
            val plugin = manifest("custom-plugin", wire)
            assertEquals(glyph, plugin.presentation!!.icon)
            assertEquals(glyph, PluginIconSpec.parse(wire))
            assertEquals(pluginIcon(plugin), catalogPluginIcon(catalog("custom-plugin", wire)))
            assertEquals(glyph, plugin.resolvedTileIcon())
        }
    }

    @Test fun oldGenericCatalogEntriesUseTheirStableManifestIdentity() {
        for (id in listOf("caffeine", "internet-blocker", "sensor-blocker", "system-summary")) {
            assertEquals(pluginIcon(manifest(id)), catalogPluginIcon(catalog(id, "plugin")))
        }
        assertEquals(R.drawable.ic_plugin_generic, catalogPluginIcon(catalog("unknown-plugin", "plugin")))
    }

    @Test fun explicitCustomGlyphAndTileImageAreNotReplacedByIdentityFallback() {
        val plugin = manifest("sensor-blocker", "coffee")
        assertEquals(R.drawable.ic_tile_coffee, pluginIcon(plugin))
        assertEquals(R.drawable.ic_tile_coffee, catalogPluginIcon(catalog("sensor-blocker", "coffee")))
        val image = PluginIconSpec.LocalPng("art/icon.png")
        assertEquals(image, plugin.copy(quickSettings = PluginTileSpec(image)).resolvedTileIcon())
    }
}

class PluginUiSummaryTest {
    private fun manifest() = PluginManifest.parse("""{
      "id":"ui-test","name":"Focus","version":"1","description":"Keep the display awake",
      "backend":"app","runtime":"shell","hooks":{"enable":"enable.sh"},
      "ui":{"inputs":[
        {"id":"minutes","label":"Duration","type":"slider","min":0,"max":60,"step":1,"default":30},
        {"id":"mode","label":"Mode","type":"choice","default":"timed","options":[
          {"value":"timed","label":"Timed"},{"value":"forever","label":"Indefinite"}]}],
        "presentation":{"headline":"{minutes} min","sliderUnits":{"minutes":" min"}}}}
    """)

    @Test fun cardUsesOneDeclaredHeadlineWithoutVersionBackendOrRepeatedReadout() {
        val manifest = manifest()
        assertEquals("30 min", pluginCardSummary(manifest, manifest.ui!!.defaults(), Locale.US))
        assertEquals("0 min", pluginCardSummary(manifest, manifest.ui.defaults() + ("minutes" to 0), Locale.US))
    }

    @Test fun cpuMonitorCardsShowSavedConfigurationWithoutLongInputLabels() {
        val manifest = PluginManifest.parse("""{
          "id":"different-id","name":"CPU controls","version":"1","description":"CPU settings",
          "backend":"root","runtime":"shell","hooks":{"enable":"enable.sh"},
          "ui":{"monitor":"cpu","inputs":[
            {"id":"governor","label":"Frequency governor","type":"choice","default":"system",
             "options":[{"value":"system","label":"System setting"},{"value":"walt","label":"WALT"}]},
            {"id":"cap","label":"Maximum frequency","type":"choice","default":"system",
             "options":[{"value":"system","label":"System setting"},{"value":"1708800","label":"1708.8 MHz"}]}]}}
        """)
        val defaults = manifest.ui!!.defaults()
        assertEquals("Defaults", pluginCardSummary(manifest, defaults, Locale.US))
        assertEquals("Custom", pluginCardSummary(manifest, defaults + ("cap" to "1708800"), Locale.US))
        assertEquals("", pluginCardSummary(manifest, defaults + ("cap" to "unknown"), Locale.US))
        assertEquals("", pluginCardSummary(manifest, defaults - "cap", Locale.US))
    }

    @Test fun explicitCoffeePresentationUsesExistingCoffeeGlyph() {
        val manifest = PluginManifest.parse("""{
          "id":"coffee-test","name":"Coffee test","version":"1","description":"Test icon",
          "backend":"app","runtime":"shell","hooks":{"enable":"enable.sh"},
          "ui":{"presentation":{"icon":"coffee"}}}
        """)
        assertEquals(PluginPresentationIcon.COFFEE, manifest.presentation?.icon)
        assertEquals(R.drawable.ic_tile_coffee, pluginIcon(manifest))
    }

    @Test fun explicitChoiceLabelCarriesIndefiniteMeaning() {
        val manifest = manifest()
        val mode = manifest.ui!!.inputs.first { it.id == "mode" }
        assertEquals("Indefinite", pluginInputText(mode, "forever", Locale.US))
        assertNull(pluginInputText(mode, "unknown", Locale.US))
    }

    @Test fun normalStatusDoesNotRepeatToggleOrSuccess() {
        for (status in listOf("success", "ok", "cancelled"))
            assertNull(pluginLiveStatus(null, false, PluginReceipt("k", "id", "enable", status, "Enabled\nraw log")))
        assertNull(pluginLiveStatus(null, false, null))
    }

    @Test fun specificFailureAppearsOnceWithoutRawLogTail() {
        val failed = PluginReceipt("k", "id", "enable", "fail", "Root permission denied\nraw dispatch trace")
        assertEquals("Root permission denied", pluginLiveStatus(null, false, failed))
        assertEquals("Settings file is read-only", pluginLiveStatus(null, true, failed, "Settings file is read-only\ntrace"))
        assertEquals("Enabling…", pluginLiveStatus(null, false, failed.copy(status = "running")))
    }

    @Test fun miuiWriteConflictUsesIncidentExplanationInLiveAndHomeFeedbackWithoutChangingReceipt() {
        val message = "Hook exited with code 1. Side effects may have occurred."
        val expected = "MIUI's activity list changed during an unfinished write. Recovery is still required."
        for (field in listOf("hide_self", "show_hidden")) {
            val log = "MIUI stage: starting worker (enable)\n" +
                "MIUI worker failure java.io.IOException: Pending write differs from both saved images for $field\n" +
                "  at Txn.reconcileWrite(Txn.java:540)\n"
            for (status in listOf("fail", "unknown")) {
                val receipt = PluginReceipt("request", MIUI_RETENTION_ID, "enable", status,
                    "$message\n$log", 2852, "generation")
                val original = receipt.copy()
                assertEquals(expected, pluginIncidentTitle(receipt.id, message, log))
                for (error in listOf(false, true)) {
                    assertEquals(expected, pluginLiveStatus(null, error, receipt))
                    val state = PluginDetailState(receipt = receipt, error = error)
                    assertEquals(expected, pluginSettingsFeedback(state, hasDrafts = false))
                    assertSame(receipt, state.receipt)
                }
                assertEquals(original, receipt)
                assertEquals(status, receipt.status)
                assertEquals("$message\n$log", receipt.message)
            }
        }
    }

    @Test fun miuiWriteExplanationRequiresExactPluginAndCompleteLogLine() {
        val message = "Hook exited with code 1. Side effects may have occurred."
        for (field in listOf("hide_self", "show_hidden")) {
            val line = "MIUI worker failure java.io.IOException: Pending write differs from both saved images for $field"
            for (status in listOf("fail", "unknown")) {
                val receipt = PluginReceipt("request", MIUI_RETENTION_ID, "enable", status, "$message\n$line")
                val unrelated = listOf(
                    receipt.copy(id = "other"),
                    receipt.copy(id = "$MIUI_RETENTION_ID-copy"),
                    receipt.copy(message = message),
                    receipt.copy(message = "$message\nquoted: $line"),
                    receipt.copy(message = "$message\n$line extra"),
                    receipt.copy(message = "$message\n${line.replace(field, "unknown")}"),
                    receipt.copy(message = "$message\n${line.replace("java.io.IOException", "java.lang.IllegalStateException")}"),
                    receipt.copy(message = "$message\nUnrelated worker failure"),
                )
                for (candidate in unrelated) for (error in listOf(false, true))
                    assertEquals(candidate.message, message, pluginLiveStatus(null, error, candidate))
                // A matching phrase in the summary alone is not log evidence.
                assertEquals(line, pluginLiveStatus(null, false, receipt.copy(message = line)))
            }
        }
    }

    @Test fun failureExplanationPreservesLoadingExplicitErrorsAndNonFailureStatuses() {
        val receipt = PluginReceipt("request", MIUI_RETENTION_ID, "enable", "fail",
            "Hook exited with code 1.\n" +
                "MIUI worker failure java.io.IOException: Pending write differs from both saved images for hide_self")
        assertEquals("Saving…", pluginLiveStatus("Saving…", true, receipt, "Another error"))
        assertEquals("Settings file is read-only", pluginLiveStatus(null, true, receipt,
            "Settings file is read-only\nprivate trace"))
        assertEquals("Enabling…", pluginLiveStatus(null, false, receipt.copy(status = "running")))
        assertEquals("Waiting for root", pluginLiveStatus(null, false, receipt.copy(status = "waiting")))
        for (status in listOf("success", "ok", "cancelled"))
            assertNull(pluginLiveStatus(null, false, receipt.copy(status = status)))
        assertEquals("Hook exited with code 1.", pluginLiveStatus(null, true, receipt.copy(status = "success")))
    }

    @Test fun unrelatedFailureFallbacksAndSummaryLengthStayUnchanged() {
        for (status in listOf("fail", "unknown")) {
            val receipt = PluginReceipt("request", "other", "run", status, "x".repeat(200) + "\nprivate trace")
            for (error in listOf(false, true))
                assertEquals("x".repeat(180), pluginLiveStatus(null, error, receipt))
            val blank = receipt.copy(message = "\nprivate trace")
            assertEquals(if (status == "fail") "Action failed" else "Outcome unknown; inspect logs before trying again",
                pluginLiveStatus(null, false, blank))
            assertEquals("", pluginLiveStatus(null, true, blank))
        }
        assertEquals("Action failed", pluginLiveStatus(null, true, null))
    }

    @Test fun progressDistinguishesLoadingExecutionAndPendingRootFromFailure() {
        val receipt = PluginReceipt("k", "id", "enable", "running", "")
        assertEquals("Saving…", pluginActionProgress("Saving…", null))
        assertEquals("Enabling…", pluginActionProgress(null, receipt))
        assertEquals("Disabling…", pluginActionProgress(null, receipt.copy(event = "disable")))
        assertEquals("Applying…", pluginActionProgress(null, receipt.copy(event = "run")))
        assertEquals("Waiting for root", pluginActionProgress(null, receipt.copy(status = "waiting")))
        for (status in listOf("success", "fail", "unknown", "cancelled"))
            assertNull(pluginActionProgress(null, receipt.copy(status = status)))
    }

    @Test fun runningRestorationVerificationUsesSpecificProgressForFeedbackAndAccessibility() {
        val receipt = PluginReceipt("verify", "battery-charge-limit", VERIFY_RESTORATION, "running", "Submitted")
        assertEquals("Verifying restoration…", pluginActionProgress(null, receipt))
        assertEquals("Verifying restoration…", pluginLiveStatus(null, false, receipt))
    }

    @Test fun toggleUsesLocalIntentAndAllowsOnlyAnOffActionWhilePending() {
        val receipt = PluginReceipt("k", "id", "enable", "waiting", "")
        val pending = PluginDetailState(receipt = receipt)
        assertEquals(true, pending.requestedEnabled)
        assertTrue(pending.canToggle(checked = true))
        assertFalse(pending.canToggle(checked = false))

        val disabling = pending.copy(loading = "Disabling…", loadingEnabled = false)
        assertEquals(false, disabling.requestedEnabled)
        assertFalse(disabling.canToggle(checked = true))
        assertFalse(disabling.canToggle(checked = false))

        val completed = disabling.copy(loading = null, receipt = receipt.copy(status = "success"))
        assertNull(completed.requestedEnabled)
        assertTrue(completed.canToggle(checked = false))
    }

    @Test fun catalogFailureHasOneReasonWithNoGenericOrEmptyCompanion() {
        assertEquals("HTTP 503", catalogErrorText(listOf("QA" to "HTTP 503")))
        assertEquals("HTTP 503 · QA, Other", catalogErrorText(listOf("QA" to "HTTP 503", "Other" to "HTTP 503", "QA" to "HTTP 503")))
    }
    @Test fun unknownKeepsActionableRecoveryInsteadOfGenericOutcome() {
        val receipt = PluginReceipt("k", "id", "run", "unknown", "Process ended before outcome was confirmed")
        assertEquals("Inspect the receipt before applying changes", pluginLiveStatus(null, true, receipt,
            "Inspect the receipt before applying changes"))
        assertEquals(receipt.message, pluginLiveStatus(null, false, receipt))
    }

    @Test fun identicalMetadataDoesNotRepeatNameAndDistinctExplanationSurvives() {
        val manifest = manifest()
        assertNull(pluginDescription("Focus", " focus "))
        assertEquals(emptyList<String>(), pluginInfoDescriptions(manifest.copy(description = "Focus")))
        val info = manifest.copy(description = "Focus", presentation = manifest.presentation!!.copy(description = "0 means no timeout"))
        assertEquals(listOf("0 means no timeout"), pluginInfoDescriptions(info))
    }

    @Test fun groupHeadingAddsNoRepeatedChildMeaning() {
        val input = manifest().ui!!.inputs.first()
        assertFalse(showPluginInputGroup("After restart", listOf(input.copy(label = "Reapply after restart while enabled"))))
        assertFalse(showPluginInputGroup("Duration", listOf(input.copy(label = "Duration"))))
        assertTrue(showPluginInputGroup("Scheduling", listOf(input.copy(label = "Duration"))))
    }

    @Test fun infoRemovesSharedSentenceButKeepsBothDistinctExplanations() {
        val base = manifest()
        val description = "Set the battery charge limit. Resume needs a writable start threshold. Disable restores the previous thresholds."
        val info = base.copy(description = description, presentation = base.presentation!!.copy(
            description = "Your charging window. Disable restores the previous thresholds."))
        assertEquals(listOf(description, "Your charging window."), pluginInfoDescriptions(info))
    }

    @Test fun infoKeepsDifferentSentencesAndDecimalValuesVerbatim() {
        val base = manifest()
        val first = "Window timing. Use 1.5 seconds. Disable restores the previous thresholds."
        val second = "Transition timing. Use 1.6 seconds. Disable does not restore the previous thresholds."
        assertEquals(listOf(first, second), pluginInfoDescriptions(base.copy(description = first,
            presentation = base.presentation!!.copy(description = second))))
    }

    @Test fun infoOmitsParagraphWhenItsSentencesAreAlreadyVisible() {
        val base = manifest()
        val first = "Use a writable threshold. Disable restores it."
        assertEquals(listOf(first), pluginInfoDescriptions(base.copy(description = first,
            presentation = base.presentation!!.copy(description = "Disable restores it. Use a writable threshold."))))
    }

}
