package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
