package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.io.ByteArrayInputStream
import java.io.OutputStream

class PluginSessionSupervisorTest {
    private fun child(id: String, script: String): Process = ProcessBuilder("/bin/sh", "-c", script)
        .redirectErrorStream(true).apply { environment()["SID"] = id }.start()
    private val healthy = """
        while IFS=' ' read -r command nonce seq; do
          [ "§nonce" = "§SID" ] || exit 3
          case "§command" in
            HEARTBEAT)
              [ "§seq" != 1 ] || printf 'READY %s\n' "§SID"
              printf 'ACK %s %s\n' "§SID" "§seq";;
            STOP) printf 'RESTORED %s\n' "§SID"; exit 0;;
            *) exit 3;;
          esac
        done
        printf 'RESTORED %s\n' "§SID"
    """.trimIndent().replace('§', '$')
    private val timing = PluginSessionSupervisor.Timing(50, 250, 500, 1000)

    @Test fun realPipeStartupHeartbeatsAndRepeatedStopShareOneTerminal() {
        val id = UUID.randomUUID().toString()
        val supervisor = PluginSessionSupervisor(child(id, healthy), id, timing = timing)
        supervisor.ready.get(3, TimeUnit.SECONDS)
        Thread.sleep(180)
        val first = supervisor.stop()
        assertSame(first, supervisor.stop())
        val end = first.get(3, TimeUnit.SECONDS)
        assertTrue(end.summary, end.restored)
        assertTrue(end.log.contains("ACK $id 2"))
        assertEquals(0, end.code)
    }
    @Test fun cancellationBeforeAttachmentSendsStopWithoutHeartbeat() {
        val id = UUID.randomUUID().toString()
        val script = """
            IFS=' ' read -r command nonce seq
            [ "§command" = STOP ] && [ "§nonce" = "§SID" ] || exit 9
            printf 'RESTORED %s\n' "§SID"
        """.trimIndent().replace('§', '$')
        val supervisor = PluginSessionSupervisor(child(id, script), id, initiallyStopped = true, timing = timing)
        val end = supervisor.terminal.get(3, TimeUnit.SECONDS)
        assertTrue(end.summary, end.restored)
        assertFalse(end.log.contains("READY"))
        assertThrows(java.util.concurrent.ExecutionException::class.java) { supervisor.ready.get(1, TimeUnit.SECONDS) }
    }
    @Test fun ownerChannelClosureAllowsEofRestoration() {
        val id = UUID.randomUUID().toString()
        val supervisor = PluginSessionSupervisor(child(id, healthy), id, timing = timing)
        supervisor.ready.get(3, TimeUnit.SECONDS)
        supervisor.disconnect()
        assertTrue(supervisor.terminal.get(3, TimeUnit.SECONDS).restored)
    }
    @Test fun workerExitWithoutMarkerNeverMeansRestored() {
        val id = UUID.randomUUID().toString()
        val supervisor = PluginSessionSupervisor(child(id, "read line; exit 0"), id, timing = timing)
        val end = supervisor.terminal.get(3, TimeUnit.SECONDS)
        assertFalse(end.restored)
        assertTrue(end.summary.contains("without a restoration acknowledgement"))
    }
    @Test fun nonzeroExitDespiteMarkerIsNotCleanRestoration() {
        val id = UUID.randomUUID().toString()
        val script = "read line; printf 'RESTORED %s\n' \"§SID\"; exit 3".replace('§', '$')
        val supervisor = PluginSessionSupervisor(child(id, script), id, timing = timing)
        assertFalse(supervisor.terminal.get(3, TimeUnit.SECONDS).restored)
    }
    @Test fun missedAcknowledgementCanStillRestorePositively() {
        val id = UUID.randomUUID().toString()
        val script = """
            read line
            printf 'READY %s\n' "§SID"
            while read line; do :; done
            printf 'RESTORED %s\n' "§SID"
        """.trimIndent().replace('§', '$')
        val supervisor = PluginSessionSupervisor(child(id, script), id, timing = timing)
        val end = supervisor.terminal.get(3, TimeUnit.SECONDS)
        assertTrue(end.summary, end.restored)
        assertThrows(java.util.concurrent.ExecutionException::class.java) { supervisor.ready.get(1, TimeUnit.SECONDS) }
        assertTrue(end.summary.contains("not acknowledged"))
    }
    @Test fun outputFloodRemainsBoundedWithoutHidingTerminalFrame() {
        val id = UUID.randomUUID().toString()
        val script = "head -c 200000 /dev/zero; printf '\n';\n" + healthy
        val supervisor = PluginSessionSupervisor(child(id, script), id, timing = timing)
        supervisor.ready.get(3, TimeUnit.SECONDS)
        val end = supervisor.stop().get(3, TimeUnit.SECONDS)
        assertTrue(end.summary, end.restored)
        assertEquals(65536, end.log.toByteArray().size)
    }
    @Test fun stopDeadlineIsUnknownAndNoReplacementWorkerIsStarted() {
        val id = UUID.randomUUID().toString()
        val script = "read line; exec sleep 5"
        val supervisor = PluginSessionSupervisor(child(id, script), id, timing = timing)
        val end = supervisor.stop().get(3, TimeUnit.SECONDS)
        assertFalse(end.restored)
        assertTrue(end.summary.contains("stop deadline"))
    }

