package app.smallthingz.injector

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal data class CpuFrame(
    val counters: Map<String, List<Long>>,
    val frequencies: List<String>,
    val choices: Map<String, Set<String>>, // Missing is unverified; an empty set is confirmed unsupported.
    val hasFrequencyMeasurement: Boolean,
) {
    val hasMeasurements get() = counters.isNotEmpty() || hasFrequencyMeasurement
}

internal class CpuMonitorReader(private val plugin: InstalledPlugin, private val useRoot: Boolean) : AutoCloseable {
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    private val observation = if (useRoot && plugin.manifest.ui?.cpuPolicies == true) {
        CpuPolicyProjection.openReader(plugin)
    } else null
    @Volatile private var child: Process? = null
    private var output: BufferedInputStream? = null
    private var nextProbe = 0L
    private var probeIdentities = emptyList<String>()
    private var cachedChoices = emptyMap<String, Set<String>>()

    // Called serially by the panel worker. close() may race launch or a blocked read.
    fun sample(): CpuFrame {
        check(!closed.get())
        val timeout = timer.schedule({ close() }, 3, TimeUnit.SECONDS)
        try {
            if (child == null) {
                val token = UUID.fromString(plugin.stateDirectory.name).toString()
                val script = SCRIPT.replace("@DYNAMIC@", if (plugin.manifest.ui?.cpuPolicies == true) "1" else "0").replace("@TOKEN@", token).replace("@ROOT@", if (useRoot) "1" else "0")
                val command = if (useRoot) listOf("su", "-c", "test \"\$(id -u)\" = 0 || exit 1\n$script")
                    else listOf("/system/bin/sh", "-c", script)
                val process = ProcessBuilder(command).redirectError(File("/dev/null")).start()
                child = process
                if (closed.get()) {
                    process.destroyForcibly()
                    throw IOException("CPU reader closed")
                }
                output = process.inputStream.buffered()
            }
            val process = checkNotNull(child)
            val now = android.os.SystemClock.elapsedRealtime()
            val probe = now >= nextProbe
            process.outputStream.apply {
                write(if (probe) 'P'.code else 'S'.code)
                write(10)
                flush()
            }
            val schema = requireNotNull(plugin.manifest.ui)
            val lines = readFrame(checkNotNull(output))
            val identities = lines.filter { it.startsWith("I|") }
            if (probe) probeIdentities = identities
            if (!probe && observation != null) {
                val last = CpuPolicyProjection.observedSchema(plugin)
                if (last == null || identities != probeIdentities || !CpuPolicyProjection.matchesFastMembership(last, lines)) {
                    observation.invalidate()
                    nextProbe = 0
                }
            }
            val effective = if (schema.cpuPolicies && probe) CpuPolicyProjection.project(schema, lines)
                else CpuPolicyProjection.effectiveSchema(plugin) ?: schema
            val frame = decode(lines, effective, cachedChoices)
            if (probe) observation?.publish(effective)
            cachedChoices = frame.choices
            if (probe) nextProbe = now + 5000
            return frame
        } catch (failure: Exception) {
            observation?.invalidate()
            throw failure
        } finally {
            timeout.cancel(false)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        observation?.close()
        timer.execute {
            try { child?.destroyForcibly() } finally { timer.shutdownNow() }
        }
    }

    companion object {
        internal fun readFrame(input: InputStream): List<String> {
            val lines = mutableListOf<String>()
            val line = ByteArrayOutputStream()
            repeat(262144) {
                val byte = input.read()
                if (byte < 0) throw IOException("Incomplete CPU frame")
                if (byte == 10) {
                    val text = line.toString("UTF-8")
                    if (text == "END") return lines
                    lines += text
                    line.reset()
                } else {
                    if (line.size() >= 16384) throw IOException("CPU frame line too long")
                    line.write(byte)
                }
            }
            throw IOException("CPU frame too large")
        }

        internal fun decode(lines: List<String>, schema: PluginInputs, cached: Map<String, Set<String>> = emptyMap()): CpuFrame {
            val choices = mutableMapOf<String, Set<String>>()
            val frequencies = mutableListOf<String>()
            var hasFrequencyMeasurement = false
            for ((id, members, row) in cpuPolicyRows(lines, 'P') + cpuPolicyRows(lines, 'S')) {
                val fast = row[0] == "S"
                val current = row[3].toLongOrNull()?.takeIf { it > 0 }
                if (current != null) hasFrequencyMeasurement = true
                frequencies += "CPU ${members.joinToString(", ")} · " + (current?.let { "${it / 1000} MHz" } ?: "Frequency unavailable")
                val group = schema.groups.find { it.id == id && it.cpuMembers == members } ?: continue
                if (fast) {
                    for (input in schema.inputs.filter { it.group == group.id }) {
                        cached[input.id]?.let { choices[input.id] = it }
                    }
                    continue
                }
                val governors = row[4].trim().split(Regex("\\s+")).filter(String::isNotEmpty)
                val low = row[6].toLongOrNull()?.takeIf { it > 0 }
                val high = row[7].toLongOrNull()?.takeIf { it > 0 }
                val table = row[5].trim().split(Regex("\\s+")).map { it.toLongOrNull()?.takeIf { n -> n > 0 } }
                val steps = if (low != null && high != null && table.none { it == null }) {
                    table.filterNotNull().filter { it in low..high }.map(Long::toString)
                } else null
                for (input in schema.inputs.filter { it.group == group.id }) {
                    val allowed = when (input.id) {
                        "${id}_governor" -> when {
                            row[8] == "0" -> emptyList()
                            row[8] == "1" && row[10] in governors -> governors
                            else -> continue
                        }
                        "${id}_max_khz" -> when {
                            row[9] == "0" -> emptyList()
                            row[9] == "1" && steps != null -> steps
                            else -> continue
                        }
                        else -> continue
                    }
                    choices[input.id] = input.options.map { it.value }.intersect(allowed.toSet()) - "system"
                }
            }
            val stat = lines.filter { it.startsWith("cpu") }.joinToString("\n")
            val frame = CpuFrame(CpuTelemetry.counters(stat), frequencies, choices, hasFrequencyMeasurement)
            if (!frame.hasMeasurements && choices.isEmpty()) throw IOException("Empty CPU frame")
            return frame
        }

        internal val SCRIPT = """
            boot=${'$'}(cat /proc/sys/kernel/random/boot_id)
            journal=/data/local/injector-@TOKEN@/state/cpu-${'$'}boot
            read_node() { IFS= read -r value < "${'$'}dir/${'$'}1" && printf %s "${'$'}value"; }
            access() {
                if [ ! -f "${'$'}dir/${'$'}1" ] || [ -L "${'$'}dir/${'$'}1" ]; then printf '?'; return; fi
                mode=${'$'}(stat -c %a "${'$'}dir/${'$'}1") || { printf '?'; return; }
                case "${'$'}mode" in
                    *[2367][0-7][0-7])
                        if [ -w "${'$'}dir/${'$'}1" ]; then printf 1
                        elif [ @ROOT@ = 1 ]; then printf 0
                        else printf '?'; fi;;
                    *[0145][0-7][0-7]) printf 0;;
                    *) printf '?';;
                esac
            }
            identity() {
                [ -d "${'$'}dir" ] && [ ! -L "${'$'}dir" ] || return 1
                stat -c '%d@%i' "${'$'}dir"
            }
            # Compare numerically sorted, canonical CPU IDs to Pauli's PolicyKey format.
            cpu_identity() {
                awk -v related="${'$'}members" -v affected="${'$'}online" 'BEGIN {
                    n=split(related,a); m=split(affected,b)
                    if (!n || !m) exit 1
                    for (i=1;i<=n;i++) {
                        if (a[i] !~ /^(0|[1-9][0-9]*)${'$'}/ || seen[a[i]]++) exit 1
                        for (j=i;j>1 && a[j-1]+0>a[j]+0;j--) { t=a[j];a[j]=a[j-1];a[j-1]=t }
                    }
                    for (i=1;i<=m;i++) if (!(b[i] in seen) || used[b[i]]++) exit 1
                    for (i=1;i<=n;i++) printf "%s%s",i==1?"":",",a[i]
                }'
            }
            while IFS= read -r request; do
                while IFS= read -r line; do
                    case "${'$'}line" in cpu*) printf '%s\n' "${'$'}line";; *) break;; esac
                done < /proc/stat
                for dir in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do
                    [ -d "${'$'}dir" ] || continue
                    id=${'$'}{dir##*/}
                    dir_key=
                    if [ "@DYNAMIC@" = 1 ]; then dir_key=${'$'}(identity); fi
                    members=; current=
                    IFS= read -r members < "${'$'}dir/related_cpus" || continue
                    IFS= read -r current < "${'$'}dir/cpuinfo_cur_freq" || IFS= read -r current < "${'$'}dir/scaling_cur_freq"
                    driver=; online=
                    if [ "@DYNAMIC@" = 1 ]; then
                        driver=${'$'}(read_node scaling_driver)
                        online=${'$'}(read_node affected_cpus)
                        printf 'I|%s|%s|%s|%s|%s\n' "${'$'}id" "${'$'}driver" "${'$'}dir_key" "${'$'}members" "${'$'}online"
                    fi
                    if [ "${'$'}request" = S ]; then
                        printf 'S|%s|%s|%s\n' "${'$'}id" "${'$'}members" "${'$'}current"
                        continue
                    fi
                    governors=${'$'}(read_node scaling_available_governors)
                    governor=${'$'}(read_node scaling_governor)
                    restore=${'$'}governor
                    table=${'$'}(read_node scaling_available_frequencies)
                    low=${'$'}(read_node scaling_min_freq)
                    cap=${'$'}(read_node scaling_max_freq)
                    hardware=${'$'}(read_node cpuinfo_max_freq)
                    high=${'$'}cap
                    policy_key=${'$'}id
                    if [ "@DYNAMIC@" = 1 ]; then
                        sorted=${'$'}(cpu_identity) || sorted=
                        case "${'$'}driver" in ''|*[!A-Za-z0-9_-]*) sorted=;; esac
                        policy_key=${'$'}id@${'$'}driver@${'$'}dir_key@${'$'}sorted
                    fi
                    g=?; f=?
                    if [ -n "${'$'}boot" ] && [ ! -e "${'$'}journal/pending" ]; then
                        g=${'$'}(access scaling_governor)
                        f=${'$'}(access scaling_max_freq)
                        if [ -e "${'$'}journal/active" ]; then
                            if [ -f "${'$'}journal/active" ] && [ ! -L "${'$'}journal/active" ] && [ -r "${'$'}journal/active" ]; then
                                while read -r policy attr original applied more; do
                                    if [ "@DYNAMIC@" = 1 ]; then
                                        [ "${'$'}{policy%%@*}" = "${'$'}id" ] || continue
                                        case "${'$'}policy:${'$'}sorted" in
                                            policy0:0,1,2,3|policy4:4,5,6|policy7:7) ;;
                                            *) if [ "${'$'}policy" != "${'$'}policy_key" ]; then
                                                g=?; f=?
                                                continue
                                            fi;;
                                        esac
                                    else
                                        [ "${'$'}policy" = "${'$'}id" ] || continue
                                    fi
                                    case ${'$'}attr in
                                        scaling_max_freq) high=${'$'}original; [ "${'$'}cap" = "${'$'}applied" ] || f=?;;
                                        scaling_governor) restore=${'$'}original; [ "${'$'}governor" = "${'$'}applied" ] || g=?;;
                                    esac
                                done < "${'$'}journal/active"
                            else g=?; f=?; fi
                        fi
                    fi
                    case "${'$'}low:${'$'}cap:${'$'}high:${'$'}hardware" in *[!0-9:]*|:*|*::*|*:) f=?;; esac
                    if [ "${'$'}f" != "?" ]; then
                        [ "${'$'}high" -le "${'$'}hardware" ] || high=${'$'}hardware
                        [ "${'$'}cap" -ge "${'$'}low" ] && [ "${'$'}cap" -le "${'$'}hardware" ] || f=?
                    fi
                    if [ "${'$'}f" = 1 ]; then
                        live_low=${'$'}(read_node scaling_min_freq)
                        case "${'$'}live_low" in ''|*[!0-9]*) f=?;; esac
                        [ "${'$'}cap" = "${'$'}(read_node scaling_max_freq)" ] || f=?
                        if [ "${'$'}f" = 1 ] && [ "${'$'}live_low" -gt "${'$'}low" ]; then low=${'$'}live_low; fi
                        [ "${'$'}cap" -ge "${'$'}low" ] || f=?
                    fi
                    case " ${'$'}governors " in *" ${'$'}governor "*) ;; *) g=?;; esac
                    if [ "@DYNAMIC@" = 1 ]; then
                        if [ -z "${'$'}sorted" ] || [ -z "${'$'}dir_key" ] || [ "${'$'}dir_key" != "${'$'}(identity)" ] ||
                            [ "${'$'}driver" != "${'$'}(read_node scaling_driver)" ] || [ "${'$'}online" != "${'$'}(read_node affected_cpus)" ] ||
                            [ "${'$'}members" != "${'$'}(read_node related_cpus)" ]; then g=?; f=?; fi
                    fi
                    printf 'P|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s\n' "${'$'}id" "${'$'}members" "${'$'}current" "${'$'}governors" "${'$'}table" "${'$'}low" "${'$'}high" "${'$'}g" "${'$'}f" "${'$'}restore"
                done
                echo END
            done
        """.trimIndent()
    }
}
