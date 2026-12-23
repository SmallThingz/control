package dev.aicore.app.phone

import dev.aicore.app.R
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class QuickCloudflareCommandTest {
    @Test fun quickTunnelSendsTheOwnedMcpAuthorityToTheOrigin() {
        for (mcpPort in listOf(1024, 23456, 65535)) {
            val origin = "http://127.0.0.1:$mcpPort"
            val args = QuickCloudflareConnector.TunnelCommand(origin).arguments(metricsPort = 43210)
            assertEquals(listOf("tunnel", "--no-autoupdate", "--loglevel", "info", "--output", "json",
                "--metrics", "127.0.0.1:43210", "--url", origin, "--http-host-header", "127.0.0.1:$mcpPort"), args)
        }
    }

    @Test fun commandRejectsForeignOrNoncanonicalLeaseOrigins() {
        for (origin in listOf("https://127.0.0.1:23456", "http://example.invalid:23456",
            "http://localhost:23456", "http://127.0.0.1@other.invalid:23456", "http://user@127.0.0.1:23456",
            "http://127.0.0.1", "http://127.0.0.1:1023", "http://127.0.0.1:65536", "http://127.0.0.1:023456",
            "http://127.0.0.1:23456/", "http://127.0.0.1:23456?x", "http://127.0.0.1:23456#x")) {
            assertThrows(origin, IllegalArgumentException::class.java) { QuickCloudflareConnector.TunnelCommand(origin) }
        }
    }
}

/** Exercises connector monitors with an owned in-memory process on the host JVM. */
class QuickCloudflareConnectorOwnershipTest {
    private class OwnedProcess(private val input: InputStream = ByteArrayInputStream(byteArrayOf())) : Process() {
        @Volatile var alive = true
        var allowTermination = true
        var destroyCalls = 0
        var streamFailure: Throwable? = null
        private val error = ByteArrayInputStream(byteArrayOf())
        private val output = ByteArrayOutputStream()
        override fun getInputStream(): InputStream {
            streamFailure?.let { throw it }
            return input
        }
        override fun getErrorStream() = error
        override fun getOutputStream() = output
        override fun isAlive() = alive
        override fun waitFor(): Int = exitValue()
        override fun waitFor(timeout: Long, unit: TimeUnit) = !alive
        override fun exitValue(): Int {
            check(!alive)
            return 0
        }
        override fun destroy() {
            destroyCalls++
            if (allowTermination) alive = false
        }
        override fun destroyForcibly(): Process { destroy(); return this }
    }

    private fun withDirectory(body: (File) -> Unit) {
        val directory = Files.createTempDirectory("quick-ownership-test-").toFile()
        try { body(directory) } finally { directory.deleteRecursively() }
    }

