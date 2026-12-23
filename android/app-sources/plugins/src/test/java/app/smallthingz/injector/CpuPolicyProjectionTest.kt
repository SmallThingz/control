package app.smallthingz.injector

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