    private fun configurationChild(id: String, handler: String): Process = child(id, healthy
        .replace("nonce seq;", "nonce seq fields;")
        .replace("    *) exit 3;;", "    CONFIG) ${handler.replace('§', '$')};;\n    *) exit 3;;"))

    private fun configurationFailure(result: CompletableFuture<Unit>): Throwable? =
        assertThrows(ExecutionException::class.java) { result.get(3, TimeUnit.SECONDS) }.cause

    private val configurationTiming = timing.copy(
        acknowledgementMs = 2_000, readyMs = 2_000, stopMs = 2_000, configurationMs = 500,
    )

    @Test fun rejectionAndStaleReplyDoNotInterruptTheSession() {
        val id = UUID.randomUUID().toString()
        val process = configurationChild(id, """
            case "§seq" in
              1) [ "§fields" = "enabled=false" ] || exit 4
                 printf 'REJECTED %s 1\n' "§SID";;
              2) [ "§fields" = "enabled=true text=a+b" ] || exit 4
                 printf 'CONFIGURED %s 1\nCONFIGURED %s 02\nCONFIGURED %s 2\n' "§SID" "§SID" "§SID";;
              *) exit 4;;
            esac
        """.trimIndent())
        val supervisor = PluginSessionSupervisor(process, id, timing = configurationTiming)
        try {
            supervisor.ready.get(3, TimeUnit.SECONDS)
            assertTrue(configurationFailure(supervisor.configure(mapOf("enabled" to false))) is IllegalArgumentException)
            supervisor.configure(linkedMapOf("enabled" to true, "text" to "a b")).get(3, TimeUnit.SECONDS)
        } finally {
            assertTrue(supervisor.stop().get(3, TimeUnit.SECONDS).restored)
        }
    }

    @Test fun missingReplyTimesOutWithoutReplayAndHeartbeatsContinue() {
        val id = UUID.randomUUID().toString()
        val process = configurationChild(id, """
            case "§seq" in
              1) [ -z "§first" ] || exit 4
                 first=seen;;
              2) [ "§first" = seen ] || exit 4
                 printf 'CONFIGURED %s 1\n' "§SID";;
              3) printf 'CONFIGURED %s 3\n' "§SID";;
              *) exit 4;;
            esac
        """.trimIndent())
        val supervisor = PluginSessionSupervisor(process, id, timing = configurationTiming)
        try {
            supervisor.ready.get(3, TimeUnit.SECONDS)
            repeat(2) {
                assertTrue(configurationFailure(supervisor.configure(mapOf("enabled" to true))) is IllegalStateException)
                assertTrue(process.isAlive)
            }
            supervisor.configure(mapOf("enabled" to false)).get(3, TimeUnit.SECONDS)
        } finally {
            val end = supervisor.stop().get(3, TimeUnit.SECONDS)
            assertTrue(end.summary, end.restored)
            assertTrue(end.log.contains("ACK $id 3"))
        }
    }

