package app.smallthingz.injector

import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CpuMonitorChoicesTest {
    private fun schema() = PluginInputs.parse(JSONObject("""
        {"monitor":"cpu","groups":[{"id":"policy2","label":"Shared cores","cpuMembers":[2,3]}],
         "inputs":[{"id":"policy2_max_khz","group":"policy2","type":"choice","choiceLayout":"grid",
         "label":"Maximum frequency","default":"system","options":[
         {"value":"system","label":"System setting"},{"value":"600","label":"600"},
         {"value":"900","label":"900"},{"value":"1200","label":"1200"}]}]}
    """))

    @Test fun hintsAreOptionalAndParsedIndependently() {
        assertNull(PluginInputs.parse(JSONObject()).monitor)
        assertEquals("cpu", schema().monitor)
        assertEquals("grid", schema().inputs.single().choiceLayout)
    }

    @Test fun observedBoundsMembershipAndWriteAccessGateDeclaredSteps() {
        val schema = schema()
        fun decode(members: String, writable: Int) = CpuMonitorReader.decode(
            listOf("P|policy2|$members|600|schedutil|600 900 1200|700|1000|1|$writable|."), schema)
        assertEquals(setOf("900"), decode("2 3", 1).choices["policy2_max_khz"])
        assertEquals(emptySet<String>(), decode("2 3", 0).choices["policy2_max_khz"])
        assertEquals(emptyMap<String, Set<String>>(), decode("1 2", 1).choices)
        assertEquals(4, schema.inputs.single().options.size)
    }

    @Test fun unknownAvailabilityIsDistinctFromConfirmedUnsupported() {
        val id = schema().inputs.single().id
        fun decode(access: String, table: String, min: String = "700", max: String = "1000") =
            CpuMonitorReader.decode(listOf("P|policy2|2 3|900|schedutil|$table|$min|$max|1|$access|schedutil"), schema())
                .choices[id]

        assertNull(decode("?", "600 900 1200"))
        assertNull(decode("1", ""))
        assertNull(decode("1", "600 900 1200", min = ""))
        assertEquals(emptySet<String>(), decode("0", "600 900 1200"))
        assertEquals(emptySet<String>(), decode("1", "700 800"))
        assertEquals(setOf("900"), decode("1", "600 900 1200"))
    }

    @Test fun shellProbeAndFastSampleRemainSeparateFramesWithFallbackFrequency() {
        val fixture = java.nio.file.Files.createTempDirectory("cpu-reader").toFile()
        try {
            val policy = fixture.resolve("policy2").apply { mkdir() }
            val values = mapOf("related_cpus" to "2 3", "scaling_cur_freq" to "900",
                "scaling_available_governors" to "schedutil", "scaling_governor" to "schedutil",
                "scaling_available_frequencies" to "600 900 1200", "scaling_min_freq" to "700",
                "scaling_max_freq" to "1000", "cpuinfo_max_freq" to "1200")
            values.forEach { (name, value) -> policy.resolve(name).writeText(value + "\n") }
            fixture.resolve("boot").writeText("test-boot\n")
            fixture.resolve("stat").writeText("cpu 4 0 0 6\ncpu2 4 0 0 6\nintr 77\n")
            val script = CpuMonitorReader.SCRIPT.replace("/proc/sys/kernel/random/boot_id", "${fixture}/boot")
                .replace("/sys/devices/system/cpu/cpufreq", fixture.path)
                .replace("/data/local/injector-@TOKEN@", "${fixture}/empty-journal")
                .replace("/proc/stat", "${fixture}/stat")
            val process = ProcessBuilder("sh", "-c", script).redirectError(fixture.resolve("stderr")).start()
            process.outputStream.bufferedWriter().use { it.write("P\nS\n") }
            assertTrue(process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS))
            val stream = process.inputStream.buffered()
            val probe = CpuMonitorReader.decode(CpuMonitorReader.readFrame(stream), schema())
            val fast = CpuMonitorReader.decode(CpuMonitorReader.readFrame(stream), schema(), probe.choices)
            assertEquals(-1, stream.read())
            assertEquals(0, process.exitValue())
            assertEquals(listOf("CPU 2, 3 · 0 MHz"), fast.frequencies)
            assertEquals(setOf("cpu", "cpu2"), fast.counters.keys)
            assertEquals(probe, fast)
        } finally { fixture.deleteRecursively() }
    }

    @Test fun oversizedLineFailsBeforeConsumingItsRemainder() {
        val input = "x".repeat(40000).byteInputStream()
        assertThrows(IOException::class.java) { CpuMonitorReader.readFrame(input) }
        assertEquals(40000 - 16385, input.available())
    }

    @Test fun truncatedAndEmptyFramesFail() {
        assertThrows(IOException::class.java) { CpuMonitorReader.readFrame("cpu 1 2 3 4\n".byteInputStream()) }
        val empty = CpuMonitorReader.readFrame("END\n".byteInputStream())
        assertThrows(IOException::class.java) { CpuMonitorReader.decode(empty, schema()) }
    }

    @Test fun unavailablePolicyRowsDoNotCountAsMeasurements() {
        val unavailable = listOf("S|policy2|2 3|", "S|policy4|4 5|0", "S|policy7|7|Frequency unavailable")
        assertThrows(IOException::class.java) { CpuMonitorReader.decode(unavailable, schema()) }
    }

    @Test fun capabilityOnlyFrameRetainsVerifiedChoicesWithoutQualifyingForPolling() {
        val frame = CpuMonitorReader.decode(
            listOf("P|policy2|2 3||schedutil|600 900 1200|700|1000|1|1|schedutil"), schema())
        assertFalse(frame.hasMeasurements)
        assertEquals(setOf("900"), frame.choices["policy2_max_khz"])
    }

    @Test fun countersOrPositiveFrequenciesIndependentlyQualifyForPolling() {
        val counters = CpuMonitorReader.decode(listOf("cpu 1 2 3 4", "S|policy2|2 3|"), schema())
        assertTrue(counters.hasMeasurements)
        assertFalse(counters.hasFrequencyMeasurement)
        assertEquals(listOf(1L, 2L, 3L, 4L), counters.counters["cpu"])

        val frequency = CpuMonitorReader.decode(listOf("S|policy2|2 3|900000"), schema())
        assertTrue(frequency.hasMeasurements)
        assertTrue(frequency.hasFrequencyMeasurement)
        assertEquals(listOf("CPU 2, 3 · 900 MHz"), frequency.frequencies)
    }

    @Test fun governorMustRemainRestorableAndFastFramesMustMatchMembership() {
        val input = schema().inputs.single().copy(id = "policy2_governor",
            options = listOf(PluginInputOption("schedutil", "schedutil")))
        val schema = schema().copy(inputs = listOf(input))
        fun choices(original: String) = CpuMonitorReader.decode(
            listOf("P|policy2|2 3|600|schedutil walt||0|0|1|0|$original"), schema).choices
        assertNull(choices("lost")[input.id])
        val valid = choices("walt")
        assertEquals(setOf("schedutil"), valid[input.id])
        assertEquals(valid, CpuMonitorReader.decode(listOf("S|policy2|2 3|900"), schema, valid).choices)
        assertEquals(emptyMap<String, Set<String>>(),
            CpuMonitorReader.decode(listOf("S|policy2|3 4|900"), schema, valid).choices)
    }
}

