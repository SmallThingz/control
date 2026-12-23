package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
