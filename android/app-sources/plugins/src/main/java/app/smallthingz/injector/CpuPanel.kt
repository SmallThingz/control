package app.smallthingz.injector

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import smallthingz.ui.injector.InjectPathChartPainter
import smallthingz.ui.text.NativeTypographyRole.BODY_SMALL
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.roundToInt

internal class CpuPanel(
    context: Context,
    ui: InjectorAppearance,
    private val plugin: InstalledPlugin,
    private val rootAuthorized: () -> Boolean,
    private val onChoicesChanged: (Map<String, Set<String>>) -> Unit,
) : AutoCloseable {
    companion object {
        fun hasKnownRootGrant(context: Context): Boolean = CapabilityAccess.overview(context).any {
            it.capability == Capability.ROOT && it.state == CapabilityState.GRANTED
        }
    }

    val view = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val status = ui.paragraph("", BODY_SMALL)
    private val policies = ui.paragraph("", BODY_SMALL).apply { visibility = View.GONE }
    private val graph = CpuGraph(context, ui.scheme.primary, CpuHistory.forInstallation(plugin.installationId))
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var job: Future<*>? = null
    private var previous = emptyMap<String, List<Long>>()
    private var generation = 0L
    private var active = false
    private var closed = false
    private var reader: CpuMonitorReader? = null
    private var choices = emptyMap<String, Set<String>>()
    private var lastSchema: PluginInputs? = null
    private var latestFrame: CpuFrame? = null
    private var latestTotal: Float? = null
    private var retryPending = false
    private var mayReadRoot = false
    private var readerProven = false
    private var failed = false
    private var running = false
    private val sample = Runnable { sample() }

    init {
        view.addView(status)
        view.addView(graph, LinearLayout.LayoutParams(-1, (100 * context.resources.displayMetrics.density).roundToInt()))
        view.addView(policies)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = update()
            override fun onViewDetachedFromWindow(v: View) = stop()
        })
    }

    fun setActive(value: Boolean) {
        if (active != value) failed = false
        active = value
        update()
    }

    fun retryIfFailed() {
        if (failed) restart()
    }

    fun restart() {
        if (!active || closed) return
        stop()
        failed = false
        update()
    }

    private fun update() {
        if (!active || !view.isAttachedToWindow || closed) {
            stop()
        } else if (!running && !failed) {
            running = true
            status.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            status.setText("Measuring CPU usage…")
            policies.visibility = View.GONE
            graph.begin()
            retryPending = false
            readerProven = false
            mayReadRoot = plugin.manifest.backend == "root"
            sample()
        }
    }

    private fun stop(clearChoices: Boolean = true) {
        running = false
        latestFrame = null
        graph.interrupt()
        generation++
        main.removeCallbacks(sample)
        reader?.close()
        reader = null
        job?.cancel(true)
        if (clearChoices) publishChoices(emptyMap())
        previous = emptyMap()
    }

    private fun publishChoices(value: Map<String, Set<String>>) {
        val projected = if (plugin.manifest.ui?.cpuPolicies == true) CpuPolicyProjection.effectiveSchema(plugin) else null
        if (choices != value || lastSchema != projected) {
            lastSchema = projected
            choices = value
            if (!closed) onChoicesChanged(value)
        }
    }

    private fun sample() {
        val token = generation
        val session = reader
        if (session == null) {
            val checkRoot = mayReadRoot
            job = worker.submit {
                val authorized = checkRoot && runCatching(rootAuthorized).getOrDefault(false)
                main.post {
                    if (!running || token != generation) return@post
                    mayReadRoot = authorized
                    reader = CpuMonitorReader(plugin, authorized)
                    sample()
                }
            }
            return
        }
        job = worker.submit {
            val frame = try { session.sample() } catch (_: Exception) { null }
            val measuredAt = SystemClock.elapsedRealtime()
            main.post {
                if (!running || token != generation) return@post
                if (frame != null) publishChoices(frame.choices)
                if (frame == null || !frame.hasMeasurements) {
                    if (!retryPending) {
                        retryPending = true
                        latestFrame = null
                        latestTotal = null
                        graph.append(measuredAt, emptyMap())
                        if (policies.visibility == View.VISIBLE) policies.visibility = View.INVISIBLE
                        status.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        status.setText("CPU monitor retrying…")
                        if (frame == null) {
                            // An exception can leave the stream closed or out of sync.
                            // A failed initial launch must never trigger another privileged launch.
                            mayReadRoot = mayReadRoot && readerProven
                            readerProven = false
                            session.close()
                            reader = null
                            publishChoices(emptyMap())
                        }
                        main.postDelayed(sample, 500)
                        return@post
                    }
                    failed = true
                    stop(clearChoices = frame == null)
                    status.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    graph.visibility = View.GONE
                    status.setText("CPU monitor unavailable · reopen to retry")
                    policies.visibility = View.GONE
                    return@post
                }
                retryPending = false
                readerProven = true
                val counters = frame.counters
                val usage = CpuTelemetry.usage(previous, counters)
                previous = counters
                val total = usage["cpu"]
                latestFrame = frame
                latestTotal = total
                if (view.isShown) showLatest()
                graph.append(measuredAt, usage)
                main.postDelayed(sample, 500)
            }
        }
    }

    fun showLatest() {
        val frame = latestFrame ?: return
        val total = latestTotal
        status.importantForAccessibility = if (total == null) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        status.setText(when {
            total != null -> "CPU usage · ${(total * 100).roundToInt()}%"
            "cpu" !in frame.counters -> "CPU usage unavailable"
            else -> "Measuring CPU usage…"
        })
        policies.setText(frame.frequencies.joinToString("\n").ifEmpty { "CPU policy frequencies unavailable" })
        policies.visibility = View.VISIBLE
    }

    override fun close() {
        closed = true
        stop()
        worker.shutdownNow()
    }
}