class CpuMonitorRootProofTest {
    private fun plugin(backend: String = "root", enabled: Boolean = true, generation: String = "current") =
        InstalledPlugin(PluginManifest.parse("""{
            "id":"cpu-review","name":"CPU review","description":"CPU review fixture","version":"1","backend":"$backend","runtime":"shell",
            "hooks":{"enable":"hook.sh"}
        }"""), File(generation), File("state"), enabled)

    private fun receipt(revision: Long, status: String, event: String = "enable") =
        PluginReceipt("cpu/$revision", "cpu-review", event, status, "", revision)

    @Test fun proofRequiresEnabledApprovedRootInstallationAndGenerationTaggedSuccess() {
        assertTrue(matchesCpuMonitorInstallation(plugin(), "current", "current"))
        assertFalse(matchesCpuMonitorInstallation(plugin(enabled = false), "current", "current"))
        assertFalse(matchesCpuMonitorInstallation(plugin(backend = "app"), "current", "current"))
        assertFalse(matchesCpuMonitorInstallation(plugin(generation = "replacement"), "current", "current"))
        assertFalse(matchesCpuMonitorInstallation(plugin(generation = "replacement"), "replacement", "current"))
        assertTrue(isConfirmedCpuEnable("current", "current", "enable", "success"))
        assertFalse(isConfirmedCpuEnable("current", "previous", "enable", "success"))
        assertFalse(isConfirmedCpuEnable("current", null, "enable", "success"))
        assertFalse(isConfirmedCpuEnable("current", "current", "enable", "fail"))
        assertFalse(isConfirmedCpuEnable("current", "current", "disable", "unknown"))
    }

