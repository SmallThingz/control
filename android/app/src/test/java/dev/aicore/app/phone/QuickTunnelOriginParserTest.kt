package dev.aicore.app.phone

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Source-derived fixture, not captured binary output or transport qualification.
 * cloudflare/cloudflared tag 2026.10.7:
 * cmd/cloudflared/tunnel/quick_tunnel.go quickTunnelStartupLines / RunQuickTunnel;
 * cmd/cloudflared/cliutil/logger.go LogTable / asciiBox / renderBoxLine;
 * logger/create.go createFromContext / createConsoleLogger (--output json).
 */
class QuickTunnelOriginParserTest {
    private val announcement = "Your quick Tunnel has been created! Visit it at (it may take some time to be reachable):"
    private val rateLimitStatus = "quick tunnel provisioning failed with status 429"
    private val rateLimitLine = "$rateLimitStatus: [10000] Tunnelstore request failed"
    private val origin = "https://bounded-fixture.trycloudflare.com"
    private fun record(message: String) = JSONObject().put("level", "info").put("message", message).toString() + "\n"

    private fun startup(url: String): ByteArray {
        val rows = listOf(announcement, url)
        val width = rows.maxOf { it.length }
        val border = "+" + "-".repeat(width + 4) + "+"
        return (record(border) + rows.joinToString("") { record("|  " + it.padEnd(width) + "  |") } + record(border))
            .toByteArray(Charsets.UTF_8)
    }

    @Test fun pinnedUnprotectedRowsAreAcceptedAcrossEveryByteBoundary() {
        val parser = QuickTunnelOriginParser()
        startup(origin).forEach { parser.accept(byteArrayOf(it)) }
        parser.finish()
        assertEquals(origin, parser.origin)
        assertNull(parser.failure)
    }

    @Test fun statusOnly429IsRecognizedAcrossSplitReads() = assertRateLimited(rateLimitStatus)

    @Test fun provisioning429WithProviderDetailIsRecognizedAcrossSplitReads() {
        assertRateLimited(rateLimitLine)
        assertRateLimited("$rateLimitStatus: [42] other provider detail $origin")
    }

    private fun assertRateLimited(diagnostic: String) {
        for (ending in listOf("\n", "\r\n", "")) {
            val parser = QuickTunnelOriginParser()
            val output = record("Requesting new quick Tunnel on trycloudflare.com...") + diagnostic + ending
            output.toByteArray().forEach { parser.accept(byteArrayOf(it)) }
            parser.finish()
            assertEquals(diagnostic, "RATE_LIMITED", parser.failure?.name)
            assertNull(parser.origin)
        }
    }

    @Test fun unrelatedOrIncompleteDiagnosticsDoNotIdentifyRateLimiting() {
        for (line in listOf(rateLimitLine.replace("429", "503"), rateLimitLine.replace("429", "4290"),
            "unrelated $rateLimitLine", "$rateLimitStatus extra", record(rateLimitLine), rateLimitStatus.dropLast(1))) {
            val parser = QuickTunnelOriginParser()
            parser.accept((line + "\n").toByteArray())
            parser.finish()
            assertEquals(line, QuickTunnelOriginParser.Failure.NO_ORIGIN, parser.failure)
            assertNull(parser.origin)
        }
    }

    @Test fun provisioningDiagnosticAfterDiscoveryLeavesEstablishedOriginAlone() {
        val parser = QuickTunnelOriginParser()
        parser.accept(startup(origin))
        parser.accept((rateLimitLine + "\n").toByteArray())
        parser.finish()
        assertEquals(origin, parser.origin)
        assertNull(parser.failure)
    }

    @Test fun unrelatedLogUrlsCannotEstablishAnOrigin() {
        val parser = QuickTunnelOriginParser()
        parser.accept((record(origin) + record("|  $origin  |")).toByteArray())
        parser.finish()
        assertNull(parser.origin)
        assertEquals(QuickTunnelOriginParser.Failure.NO_ORIGIN, parser.failure)
    }

    @Test fun announcedNoncanonicalOriginsFailClosed() {
        for (url in listOf("http://bounded-fixture.trycloudflare.com", "$origin/", "$origin:443",
            "$origin?token=fixture", "https://user@bounded-fixture.trycloudflare.com",
            "https://BOUNDED.trycloudflare.com", "https://nested.bounded.trycloudflare.com", "$origin.invalid")) {
            val parser = QuickTunnelOriginParser()
            parser.accept(startup(url))
            assertNull(parser.origin)
            assertEquals(QuickTunnelOriginParser.Failure.INVALID_ORIGIN, parser.failure)
        }
    }

    @Test fun aSecondDifferentAnnouncementIsTerminal() {
        val parser = QuickTunnelOriginParser()
        parser.accept(startup(origin))
        parser.accept(startup("https://replacement-fixture.trycloudflare.com"))
        assertEquals(QuickTunnelOriginParser.Failure.CONFLICTING_ORIGIN, parser.failure)
        assertEquals(origin, parser.origin)
    }

    @Test fun partialFinalUrlRecordNeverEstablishesOrigin() {
        val parser = QuickTunnelOriginParser()
        parser.accept(record("|  $announcement  |").toByteArray())
        parser.accept(record("|  $origin  |").trimEnd('\n').toByteArray())
        parser.finish()
        assertNull(parser.origin)
        assertEquals(QuickTunnelOriginParser.Failure.NO_ORIGIN, parser.failure)
    }

    @Test fun discoveryAndLineBudgetsRemainBounded() {
        val longLine = QuickTunnelOriginParser()
        longLine.accept(ByteArray(QuickTunnelOriginParser.MAX_LINE_BYTES + 1) { 'x'.code.toByte() })
        assertEquals(QuickTunnelOriginParser.Failure.LINE_TOO_LONG, longLine.failure)
        val longStream = QuickTunnelOriginParser()
        longStream.accept(ByteArray(QuickTunnelOriginParser.MAX_DISCOVERY_BYTES + 1) { '\n'.code.toByte() })
        assertEquals(QuickTunnelOriginParser.Failure.OUTPUT_LIMIT, longStream.failure)
        assertNull(longStream.origin)
    }
}
