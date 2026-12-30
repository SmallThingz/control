package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class TunnelPollMetricsTest {
    private val metric = "commands_poll_last_successful_timestamp_seconds"
    private fun recent(text: String) = hasRecentTunnelPoll(text.byteInputStream(), 1_000.0)

    @Test fun findsLateLabeledSampleAfterLongLine() {
        val prefix = "# HELP " + "x".repeat(300 * 1024) + "\n"
        assertTrue(recent(prefix + "$metric{worker=\"one\"} 999\n"))
    }

    @Test fun preservesAgeBoundsAndAcceptsFinalLineAtEof() {
        assertTrue(recent("$metric 820"))
        assertTrue(recent("$metric 1030\r\n"))
        assertFalse(recent("$metric 819\n$metric 1031\n"))
        assertTrue(recent("$metric invalid\n$metric 0\n$metric 1000\n"))
    }

    @Test fun ignoresIncompleteSampleAtScanLimit() {
        val limit = 4 * 1024 * 1024
        val partial = "$metric 1000"
        val body = "#".repeat(limit - partial.length - 1) + "\n" + partial + "00\n"
        val input = body.byteInputStream()
        assertFalse(hasRecentTunnelPoll(input, 1_000.0))
        assertEquals(3, input.available())
    }

    @Test fun ignoresOversizedMetricLineAndContinuesWithNextSample() {
        val line = "$metric{label=\"" + "x".repeat(20 * 1024) + "\"} 1000\n"
        assertFalse(recent(line))
        assertTrue(recent(line + "$metric 1000\n"))
    }

    @Test fun connectorScratchReusesReadBufferWithoutLeakingOldSamples() {
        val scratch = TunnelPollScratch()
        val line = scratch.line
        val buffers = mutableListOf<ByteArray>()
        fun source(text: String) = object : ByteArrayInputStream(text.toByteArray()) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                buffers.add(bytes)
                return super.read(bytes, offset, minOf(length, 7))
            }
        }
        // Original per-scan allocation behavior in the independent default path.
        assertTrue(hasRecentTunnelPoll(source("$metric 1000\n"), 1_000.0))
        val first = buffers.first();buffers.clear()
        assertTrue(hasRecentTunnelPoll(source("$metric 1000\n"), 1_000.0))
        assertNotSame(first, buffers.first());buffers.clear()
        // Real repeated reads into the exact retained owner buffer; prior valid
        // timestamps, skipped overlong labels and interrupted parses cannot leak.
        assertTrue(hasRecentTunnelPoll(source("$metric 1000\n"), 1_000.0, scratch))
        assertFalse(hasRecentTunnelPoll(source("$metric 819\n"), 1_000.0, scratch))
        assertFalse(hasRecentTunnelPoll(source("$metric"), 1_000.0, scratch))
        assertFalse(hasRecentTunnelPoll(source("$metric{label=\"" + "x".repeat(20 * 1024) + "\"} 1000\n"), 1_000.0, scratch))
        val interrupted = source("$metric 1000\n")
        var checks = 0
        assertFalse(hasRecentTunnelPoll(interrupted, 1_000.0, scratch) { ++checks >= 3 })
        assertTrue(hasRecentTunnelPoll(source("$metric 1030\r\n"), 1_000.0, scratch))
        assertTrue(buffers.isNotEmpty())
        buffers.forEach { assertSame(scratch.chunk, it) }
        assertSame(line, scratch.line)
        val nextOwner = TunnelPollScratch()
        assertNotSame(scratch.chunk, nextOwner.chunk)
        assertNotSame(scratch.line, nextOwner.line)
        println("ACTUAL_TUNNEL_METRICS_OWNER_SCRATCH_REUSED_NO_STALE_SAMPLE")
    }

    @Test fun deadlineStopsAStreamContinuingToMakeShortReads() {
        var reads = 0
        val input = object : ByteArrayInputStream("$metric 1000\n".toByteArray()) {
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                reads++
                return super.read(bytes, offset, minOf(length, 3))
            }
        }
        assertFalse(hasRecentTunnelPoll(input, 1_000.0) { reads >= 4 })
        assertEquals(4, reads)
    }
}