    @Test fun cachedDenialShortCircuitsAndUnknownRequiresDurableProof() {
        assertFalse(allowCpuMonitorRoot(CapabilityState.DENIED) { error("Denied must skip proof") })
        assertFalse(allowCpuMonitorRoot(CapabilityState.UNAVAILABLE) { error("Unavailable must skip proof") })
        assertTrue(allowCpuMonitorRoot(CapabilityState.UNKNOWN) { true })
        assertFalse(allowCpuMonitorRoot(CapabilityState.UNKNOWN) { false })
        assertTrue(allowCpuMonitorRoot(CapabilityState.GRANTED) { error("Granted must skip proof") })
    }

    @Test fun flagAndReceiptMayArriveSeparatelyAndRestartOnlyOnce() {
        val transition = CpuMonitorEnableTransition(initiallyEnabled = false)
        assertFalse(transition.update(false, receipt(1, "success")))
        assertFalse(transition.update(true, receipt(1, "success")))
        assertFalse(transition.update(true, receipt(2, "running")))
        assertFalse(transition.update(true, receipt(3, "fail")))
        assertTrue(transition.update(true, receipt(4, "success")))
        assertFalse(transition.update(true, receipt(4, "success")))
        assertFalse(transition.update(true, receipt(5, "success", "run")))
        assertTrue(transition.update(false, receipt(6, "success", "disable")))
        assertFalse(transition.update(false, receipt(6, "success", "disable")))
        assertTrue(transition.update(true, receipt(7, "success")))
    }

    @Test fun mountingAnAlreadyEnabledEditorDoesNotRestartItsFirstSession() {
        val transition = CpuMonitorEnableTransition(initiallyEnabled = true)
        assertFalse(transition.update(true, receipt(1, "success")))
        assertFalse(transition.update(true, receipt(2, "running")))
        assertTrue(transition.update(true, receipt(3, "success")))
    }
}

class CpuPolicyProjectionTest {
    @get:Rule val temp = TemporaryFolder()
    private val manifest = PluginManifest.parse("""{"id":"cpu-test","name":"CPU","version":"1","description":"CPU",
        "backend":"root","runtime":"binary","hooks":{"enable":"worker","configure":"worker"},
        "ui":{"monitor":"cpu","cpuPolicies":true,"inputs":[]}}""")
    private val base = requireNotNull(manifest.ui)
    private val lines = listOf("P|policy12|12 13|920000|performance schedutil|500000 920000 1200000|500000|1000000|1|1|performance",
        "P|policy2|2 5|650000|powersave||400000|1000000|1|1|powersave")

    private val realClock = CpuPolicyProjection.elapsedMillis
    private var elapsed = 100L

    @org.junit.Before fun useElapsedClock() { CpuPolicyProjection.elapsedMillis = { elapsed } }
    @org.junit.After fun restoreClock() { CpuPolicyProjection.elapsedMillis = realClock }

