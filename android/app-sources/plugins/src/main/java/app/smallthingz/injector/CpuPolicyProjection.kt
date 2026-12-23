package app.smallthingz.injector

import java.math.BigDecimal
import android.os.SystemClock

internal data class CpuPolicyRow(val id: String, val members: Set<Int>, val fields: List<String>)

internal fun cpuPolicyRows(lines: List<String>, kind: Char): List<CpuPolicyRow> {
    val rows = linkedMapOf<String, CpuPolicyRow?>()
    val prefix = "$kind|"
    val fieldCount = if (kind == 'P') 11 else 4
    for (line in lines) {
        if (!line.startsWith(prefix)) continue
        val fields = line.split('|')
        val id = fields.getOrNull(1) ?: continue
        if (!CpuPolicyProjection.validPolicyId(id)) continue
        rows[id] = if (id in rows || fields.size != fieldCount) null else {
            parseCpuMembers(fields[2])?.let { CpuPolicyRow(id, it, fields) }
        }
    }
    return rows.values.filterNotNull()
}

private val memberSeparator = Regex("\\s+")

private fun parseCpuMembers(value: String): Set<Int>? {
    val members = linkedSetOf<Int>()
    for (word in value.trim().split(memberSeparator)) {
        val number = word.toIntOrNull() ?: return null
        if (number < 0 || word != number.toString() || !members.add(number)) return null
    }
    return members
}

/** Device observations are supplied by the host reader. Reading a schema never requests root. */
internal object CpuPolicyProjection {
    private val policy = Regex("policy(0|[1-9][0-9]*)")
    private val field = Regex("(policy(?:0|[1-9][0-9]*))_(governor|max_khz)")
    private val governor = Regex("[A-Za-z0-9_-]+")
    private val frequency = Regex("[1-9][0-9]{0,8}")
    private data class Sample(val time: Long, val schema: PluginInputs)
    private data class Observation(var reader: Reader? = null, var sample: Sample? = null)
    internal var elapsedMillis: () -> Long = SystemClock::elapsedRealtime
    private val observations = mutableMapOf<String, Observation>()

    fun reserved(id: String) = field.matches(id)
    fun validPolicyId(id: String) = policy.matches(id) && id.removePrefix("policy").toIntOrNull() != null

    fun savedChoice(schema: PluginInputs?, saved: Map<String, Any>, id: String): Any? =
        saved[id] ?: "system".takeIf { schema?.cpuPolicies == true && reserved(id) }

    fun validStored(id: String, value: Any?): Boolean {
        val key = field.matchEntire(id) ?: return false
        if (value !is String || !validPolicyId(key.groupValues[1])) return false
        return value == "system" || when (key.groupValues[2]) {
            "governor" -> governor.matches(value)
            else -> frequency.matches(value)
        }
    }

    fun project(base: PluginInputs, lines: List<String>): PluginInputs {
        require(base.cpuPolicies)
        val groups = mutableListOf<PluginInputGroup>()
        val inputs = mutableListOf<PluginInput>()
        for ((id, observedMembers, row) in cpuPolicyRows(lines, 'P')) {
            val members = observedMembers.toSortedSet()
            groups += PluginInputGroup(id, "CPUs " + members.joinToString(", "), members)
            fun add(suffix: String, label: String, values: List<String>) {
                if (values.isEmpty()) return
                val options = listOf(PluginInputOption("system", "System setting")) + values.distinct().map {
                    PluginInputOption(it, if (suffix == "governor") it else
                        BigDecimal(it).movePointLeft(3).stripTrailingZeros().toPlainString() + " MHz")
                }
                inputs += PluginInput(id + "_" + suffix, label, PluginInputType.CHOICE, id, "system",
                    null, null, null, options, "grid")
            }
            val govs = row[4].trim().split(Regex("\\s+"))
            if (row[8] == "1" && row[10] in govs && govs.all(governor::matches))
                add("governor", "Frequency governor", govs.filter { it != "system" })
            val low = row[6].toIntOrNull()
            val high = row[7].toIntOrNull()
            val table = row[5].trim().split(Regex("\\s+"))
            if (row[9] == "1" && low != null && low > 0 && high != null && table.all(frequency::matches))
                add("max_khz", "Maximum frequency", table.map(String::toInt).filter { it in low..high }.sorted().map(Int::toString))
        }
        return base.copy(groups = base.groups + groups.sortedBy { it.id.removePrefix("policy").toInt() },
            inputs = base.inputs + inputs)
    }

    fun matchesFastMembership(schema: PluginInputs, rows: List<String>): Boolean {
        val expected = schema.groups.filter { policy.matches(it.id) }.associate { it.id to it.cpuMembers }
        return expected == cpuPolicyRows(rows, 'S').associate { it.id to it.members }
    }

    @Synchronized fun openReader(plugin: InstalledPlugin): Reader {
        require(plugin.manifest.ui?.cpuPolicies == true)
        observations.values.removeAll { it.reader == null && it.sample?.let(::expired) != false }
        return Reader(plugin.installationId).also {
            observations.getOrPut(plugin.installationId) { Observation() }.reader = it
        }
    }

    internal class Reader(private val installationId: String) : AutoCloseable {
        private fun current(): Observation? = observations[installationId]?.takeIf { it.reader === this }

        fun publish(schema: PluginInputs) = synchronized(CpuPolicyProjection) {
            require(schema.cpuPolicies)
            current()?.sample = Sample(elapsedMillis(), schema)
        }

        fun invalidate() = synchronized(CpuPolicyProjection) {
            current()?.sample = null
        }

        override fun close() {
            synchronized(CpuPolicyProjection) {
                val observation = current() ?: return
                if (observation.sample == null) observations.remove(installationId)
                else observation.reader = null
            }
        }
    }

    @Synchronized fun observedSchema(plugin: InstalledPlugin): PluginInputs? =
        observations[plugin.installationId]?.sample?.takeUnless(::expired)?.schema

    // A stopped or stalled reader's last confirmed sample still expires on schedule.
    private fun expired(sample: Sample) = elapsedMillis() - sample.time !in 0L until 10_000L

    @Synchronized fun effectiveSchema(plugin: InstalledPlugin): PluginInputs? {
        val base = plugin.manifest.ui ?: return null
        if (!base.cpuPolicies) return base
        return observedSchema(plugin) ?: base
    }
}
