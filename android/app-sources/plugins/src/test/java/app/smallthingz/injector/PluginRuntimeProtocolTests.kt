package app.smallthingz.injector

import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginSessionProtocolTest {
    private val id = UUID.randomUUID().toString()
    @Test fun firstHeartbeatPrecedesReadyAndOnlyOneCanBeOutstanding() {
        val p = PluginSessionProtocol(id)
        assertEquals("HEARTBEAT $id 1\n", p.heartbeat())
        assertThrows(IllegalStateException::class.java) { p.heartbeat() }
        p.receive("READY $id"); p.receive("ACK $id 1")
        assertEquals("HEARTBEAT $id 2\n", p.heartbeat())
        assertThrows(IllegalArgumentException::class.java) { p.receive("ACK $id 1") }
        p.receive("ACK $id 2")
        assertEquals(2, p.acknowledged)
    }
    @Test fun wrongNonceAndMalformedSequenceDoNotAcknowledge() {
        val p = PluginSessionProtocol(id)
        p.heartbeat(); p.receive("READY $id")
        for (frame in listOf("ACK " + UUID.randomUUID() + " 1", "ACK $id 01", "ACK $id 2", "ACK $id 1 extra")) {
            assertThrows(IllegalArgumentException::class.java) { p.receive(frame) }
            assertEquals(0, p.acknowledged)
        }
        assertFalse(p.receive("a diagnostic"))
    }
    @Test fun stopCanPrecedeInitialHeartbeatButRestorationMustMatch() {
        val p = PluginSessionProtocol(id)
        assertEquals("STOP $id\n", p.stop())
        assertThrows(IllegalArgumentException::class.java) { p.receive("RESTORED " + UUID.randomUUID()) }
        p.receive("RESTORED $id")
        assertTrue(p.restored)
        assertThrows(IllegalStateException::class.java) { p.heartbeat() }
    }
    @Test fun canonicalNonceAndBoundedFrames() {
        assertThrows(IllegalArgumentException::class.java) { PluginSessionProtocol(id.uppercase()) }
        val p = PluginSessionProtocol(id)
        assertThrows(IllegalArgumentException::class.java) { p.receive("READY $id " + "x".repeat(300)) }
        assertThrows(IllegalArgumentException::class.java) { p.receive("ACK $id 1") }
    }

    @Test fun configurationEncodesEveryFieldAndUsesAnIndependentSequence() {
        val p = PluginSessionProtocol(id)
        p.heartbeat()
        val values = linkedMapOf("text" to "a b=+%\n\u00e9", "enabled" to true, "count" to 12, "empty" to "")
        assertEquals("CONFIG $id 2 text=a+b%3D%2B%25%0A%C3%A9 enabled=true count=12 empty=\n",
            p.configure(2, values))
        p.receive("READY $id")
        p.receive("ACK $id 1")
        assertEquals("HEARTBEAT $id 2\n", p.heartbeat())
    }

    @Test fun configurationRepliesMatchExactlyAndFramesAreBounded() {
        val p = PluginSessionProtocol(id)
        assertEquals(true, p.configurationReply("CONFIGURED $id 2", 2))
        assertEquals(false, p.configurationReply("REJECTED $id 2", 2))
        for (frame in listOf("CONFIGURED $id 1", "REJECTED $id 02", "CONFIGURED $id 2 extra",
            "CONFIGURED ${UUID.randomUUID()} 2")) {
            assertNull(p.configurationReply(frame, 2))
        }
        val space = 128 * 1024 - "CONFIG $id 1 text=\n".length
        assertEquals(128 * 1024, p.configure(1, mapOf("text" to "x".repeat(space))).length)
        assertThrows(IllegalArgumentException::class.java) {
            p.configure(1, mapOf("text" to "%".repeat(space)))
        }
        assertThrows(IllegalArgumentException::class.java) { p.configure(1, mapOf("a b" to true)) }
    }
}