    @Test fun elapsedSleepExpiresEditAuthorityBeforeNextProbe() {
        val plugin = InstalledPlugin(manifest, File(temp.root,"sleep-gen"), temp.newFolder("state"), true)
        CpuPolicyProjection.openReader(plugin).use { reader ->
            reader.publish(CpuPolicyProjection.project(base, lines))
            elapsed += 9_999
            assertNotNull(CpuPolicyProjection.observedSchema(plugin))
            elapsed += 1
            assertNull(CpuPolicyProjection.observedSchema(plugin))
            assertThrows(PluginInputValidationException::class.java) {
                PluginInputs.changeClaimed(plugin, mapOf("policy12_max_khz" to "920000"), false) { _, _ -> fail() }
            }
        }
    }

    @Test fun onlyTheCurrentReaderMayChangeEditAuthority() {
        val plugin = InstalledPlugin(manifest, File(temp.root, "reader-gen"), temp.newFolder("state"), true)
        val oldSchema = CpuPolicyProjection.project(base, lines)
        val newSchema = CpuPolicyProjection.project(base, lines.drop(1))
        CpuPolicyProjection.openReader(plugin).use { old ->
            old.publish(oldSchema)
            assertEquals(oldSchema, CpuPolicyProjection.observedSchema(plugin))
            CpuPolicyProjection.openReader(plugin).use { current ->
                current.publish(newSchema)
                old.publish(oldSchema)
                old.invalidate()
                old.close()
                assertEquals(newSchema, CpuPolicyProjection.observedSchema(plugin))
                current.close()
                elapsed += 9_999
                current.publish(oldSchema)
                assertEquals(newSchema, CpuPolicyProjection.observedSchema(plugin))
                elapsed += 1
                assertNull(CpuPolicyProjection.observedSchema(plugin))
            }
        }
    }

    @Test fun acknowledgedSparseClearMatchesSystemAndLaterExternalOverrideIsVisible() {
        val id = "policy12_governor"
        val drafts = mutableMapOf<String, Any?>(id to "system")
        val raw = mutableMapOf<String, String>()
        val clear = PluginInputDraftSnapshot(true, "system", null)
        retireAcknowledgedDraft(base, emptyMap(), id, "system", false, true, clear, drafts, raw)
        assertEquals("system", drafts[id])
        retireAcknowledgedDraft(base, emptyMap(), id, "system", false, false, clear, drafts, raw)
        assertFalse(id in drafts)
        val external = mapOf(id to "schedutil")
        assertEquals("schedutil", (external + drafts)[id])
        drafts[id] = "powersave"
        retireAcknowledgedDraft(base, emptyMap(), id, "system", false, false, clear, drafts, raw)
        assertEquals("powersave", drafts[id])
        assertEquals("system", CpuPolicyProjection.savedChoice(base, emptyMap(), id))
        assertEquals("schedutil", CpuPolicyProjection.savedChoice(base, mapOf(id to "schedutil"), id))
        assertNull(CpuPolicyProjection.savedChoice(base, emptyMap(), "other"))
        assertNull(CpuPolicyProjection.savedChoice(base.copy(cpuPolicies = false), emptyMap(), id))
    }

