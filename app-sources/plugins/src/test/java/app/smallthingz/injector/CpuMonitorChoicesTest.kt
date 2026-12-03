package app.smallthingz.injector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.IOException
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Test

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