class PluginSessionSettingsTest {
    @get:Rule val folder = TemporaryFolder()
    private fun plugin(): InstalledPlugin {
        val manifest = PluginManifest.parse("""{"id":"settings-test","name":"Settings","version":"0.1.0",
            "description":"Fixture","backend":"root","runtime":"shell",
            "hooks":{"enable":"worker","disable":"worker"},
            "session":{"protocol":"stdin-lease-v1","hook":"worker"},
            "settings":{"fallback":"restart-session"},
            "ui":{"inputs":[{"id":"limit","label":"Limit","type":"slider",
            "min":0,"max":100,"step":1,"default":80}]}}""")
        return InstalledPlugin(manifest, folder.newFolder(), folder.newFolder(), true)
    }

    @Test fun missingHandlerWithoutFallbackRefusesBeforeDispatchAndKeepsInputs() {
        val plugin = plugin()
        assertThrows(IllegalArgumentException::class.java) {
            PluginInputs.changeClaimed(plugin, mapOf("limit" to 70), false) { _, _ ->
                applySessionSettings<Unit>(null, null)
            }
        }
        assertEquals(80, PluginInputs.loadValues(plugin)["limit"])
    }

    @Test fun liveRejectionTimeoutAndUnknownNeverSelectRestart() {
        for (failure in listOf(IllegalArgumentException("rejected"), TimeoutException("no reply"),
            PluginUnknown("lost reply"))) {
            val plugin = plugin()
            var liveCalls = 0
            var restarts = 0
            val thrown = assertThrows(Exception::class.java) {
                PluginInputs.changeClaimed(plugin, mapOf("limit" to 70), false) { _, _ ->
                    applySessionSettings(live = { liveCalls++; throw failure }, restart = { restarts++ })
                }
            }
            assertSame(failure, thrown)
            assertEquals(1, liveCalls)
            assertEquals(0, restarts)
            assertEquals(80, PluginInputs.loadValues(plugin)["limit"])
        }
    }

    @Test fun liveSuccessTakesPriorityOverDeclaredFallback() {
        var liveCalls = 0
        applySessionSettings(live = { liveCalls++ }, restart = { fail("Live handler must take priority") })
        assertEquals(1, liveCalls)
    }

    @Test fun unknownStopNeverStartsSuccessorOrPublishesInputs() {
        val plugin = plugin()
        var starts = 0
        val error = assertThrows(PluginUnknown::class.java) {
            PluginInputs.changeClaimed(plugin, mapOf("limit" to 70), false) { _, _ ->
                applySessionSettings(null) {
                    restartConfirmedSession(
                        stop = { PluginSessionSupervisor.End(false, null, "unconfirmed restore", "evidence") },
                        start = { starts++ },
                    )
                }
            }
        }
        assertEquals("evidence", error.partial.toString(Charsets.UTF_8))
        assertEquals(0, starts)
        assertEquals(80, PluginInputs.loadValues(plugin)["limit"])
    }

    @Test fun unavailableRootPreservesRunningOwnerAndSavedInputs() {
        val plugin = plugin()
        val lock = Any()
        val originalOwner = Any()
        var owner: Any? = originalOwner
        var stops = 0
        var starts = 0
        val error = assertThrows(IllegalStateException::class.java) {
            PluginInputs.changeClaimed(plugin, mapOf("limit" to 70), false) { _, _ ->
                restartRootSessionSettings(lock, rootReady = {
                    assertFalse(Thread.holdsLock(lock))
                    false
                }, requireForeground = { fail("Root preflight failed") }, requestStop = {
                    stops++
                    owner = null
                }, awaitRestoration = {
                    PluginSessionSupervisor.End(true, 0, "restored", "")
                }, start = { starts++ })
            }
        }
        assertEquals("Previously authorized root is unavailable.", error.message)
        assertEquals(0, stops)
        assertEquals(0, starts)
        assertSame(originalOwner, owner)
        assertEquals(80, PluginInputs.loadValues(plugin)["limit"])
    }

