package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean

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