private class CpuGraph(context: Context, ink: Int, private val history: CpuHistory) : View(context) {
    private val painter = InjectPathChartPainter(ink, resources.displayMetrics.density)

    init { visibility = if (history.points.isEmpty()) GONE else VISIBLE }

    private val paths = linkedMapOf<String, Path>()
    private var origin = 0L
    private var dirty = true
    private var sampling = false
    private var measured = emptyMap<String, Float>()

    fun begin() {
        sampling = true
        dirty = true
        visibility = if (history.points.isEmpty()) GONE else VISIBLE
        invalidate()
    }

    fun interrupt() {
        sampling = false
        history.interrupt(SystemClock.elapsedRealtime())
        measured = emptyMap()
        describe(measured)
        dirty = true
        invalidate()
    }

    fun append(time: Long, values: Map<String, Float>) {
        sampling = true
        history.append(time, values)
        measured = values
        dirty = true
        visibility = if (history.points.isEmpty()) GONE else VISIBLE
        if (!isShown) return
        describe(values)
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            describe(measured)
            invalidate()
        }
    }

    private fun describe(values: Map<String, Float>) {
        importantForAccessibility = if (values.isEmpty()) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = values.entries.joinToString(", ") { (cpu, fraction) ->
            val label = if (cpu == "cpu") "Total CPU usage" else "CPU " + cpu.removePrefix("cpu")
            "$label ${(fraction * 100).roundToInt()}%"
        }.ifEmpty { null }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { dirty = true }

    private fun rebuildPaths() {
        dirty = false
        paths.clear()
        origin = history.points.lastOrNull()?.time ?: return
        fun x(time: Long) = width * ((time - origin).toFloat() / CpuHistory.WINDOW_MS)
        fun y(value: Float) = height * (1f - value)
        val cpus = history.points.flatMapTo(linkedSetOf()) { it.values.keys }
        // Paint the aggregate last so it stays legible over the individual cores.
        for (cpu in cpus.sortedBy { it == "cpu" }) {
            val path = Path()
            for (span in history.spans(cpu)) {
                val left = x(span.start)
                val right = x(span.curveEnd)
                val third = (right - left) / 3f
                val endY = y(span.valueAt(span.curveEnd))
                path.moveTo(left, y(span.from))
                path.cubicTo(left + third, y(span.from), right - third, y(span.secondControl()), right, endY)
                if (span.end > span.curveEnd) path.lineTo(x(span.end), endY)
            }
            paths[cpu] = path
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!sampling || windowVisibility != VISIBLE || !isShown) return
        super.onDraw(canvas)
        painter.drawGrid(canvas, width, height)
        val now = SystemClock.elapsedRealtime()
        if (dirty) rebuildPaths()
        // The right edge is "now". Future portions of each curve enter as elapsed time advances.
        painter.drawPaths(canvas, width, height, paths, width * CpuHistory.position(origin, now)) { it == "cpu" }
        if (history.needsAnimation(now, isShown)) postInvalidateOnAnimation()
    }
}

internal fun allowCpuMonitorRoot(state: CapabilityState, hasPriorProof: () -> Boolean): Boolean = when (state) {
    CapabilityState.GRANTED -> true
    CapabilityState.UNKNOWN -> hasPriorProof()
    else -> false
}

/** Enabled state can arrive before its receipt. Wait for the matching confirmation to restart. */
internal class CpuMonitorEnableTransition(initiallyEnabled: Boolean) {
    private var enabled = initiallyEnabled
    private var awaitingEnable = !initiallyEnabled
    private var baselineRevision = 0L

    fun update(enabled: Boolean, receipt: PluginReceipt?): Boolean {
        val disabled = this.enabled && !enabled
        this.enabled = enabled
        if (!enabled) {
            awaitingEnable = true
            baselineRevision = maxOf(baselineRevision, receipt?.revision ?: 0)
            return disabled
        }
        if (receipt?.event != "enable") return false
        if (receipt.status == "running" || receipt.status == "waiting") {
            awaitingEnable = true
            baselineRevision = maxOf(baselineRevision, receipt.revision)
        }
        if (!awaitingEnable || receipt.status != "success" || receipt.revision <= baselineRevision) return false
        awaitingEnable = false
        baselineRevision = receipt.revision
        return true
    }
}