    @Test fun admissionChangesDuringRootProbePreventStop() {
        for (changed in listOf("foreground", "owner", "installation", "approval", "request")) {
            val plugin = plugin()
            val lock = Any()
            val probing = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            val foreground = AtomicBoolean(true)
            var ownerMatches = true
            var installationMatches = true
            var approved = true
            var requested = true
            var stops = 0
            var starts = 0
            val executor = Executors.newFixedThreadPool(2)
            try {
                val edit = executor.submit {
                    PluginInputs.changeClaimed(plugin, mapOf("limit" to 70), false) { _, _ ->
                        restartRootSessionSettings(lock, rootReady = {
                            probing.countDown()
                            check(proceed.await(5, SECONDS))
                            true
                        }, requireForeground = {
                            assertFalse(Thread.holdsLock(lock))
                            check(foreground.get()) { "injector is no longer visible." }
                        }, requestStop = {
                            assertTrue(Thread.holdsLock(lock))
                            requireSettingsRestart(installationMatches, approved, requested)
                            check(ownerMatches) { "Session ownership changed." }
                            stops++
                        }, awaitRestoration = {
                            PluginSessionSupervisor.End(true, 0, "restored", "")
                        }, start = { starts++ })
                    }
                }
                assertTrue(probing.await(5, SECONDS))
                executor.submit {
                    synchronized(lock) {
                        when (changed) {
                            "foreground" -> foreground.set(false)
                            "owner" -> ownerMatches = false
                            "installation" -> installationMatches = false
                            "approval" -> approved = false
                            "request" -> requested = false
                        }
                    }
                }.get(5, SECONDS)
                proceed.countDown()
                val error = assertThrows(java.util.concurrent.ExecutionException::class.java) { edit.get(5, SECONDS) }
                assertTrue(changed, error.cause is IllegalStateException)
                assertEquals(changed, 0, stops)
                assertEquals(changed, 0, starts)
                assertEquals(changed, 80, PluginInputs.loadValues(plugin)["limit"])
            } finally { proceed.countDown(); executor.shutdownNow() }
        }
    }

    @Test fun inputsPublishOnlyAfterConfirmedStopAndSuccessorAcknowledgement() {
        for (ready in listOf(false, true)) {
            val plugin = plugin()
            val calls = mutableListOf<String>()
            val change = {
                PluginInputs.changeClaimed(plugin, mapOf("limit" to 70), false) { _, candidate ->
                    applySessionSettings(null) {
                        val lock = Any()
                        restartRootSessionSettings(lock, rootReady = {
                            assertFalse(Thread.holdsLock(lock))
                            calls += "root"
                            true
                        }, requireForeground = {
                            assertFalse(Thread.holdsLock(lock))
                            calls += "foreground"
                        }, requestStop = {
                            assertTrue(Thread.holdsLock(lock))
                            calls += "stop"
                        }, awaitRestoration = {
                            assertFalse(Thread.holdsLock(lock))
                            calls += "restored"
                            PluginSessionSupervisor.End(true, 0, "restored", "")
                        }, start = {
                            assertEquals(listOf("root", "foreground", "stop", "restored"), calls)
                            assertEquals(80, PluginInputs.loadValues(plugin)["limit"])
                            assertEquals(70, candidate["limit"])
                            calls += "start"
                            if (!ready) throw PluginUnknown("Successor readiness is unknown")
                            calls += "ready+ack"
                        })
                    }
                    assertEquals(80, PluginInputs.loadValues(plugin)["limit"])
                }
            }
            if (ready) change() else assertThrows(PluginUnknown::class.java) { change() }
            val expected = listOf("root", "foreground", "stop", "restored", "start")
            assertEquals(if (ready) expected + "ready+ack" else expected, calls)
            assertEquals(if (ready) 70 else 80, PluginInputs.loadValues(plugin)["limit"])
        }
    }

    @Test fun disableOrRevocationAfterConfirmedStopPreventsSuccessor() {
        for (revoke in listOf(false, true)) {
            val stopped = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            val approved = AtomicBoolean(true)
            val requested = AtomicBoolean(true)
            var starts = 0
            val executor = Executors.newSingleThreadExecutor()
            try {
                val result = executor.submit<Unit> {
                    restartConfirmedSession(stop = {
                        stopped.countDown()
                        check(proceed.await(2, SECONDS))
                        PluginSessionSupervisor.End(true, 0, "restored", "")
                    }, start = {
                        requireSettingsRestart(true, approved.get(), requested.get())
                        starts++
                    })
                }
                assertTrue(stopped.await(2, SECONDS))
                if (revoke) approved.set(false) else requested.set(false)
                proceed.countDown()
                val error = assertThrows(java.util.concurrent.ExecutionException::class.java) { result.get(2, SECONDS) }
                assertTrue(error.cause is IllegalStateException)
                assertEquals(0, starts)
            } finally { proceed.countDown(); executor.shutdownNow() }
        }
    }