    @Test fun workerExitAndStopResolveOutstandingConfiguration() {
        val id = UUID.randomUUID().toString()
        val exiting = PluginSessionSupervisor(configurationChild(id, "exit 0"), id, timing = configurationTiming)
        exiting.ready.get(3, TimeUnit.SECONDS)
        val exitResult = exiting.configure(emptyMap())
        exiting.terminal.get(3, TimeUnit.SECONDS)
        assertTrue(exitResult.isDone)
        assertTrue(configurationFailure(exitResult) is IllegalStateException)

        val stopping = PluginSessionSupervisor(configurationChild(id, ":"), id,
            timing = configurationTiming.copy(configurationMs = 5_000))
        stopping.ready.get(3, TimeUnit.SECONDS)
        val stopResult = stopping.configure(emptyMap())
        assertTrue(stopping.stop().get(3, TimeUnit.SECONDS).restored)
        assertTrue(stopResult.isDone)
        assertTrue(configurationFailure(stopResult) is IllegalStateException)
    }

    @Test fun blockedConfigurationWriteDoesNotBlockDeadlines() {
        val id = UUID.randomUUID().toString()
        val script = """
            read line
            printf 'READY %s\nACK %s 1\n' "§SID" "§SID"
            exec sleep 10
        """.trimIndent().replace('§', '$')
        val supervisor = PluginSessionSupervisor(child(id, script), id,
            timing = configurationTiming.copy(heartbeatMs = 2_000, stopMs = 300))
        supervisor.ready.get(3, TimeUnit.SECONDS)
        try {
            val result = supervisor.configure(mapOf("text" to "x".repeat(120_000)))
            assertTrue(configurationFailure(result) is IllegalStateException)
        } finally {
            assertFalse(supervisor.stop().get(3, TimeUnit.SECONDS).restored)
        }
    }

    private class FullPipeChild(id: String) : Process() {
        val configured = CountDownLatch(1)
        val controlBlocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writerThreads = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()
        @Volatile var alive = true
        @Volatile var blockedFrame = ""
        private val input = ByteArrayInputStream("READY $id\nACK $id 1\n".toByteArray())
        private val output = object : OutputStream() {
            override fun write(value: Int) = error("Expected a frame")
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                writerThreads.add(Thread.currentThread())
                val frame = String(bytes, offset, length, Charsets.US_ASCII)
                when {
                    frame.startsWith("CONFIG ") -> configured.countDown()
                    frame == "HEARTBEAT $id 1\n" -> Unit
                    else -> {
                        blockedFrame = frame
                        controlBlocked.countDown()
                        release.await()
                    }
                }
            }
            override fun close() { release.await() }
        }
        override fun getInputStream() = input
        override fun getOutputStream() = output
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun isAlive() = alive
        override fun exitValue(): Int { check(!alive); return 1 }
        override fun waitFor(): Int { release.await(); return 1 }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            Thread.sleep(minOf(unit.toMillis(timeout), 5))
            return !alive
        }
        // Model a Process implementation whose cleanup waits behind the pipe writer.
        override fun destroy() { release.await(); alive = false }
        override fun destroyForcibly(): Process { destroy(); return this }
    }

    private fun completedConfigurationCannotBlockControlDeadline(heartbeat: Boolean) {
        val id = UUID.randomUUID().toString()
        val child = FullPipeChild(id)
        val supervisor = PluginSessionSupervisor(child, id,
            timing = TimingForFullPipe)
        try {
            supervisor.ready.get(2, TimeUnit.SECONDS)
            val configuration = supervisor.configure(mapOf("text" to "fills remaining pipe capacity"))
            assertTrue(child.configured.await(2, TimeUnit.SECONDS))
            if (!heartbeat) supervisor.stop()
            assertTrue(child.controlBlocked.await(2, TimeUnit.SECONDS))
            assertTrue(child.blockedFrame.startsWith(if (heartbeat) "HEARTBEAT " else "STOP "))
            assertEquals("Startup, CONFIG and control frames must share one writer", 1, child.writerThreads.size)
            val end = supervisor.stop().get(2, TimeUnit.SECONDS)
            assertFalse(end.restored)
            assertTrue(end.summary.contains("stop deadline"))
            assertTrue(configuration.isCompletedExceptionally)
        } finally {
            child.release.countDown()
            child.destroyForcibly()
            supervisor.stop().get(2, TimeUnit.SECONDS)
        }
    }

    private val TimingForFullPipe = PluginSessionSupervisor.Timing(150, 1000, 1000, 80, 1000)

    @Test fun completedConfigurationThenBlockedStopStillTerminates() =
        completedConfigurationCannotBlockControlDeadline(heartbeat = false)

    @Test fun completedConfigurationThenBlockedHeartbeatStillTerminates() =
        completedConfigurationCannotBlockControlDeadline(heartbeat = true)
}