    @Test fun schemaOptInCannotDeclareItsOwnObservedPolicyOrGrantRoot() {
        assertThrows(IllegalArgumentException::class.java) {
            PluginInputs.parse(org.json.JSONObject("""{"cpuPolicies":true}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginInputs.parse(org.json.JSONObject("""{"cpuPolicies":true,"monitor":"cpu",
                "groups":[{"id":"policy12","label":"invented"}]}"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PluginManifest.parse("""{"id":"sample","name":"Sample","version":"1","description":"Sample",
                "backend":"app","runtime":"shell","hooks":{"run":"run.sh"},"ui":{"monitor":"cpu","cpuPolicies":true}}""")
        }
    }

    @Test fun shellProbeUsesTheOwningWorkerIdentityAndOnlineSubset() {
        val root = temp.newFolder()
        val policy = File(root, "policy12").apply { mkdir() }
        val state = temp.newFolder()
        File(state, "boot").writeText("abc\n")
        File(state, "stat").writeText("cpu 1 2 3 4\n")
        val journal = File(state, "state/cpu-abc").apply { mkdirs() }.resolve("active")
        val values = mapOf("related_cpus" to "13 12", "affected_cpus" to "12", "scaling_driver" to "test-driver",
            "scaling_cur_freq" to "900", "scaling_available_governors" to "schedutil performance",
            "scaling_governor" to "schedutil", "scaling_min_freq" to "500", "scaling_max_freq" to "900",
            "cpuinfo_max_freq" to "1200", "scaling_available_frequencies" to "500 900 1200")
        values.forEach { (name,value) -> policy.resolve(name).writeText(value + "\n") }
        val devIno = ProcessBuilder("stat","-c","%d@%i",policy.path).start().inputStream.bufferedReader().readText().trim()
        val key = "policy12@test-driver@${devIno}@12,13"
        val script = CpuMonitorReader.SCRIPT.replace("@DYNAMIC@", "1").replace("@ROOT@", "1")
            .replace("/sys/devices/system/cpu/cpufreq", root.path)
            .replace("/data/local/injector-@TOKEN@", state.path)
            .replace("/proc/sys/kernel/random/boot_id", state.resolve("boot").path)
            .replace("/proc/stat", state.resolve("stat").path)
        fun fields(token: String): Map<String, List<String>> {
            journal.writeText("$token scaling_max_freq 1200 900\n")
            val proc = ProcessBuilder("sh","-c",script).redirectError(state.resolve("stderr")).start()
            proc.outputStream.bufferedWriter().use { it.write("P\n") }
            val schema = CpuPolicyProjection.project(base, CpuMonitorReader.readFrame(proc.inputStream))
            assertEquals(0, proc.waitFor())
            return schema.inputs.associate { it.id to it.options.map(PluginInputOption::value) }
        }
        assertTrue("1200" in fields(key).getValue("policy12_max_khz"))
        for (bad in listOf(key.replace("test-driver","other-driver"), key.replace(devIno,"0@0"),
            key.replace("12,13","12,14"), "policy12")) {
            val projected = fields(bad)
            assertFalse("policy12_max_khz" in projected)
            assertFalse("policy12_governor" in projected)
        }
        for (online in listOf("", "14", "12 12")) {
            policy.resolve("affected_cpus").writeText(online + "\n")
            assertTrue(fields(key).isEmpty())
        }
    }

    @Test fun derivesGroupsAndOnlyRestorableEnumeratedChoices() {
        val schema = CpuPolicyProjection.project(base, lines)
        assertEquals(listOf("policy2", "policy12"), schema.groups.map { it.id })
        assertEquals(setOf(2,5), schema.groups.first().cpuMembers)
        assertTrue(CpuPolicyProjection.matchesFastMembership(schema, listOf("S|policy2|5 2|650000", "S|policy12|12 13|920000")))
        assertFalse(CpuPolicyProjection.matchesFastMembership(schema, listOf("S|policy2|2 5|650000", "S|policy12|12 14|920000")))
        assertFalse(schema.inputs.any { it.id == "policy2_max_khz" })
        assertEquals(listOf("system","500000","920000"), schema.inputs.single { it.id == "policy12_max_khz" }.options.map { it.value })
        val blocked = CpuPolicyProjection.project(base, listOf(lines.first().replace("|1|1|performance","|0|1|unlisted")))
        assertFalse(blocked.inputs.any { it.id.endsWith("_governor") })
    }

    @Test fun malformedOrDuplicateMembershipDoesNotDiscardNeighboringPoliciesOrCounters() {
        val valid = lines.first()
        val badPolicy = lines.last()
        for (bad in listOf(
            listOf(badPolicy.replace("|2 5|", "||")),
            listOf(badPolicy.replace("|2 5|", "|2 2|")),
            listOf(badPolicy.replace("|2 5|", "|2 +5|")),
            listOf(badPolicy.replace("|2 5|", "|2 2147483648|")),
            listOf(badPolicy.replace("policy2", "policy../2")),
            listOf(badPolicy, badPolicy),
            listOf(badPolicy, "P|policy2"),
        )) {
            val probe = listOf("cpu 1 2 3 4", valid) + bad
            val projected = CpuPolicyProjection.project(base, probe)
            assertEquals(listOf("policy12"), projected.groups.map { it.id })
            val frame = CpuMonitorReader.decode(probe, projected)
            assertEquals(listOf(1L, 2L, 3L, 4L), frame.counters["cpu"])
            assertEquals(1, frame.frequencies.size)
            assertEquals(setOf("500000", "920000"), frame.choices["policy12_max_khz"])
        }
        val schema = CpuPolicyProjection.project(base, listOf(valid))
        val fast = listOf("S|policy12|13 12|920000", "S|policy2||650000")
        assertTrue(CpuPolicyProjection.matchesFastMembership(schema, fast))
        assertFalse(CpuPolicyProjection.matchesFastMembership(schema, fast + "S|policy12"))
    }

    @Test fun onlyFreshObservedKeysCanChangeAndUnobservedSavedValuesSurvive() {
        val plugin = InstalledPlugin(manifest, File(temp.root,"gen"), temp.newFolder("state"), true)
        val key = "policy12_max_khz"
        fun change(edits: Map<String, Any>) = PluginInputs.changeClaimed(plugin, edits, false) { _, _ -> }
        assertNull(CpuPolicyProjection.observedSchema(plugin))
        assertThrows(PluginInputValidationException::class.java) { change(mapOf(key to "920000")) }
        CpuPolicyProjection.openReader(plugin).use { reader ->
            reader.publish(CpuPolicyProjection.project(base, lines))
            assertThrows(PluginInputValidationException::class.java) { change(mapOf(key to "777777")) }
            assertThrows(PluginInputValidationException::class.java) { change(mapOf("policy4_governor" to "schedutil")) }
            assertEquals(mapOf(key to "920000"), change(mapOf(key to "920000")))
            reader.publish(CpuPolicyProjection.project(base, lines.drop(1)))
            assertThrows(IllegalStateException::class.java) {
                PluginInputs.changeClaimed(plugin, mapOf("policy2_governor" to "powersave"), false) { _, _ -> error("worker rejected") }
            }
            assertEquals(mapOf(key to "920000"), PluginInputs.loadValues(plugin))
            assertEquals(mapOf(key to "920000", "policy2_governor" to "powersave"), change(mapOf("policy2_governor" to "powersave")))
            assertEquals(mapOf(key to "920000"), change(mapOf("policy2_governor" to "system")))
            assertNull(CpuPolicyProjection.observedSchema(plugin.copy(directory = File(temp.root,"next"))))
        }
        assertEquals(mapOf(key to "920000"), PluginInputs.loadValues(plugin))
        assertThrows(PluginInputValidationException::class.java) { change(mapOf(key to "system")) }
    }
}

class CpuTelemetryTest {
    @Test fun aggregateAndCoreUseTheirOwnDeltasAndExcludeGuest() {
        val before = CpuTelemetry.counters("cpu 10 0 0 10 1 0 0 0 1 0\ncpu7 1 0 0 1")
        val after = CpuTelemetry.counters("cpu 14 0 0 12 3 0 0 0 5 0\ncpu7 5 0 0 1")
        assertEquals(mapOf("cpu" to 0.5f, "cpu7" to 1f), CpuTelemetry.usage(before, after))
    }

    @Test fun resetZeroDeltaAndNewCoreHaveNoValue() {
        val before = CpuTelemetry.counters("cpu 10 0 0 40\ncpu0 1 0 0 1")
        val after = CpuTelemetry.counters("cpu 9 0 0 50\ncpu0 1 0 0 1\ncpu3 1 2 3 4")
        assertTrue(CpuTelemetry.usage(before, after).isEmpty())
    }

    @Test fun collapsedHomeCollectsWithoutAnimatingAndReopensWithInterveningSamples() {
        val history = CpuHistory.forInstallation("fixture-generation")
        fun tick(t: Long, visible: Boolean, foreground: Boolean = true) {
            if (cpuSamplingRequested(foreground, visible, sampleCollapsed = true, closed = false))
                history.append(t, mapOf("cpu" to 0.5f))
        }
        tick(0, true)
        tick(530, false)
        tick(1100, false)
        assertEquals(3, history.points.size)
        assertTrue(!history.needsAnimation(1190, false))
        tick(1675, true)
        assertEquals(listOf(0L, 530L, 1100L, 1675L), history.points.map { it.time })
        assertTrue(history.points.last().connected)
        assertTrue(history.needsAnimation(2300, true))
        assertTrue(CpuHistory.position(1675, 2310) < CpuHistory.position(1675, 2300))
        tick(2500, false, foreground = false)
        assertEquals(4, history.points.size)
        assertTrue(CpuHistory.forInstallation("other-generation").points.isEmpty())
        assertTrue(!cpuSamplingRequested(true, false, false, false))
        assertTrue(!cpuSamplingRequested(true, true, true, true))
    }

    @Test fun historyBoundsAndMissingIntervals() {
        val history = CpuHistory()
        repeat(100) { history.append(it.toLong(), mapOf("cpu" to 1f)) }
        assertEquals(64, history.points.size)
        history.interrupt()
        history.append(110, mapOf("cpu" to 0f))
        assertTrue(!history.points.last().connected)
        history.append(200, emptyMap())
        history.append(700, mapOf("cpu" to 0f))
        assertTrue(history.points.last().connected)
        history.append(3000, mapOf("cpu" to 0.5f))
        assertTrue("A valid 2.3-second counter interval stays connected", history.points.last().connected)
        assertTrue(!history.needsAnimation(34000, true))
        history.append(34000, mapOf("cpu" to 0f))
        assertEquals(1, history.points.size)
        assertTrue(!history.points.last().connected)
    }

    @Test fun missingFramesHoldOnlyTheVisualLevelAndLateDataRevealsWithoutJumping() {
        val h = CpuHistory()
        h.append(0, mapOf("cpu" to .25f, "cpu0" to 1f))
        h.append(500, emptyMap())
        h.append(2400, mapOf("cpu" to 1f))
        h.append(2500, mapOf("cpu" to 0f, "cpu0" to 0f))
        val (hold, rise, fall) = h.spans("cpu")
        assertEquals(3, h.points.size)
        assertEquals(.25f, hold.valueAt(2200))
        assertEquals(hold.valueAt(rise.start), rise.from)
        assertEquals(rise.valueAt(fall.start), fall.from)
        assertTrue(fall.from > .25f && fall.from < 1f)
        assertEquals(fall.start, rise.curveEnd)
        assertTrue(rise.secondControl() in rise.from..rise.valueAt(rise.curveEnd))
        assertEquals(fall.from / 2, fall.valueAt(2680), 0.00001f)
        assertEquals(0f, fall.valueAt(3000))
        assertEquals(1f, h.spans("cpu0").last().from)
        assertEquals(mapOf("cpu" to 1f), h.points[1].values)
    }

    @Test fun interruptionTerminatesEstimatedTailAndResumptionStartsAtMeasuredValue() {
        val h = CpuHistory()
        h.append(100, mapOf("cpu" to 1f))
        h.append(200, mapOf("cpu" to 0f))
        h.interrupt(260)
        h.append(2000, mapOf("cpu" to .75f))
        val spans = h.spans("cpu")
        assertEquals(260L, spans[1].end)
        assertEquals(.75f, spans[2].from)
        assertTrue(!h.points.last().connected)
    }
}