    @Test fun enableJoiningFallbackStartupSettlesOnBothSuccessAndFailure() {
        for (success in listOf(false, true)) {
            val configure = PluginReceipt("config", "battery", "configure", "running", "")
            val enable = PluginReceipt("enable", "battery", "enable", "running", "")
            val settings = CompletableFuture<Unit>()
            val requests = SessionStartRequests(configure, settings)
            val beforeAck = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            val completed = mutableListOf<String>()
            val executor = Executors.newSingleThreadExecutor()
            try {
                val result = executor.submit {
                    beforeAck.countDown()
                    check(proceed.await(2, SECONDS))
                    if (success) requests.ready { completed += it.key }
                    else {
                        settings.completeExceptionally(IllegalStateException("startup failed"))
                        requests.finish { completed += it.key }
                    }
                }
                assertTrue(beforeAck.await(2, SECONDS))
                requests.ordinary.add(enable)
                proceed.countDown()
                result.get(2, SECONDS)
                assertEquals(listOf("enable"), completed)
                assertTrue(settings.isDone)
                assertEquals(!success, settings.isCompletedExceptionally)
            } finally { proceed.countDown(); executor.shutdownNow() }
        }
    }

    @Test fun stopOrOwnerLossAtAckPreventsAcceptanceAndLatePublication() {
        for (reason in listOf("disable", "owner lost")) {
            val plugin = plugin()
            val lock = Any()
            var current = true
            var accepted = false
            val ack = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            val executor = Executors.newSingleThreadExecutor()
            try {
                val result = executor.submit {
                    PluginInputs.changeClaimed(plugin, mapOf("limit" to 70), false,
                        commit = { publish ->
                            ack.countDown()
                            check(proceed.await(2, SECONDS))
                            commitSessionSettings(lock, { current }, { accepted = true }, publish)
                        }) { _, _ -> Unit }
                }
                assertTrue(ack.await(2, SECONDS))
                synchronized(lock) { current = false }
                proceed.countDown()
                val error = assertThrows(java.util.concurrent.ExecutionException::class.java) { result.get(2, SECONDS) }
                assertTrue(reason, error.cause is PluginUnknown)
                assertFalse(accepted)
                assertEquals(80, PluginInputs.loadValues(plugin)["limit"])
            } finally { proceed.countDown(); executor.shutdownNow() }
        }
    }

    @Test fun acceptedPublicationFinishesBeforeLaterStopCanRetireOwner() {
        val plugin = plugin()
        val lock = Any()
        val recorded = CountDownLatch(1)
        val publish = CountDownLatch(1)
        val stopAttempted = CountDownLatch(1)
        val order = mutableListOf<String>()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val change = executor.submit {
                PluginInputs.changeClaimed(plugin, mapOf("limit" to 70), false,
                    commit = { commit -> commitSessionSettings(lock, { true }, {
                        order += "accepted"
                        recorded.countDown()
                        check(publish.await(2, SECONDS))
                    }, { commit(); order += "published" }) }) { _, _ -> Unit }
            }
            assertTrue(recorded.await(2, SECONDS))
            val stop = executor.submit {
                stopAttempted.countDown()
                synchronized(lock) {
                    assertEquals(70, PluginInputs.loadValues(plugin)["limit"])
                    order += "stopped"
                }
            }
            assertTrue(stopAttempted.await(2, SECONDS))
            publish.countDown()
            change.get(2, SECONDS); stop.get(2, SECONDS)
            assertEquals(listOf("accepted", "published", "stopped"), order)
        } finally { publish.countDown(); executor.shutdownNow() }
    }

    @Test fun failingClaimCloseStillReleasesSessionRetirement() {
        val settled = CompletableFuture<Unit>()
        val failure = java.io.IOException("close failed")
        val error = assertThrows(java.io.IOException::class.java) {
            finishSessionSettings(java.io.Closeable { throw failure }) { settled.complete(Unit) }
        }
        assertSame(failure, error)
        assertEquals(Unit, settled.get(1, SECONDS))
    }
}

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
