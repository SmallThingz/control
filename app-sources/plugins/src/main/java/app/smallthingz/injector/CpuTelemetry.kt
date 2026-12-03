package app.smallthingz.injector

internal object CpuTelemetry {
    private val cpu = Regex("cpu[0-9]*")
    private val space = Regex("\\s+")

    fun counters(stat: String): Map<String, List<Long>> = buildMap {
        for (line in stat.lineSequence()) {
            val fields = line.trim().split(space)
            if (!cpu.matches(fields.first()) || fields.size < 5) continue
            // guest and guest_nice are already included in user and nice.
            val ticks = fields.drop(1).take(8).map { it.toLongOrNull() ?: -1L }
            if (ticks.all { it >= 0 }) put(fields.first(), ticks)
        }
    }

    fun usage(before: Map<String, List<Long>>, after: Map<String, List<Long>>): Map<String, Float> = buildMap {
        for ((name, ticks) in after) {
            val previous = before[name] ?: continue
            if (ticks.size != previous.size) continue
            val delta = ticks.zip(previous) { a, b -> a - b }
            if (delta.any { it < 0 }) continue
            val total = delta.sumOf { it.toDouble() }
            if (total > 0) {
                val idle = delta[3].toDouble() + (delta.getOrNull(4) ?: 0)
                put(name, ((total - idle) / total).toFloat())
            }
        }
    }
}

internal fun cpuSamplingRequested(foreground: Boolean, visible: Boolean, sampleCollapsed: Boolean, closed: Boolean) =
    foreground && !closed && (visible || sampleCollapsed)

/** Measured values only. The renderer holds the last level between observations in a live session. */
internal class CpuHistory {
    data class Point(val time: Long, val values: Map<String, Float>, val connected: Boolean, var stoppedAt: Long? = null)
    val points = ArrayDeque<Point>()
    private var continuous = false

    fun interrupt(time: Long = points.lastOrNull()?.time ?: 0) {
        if (continuous) points.lastOrNull()?.stoppedAt = time
        continuous = false
    }

    fun append(time: Long, values: Map<String, Float>) {
        while (points.isNotEmpty() && time - points.first().time > WINDOW_MS) points.removeFirst()
        if (values.isEmpty()) return
        val previous = points.lastOrNull()
        if (previous != null && time <= previous.time) return
        val connected = continuous && previous != null
        if (points.size >= 64) points.removeFirst()
        points.addLast(Point(time, values, connected))
        continuous = true
    }

    /** Construct one display trace when the data changes. A missing core can resume in the same session. */
    fun spans(cpu: String): List<CpuVisualSpan> = buildList {
        var active: CpuVisualSpan? = null
        for (point in points) {
            if (!point.connected) active = null
            val measured = point.values[cpu]
            if (measured != null) {
                val previous = active
                val target = measured.coerceIn(0f, 1f)
                val from = previous?.valueAt(point.time) ?: target
                previous?.end = point.time
                active = CpuVisualSpan(point.time, from, target).also { add(it) }
            }
            point.stoppedAt?.let { stop ->
                active?.end = stop
                active = null
            }
        }
    }

    fun needsAnimation(now: Long, visible: Boolean): Boolean =
        visible && points.isNotEmpty() && now - points.last().time < WINDOW_MS

    companion object {
        const val WINDOW_MS = 30_000L
        fun position(time: Long, now: Long) = 1f - (now - time).toFloat() / WINDOW_MS
        private val installations = LinkedHashMap<String, CpuHistory>(8, 0.75f, true)

        fun forInstallation(id: String): CpuHistory = installations.getOrPut(id) {
            if (installations.size >= 8) installations.remove(installations.keys.first())
            CpuHistory()
        }
    }
}

/** Visual-only smoothstep cubic. A zero-order hold extends the trace once the reveal finishes. */
internal class CpuVisualSpan(val start: Long, val from: Float, val target: Float) {
    var end: Long = start + CpuHistory.WINDOW_MS
    val curveEnd: Long get() = minOf(start + REVEAL_MS, end)
    fun progressAt(time: Long) = ((time - start).toFloat() / REVEAL_MS).coerceIn(0f, 1f)

    fun valueAt(time: Long): Float {
        val u = progressAt(time)
        return (from + (target - from) * u * u * (3f - 2f * u)).coerceIn(0f, 1f)
    }

    // Second control point of the cubic prefix ending at curveEnd (de Casteljau subdivision).
    fun secondControl(): Float {
        val u = progressAt(curveEnd)
        return from + (target - from) * u * u
    }

    companion object { const val REVEAL_MS = 360L }
}