    @Test fun bufferedProvisioningFailureSurvivesBothReaderAndExitWaiterWinning() {
        val diagnostic = "quick tunnel provisioning failed with status 429: [10000] Tunnelstore request failed"
        val orderAndReadFailure = listOf(false to false, true to false, false to true, true to true)
        for ((exitFirst, readFails) in orderAndReadFailure) withDirectory { directory ->
            // The child has exited with an unterminated diagnostic still buffered in the pipe.
            val output = object : ByteArrayInputStream(diagnostic.toByteArray()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val count = super.read(buffer, offset, length)
                    if (readFails && count == -1) throw IOException("controlled pipe read failure")
                    return count
                }
            }
            val process = OwnedProcess(output).apply { alive = false }
            val events = mutableListOf<QuickCloudflareConnector.Event>()
            val monitors = mutableMapOf<String, Thread>()
            val child = QuickCloudflareConnector.launchOwned(directory, 23456, 7,
                { _, event -> synchronized(events) { events.add(event) } }, spawn = { process },
                startMonitor = { monitors[it.name] = it })
            val reader = monitors.getValue("control-quick-output")
            val waiter = monitors.getValue("control-quick-exit")
            try {
                val first = if (exitFirst) waiter else reader
                val second = if (exitFirst) reader else waiter
                first.start()
                first.join(2000)
                assertFalse(first.isAlive)
                val failure = events.filterIsInstance<QuickCloudflareConnector.Event.Failed>().single()
                assertSame(child, failure.child)
                val expected = when {
                    exitFirst -> QuickCloudflareConnector.Failure.PROCESS_EXITED
                    readFails -> QuickCloudflareConnector.Failure.OUTPUT_READ_FAILED
                    else -> QuickCloudflareConnector.Failure.RATE_LIMITED
                }
                assertEquals(expected, failure.reason)

                second.start()
                assertTrue(child.rateLimitedAfterExitDrain())
                child.closeOutput()
                assertTrue(child.terminateAndReap(2000))
                assertEquals(2, events.size)
                assertSame(failure, events.filterIsInstance<QuickCloudflareConnector.Event.Failed>().single())
                assertSame(child, events.filterIsInstance<QuickCloudflareConnector.Event.RateLimited>().single().child)
                assertFalse(directory.exists())
            } finally {
                child.terminateAndReap(2000)
            }
        }
    }

    @Test fun monitorConstructionErrorNeverSpawnsAChild() {
        for (failAt in 1..2) withDirectory { directory ->
            val injected = OutOfMemoryError("controlled monitor construction failure")
            val monitors = mutableListOf<Thread>()
            var constructions = 0
            var spawns = 0
            assertThrows(IllegalStateException::class.java) {
                QuickCloudflareConnector.launchOwned(directory, 23456, 7, { _, _ -> fail("no child event") },
                    spawn = { spawns++; OwnedProcess() },
                    createMonitor = { task, name ->
                        constructions++
                        if (constructions == failAt) throw injected
                        Thread(task, name).also { monitors.add(it) }
                    })
            }
            assertEquals(0, spawns)
            assertTrue(monitors.all { it.state == Thread.State.NEW })
            assertFalse(directory.exists())
        }
    }

    @Test fun spawnErrorCleansEmptyDirectoryWithoutStartingMonitors() = withDirectory { directory ->
        val injected = OutOfMemoryError("controlled spawn failure")
        var starts = 0
        assertThrows(IllegalStateException::class.java) {
            QuickCloudflareConnector.launchOwned(directory, 23456, 7, { _, _ -> fail("no child event") },
                spawn = { throw injected }, startMonitor = { starts++ })
        }
        assertEquals(0, starts)
        assertFalse(directory.exists())
    }

    @Test fun firstMonitorStartErrorReturnsOwnerAndBlocksCleanupUntilReaped() = withDirectory { directory ->
        val injected = OutOfMemoryError("controlled monitor start failure")
        val process = OwnedProcess().apply { allowTermination = false }
        var gateClosed = false
        val failures = mutableListOf<QuickCloudflareConnector.Event.Failed>()
        val child = QuickCloudflareConnector.launchOwned(directory, 23456, 7, { ticket, event ->
            assertEquals(7L, ticket)
            gateClosed = true // Models the consumer's required synchronous captured-lease close.
            assertEquals(0, process.destroyCalls)
            failures.add(event as QuickCloudflareConnector.Event.Failed)
        }, spawn = { process }, startMonitor = { throw injected })
        assertTrue(gateClosed)
        assertSame(child, failures.single().child)
        assertEquals(QuickCloudflareConnector.Failure.MONITOR_FAILED, failures.single().reason)
        assertTrue(process.destroyCalls > 0)
        assertTrue(child.isAlive)
        // The caller MUST retain this same handle and cannot replace its child on false.
        assertFalse(child.terminateAndReap(0))
        assertTrue(directory.exists())
        process.allowTermination = true
        assertTrue(child.terminateAndReap(2000))
        assertFalse(child.isAlive)
        assertFalse(directory.exists())
        assertEquals(1, failures.size)
    }

    @Test fun secondMonitorStartErrorRetainsAlreadyStartedThreadUntilJoined() = withDirectory { directory ->
        val injected = OutOfMemoryError("controlled second start failure")
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val process = OwnedProcess()
        val monitors = mutableListOf<Thread>()
        var starts = 0
        var failedChild: QuickCloudflareConnector.Child? = null
        var child: QuickCloudflareConnector.Child? = null
        try {
            val owned = QuickCloudflareConnector.launchOwned(directory, 23456, 7, { _, event ->
                failedChild = (event as QuickCloudflareConnector.Event.Failed).child
            }, spawn = { process }, createMonitor = { _, name ->
                Thread({ entered.countDown(); release.await() }, name).apply {
                    isDaemon = true
                    monitors.add(this)
                }
            }, startMonitor = { thread ->
                starts++
                if (starts == 2) throw injected
                thread.start()
            })
            child = owned
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertSame(owned, failedChild)
            assertFalse(owned.isAlive)
            assertFalse(owned.terminateAndReap(0)) // Dead process alone is not completed cleanup.
            assertTrue(directory.exists())
            release.countDown()
            assertTrue(owned.terminateAndReap(2000))
            assertTrue(monitors.none { it.isAlive })
            assertFalse(directory.exists())
        } finally {
            release.countDown()
            child?.terminateAndReap(2000)
            monitors.forEach { it.join(2000) }
        }
    }

    @Test fun cacheCleanupFailureDoesNotBlockReaping() = withDirectory { directory ->
        var cleanupAttempts = 0
        val unavailableCache = object : File(directory.path) {
            override fun toPath(): Path {
                cleanupAttempts++
                throw IOException("controlled cache access failure")
            }
        }
        val process = OwnedProcess().apply { alive = false }
        val monitors = mutableListOf<Thread>()
        val child = QuickCloudflareConnector.launchOwned(unavailableCache, 23456, 7, { _, _ -> },
            spawn = { process }, createMonitor = { task, name ->
                Thread(task, name).also { monitors.add(it) }
            })

        assertTrue(child.terminateAndReap(2000))
        assertFalse(child.isAlive)
        assertEquals(2, monitors.size)
        assertTrue(monitors.none { it.isAlive })
        assertEquals(1, cleanupAttempts)
        assertTrue(directory.isDirectory)
    }

    @Test fun exhaustedCacheCleanupBudgetDoesNotBlockReaping() = withDirectory { directory ->
        val process = ProcessBuilder("sh", "-c", "exit 0").start()
        try {
            assertTrue(process.waitFor(2, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
        val monitors = mutableListOf<Thread>()
        val child = QuickCloudflareConnector.launchOwned(directory, 23456, 7, { _, _ -> },
            spawn = { process }, createMonitor = { task, name ->
                Thread(task, name).also { monitors.add(it) }
            })
        assertEquals(2, monitors.size)
        monitors.forEach { it.join(2000) }
        assertTrue(monitors.all { it.state == Thread.State.TERMINATED })
        assertFalse(child.isAlive)

        assertTrue(child.terminateAndReap(0))
        assertTrue(directory.isDirectory)
    }

    @Test fun streamAcquisitionErrorStillReturnsOwnedChild() = withDirectory { directory ->
        val process = OwnedProcess().apply { streamFailure = OutOfMemoryError("controlled stream failure") }
        var starts = 0
        var failure: QuickCloudflareConnector.Event.Failed? = null
        val child = QuickCloudflareConnector.launchOwned(directory, 23456, 7,
            { _, event -> failure = event as QuickCloudflareConnector.Event.Failed },
            spawn = { process }, startMonitor = { starts++ })
        assertEquals(0, starts)
        assertSame(child, failure?.child)
        assertEquals(QuickCloudflareConnector.Failure.MONITOR_FAILED, failure?.reason)
        assertTrue(child.terminateAndReap(2000))
        assertFalse(directory.exists())
    }

    @Test fun callbackErrorCannotDiscardChildOrSkipTermination() = withDirectory { directory ->
        val injected = OutOfMemoryError("controlled callback failure")
        val process = OwnedProcess()
        var callbacks = 0
        val child = QuickCloudflareConnector.launchOwned(directory, 23456, 7, { _, _ ->
            callbacks++
            throw injected
        }, spawn = { process }, startMonitor = { throw injected })
        assertEquals(1, callbacks)
        assertTrue(process.destroyCalls > 0)
        assertTrue(child.terminateAndReap(2000))
        assertFalse(directory.exists())
    }
}

class QuickLinkProgressTest {
    @Test fun failureBeforeReadyKeepsCreationFeedbackThroughStopAndReap() {
        val link = QuickLinkProgress()
        val failed = link.close(requested = false)
        assertEquals(QuickLinkPhase.CREATION_FAILED, failed)
        assertEquals(R.string.rc_cloudflare_quick_start_failed, failed.feedbackResource)
        assertFalse(link.markReady())
        // PhoneSession.stop calls stopQuick before the worker finishes retiring the listener.
        assertEquals(failed, link.close(requested = true))
        assertEquals(failed, link.close(requested = false))
    }

    @Test fun rateLimitedCreationKeepsItsFeedbackThroughCleanupAndRejectsLateReadiness() {
        val link = QuickLinkProgress()
        val limited = link.close(requested = false, rateLimited = true)
        assertEquals(QuickLinkPhase.RATE_LIMITED, limited)
        assertEquals(R.string.rc_cloudflare_quick_rate_limited, limited.feedbackResource)
        assertFalse(link.markReady())
        assertEquals(limited, link.close(requested = true))
        assertEquals(limited, link.close(requested = false))
    }

    @Test fun rateLimitEvidencePreservesExplicitStopAndPostReadyLoss() {
        val stopped = QuickLinkProgress()
        assertEquals(QuickLinkPhase.STOP_REQUESTED, stopped.close(requested = true, rateLimited = true))
        assertEquals(QuickLinkPhase.STOP_REQUESTED, stopped.close(requested = false, rateLimited = true))
        val ready = QuickLinkProgress()
        assertTrue(ready.markReady())
        assertEquals(QuickLinkPhase.CONNECTION_LOST, ready.close(requested = false, rateLimited = true))
    }

    @Test fun explicitStopStaysQuietEvenIfAChildFailureArrivesDuringCleanup() {
        for (alreadyReady in listOf(false, true)) {
            val link = QuickLinkProgress()
            if (alreadyReady) assertTrue(link.markReady())
            val stopped = link.close(requested = true)
            assertEquals(QuickLinkPhase.STOP_REQUESTED, stopped)
            assertNull(stopped.feedbackResource)
            assertFalse(link.markReady())
            assertEquals(stopped, link.close(requested = false))
        }
    }

    @Test fun lossAfterAReadyLinkKeepsDisconnectFeedback() {
        val link = QuickLinkProgress()
        assertTrue(link.markReady())
        assertTrue(link.markReady())
        val lost = link.close(requested = false)
        assertEquals(QuickLinkPhase.CONNECTION_LOST, lost)
        assertEquals(R.string.rc_diag_bridge_disconnected, lost.feedbackResource)
        assertEquals(lost, link.close(requested = true))
        assertEquals(QuickLinkPhase.CREATING, QuickLinkProgress().phase)
    }
}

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
