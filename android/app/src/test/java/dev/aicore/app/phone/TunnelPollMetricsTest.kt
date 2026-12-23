package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
