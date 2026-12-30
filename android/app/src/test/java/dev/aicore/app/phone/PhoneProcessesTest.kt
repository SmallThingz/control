package dev.aicore.app.phone

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneProcessesTest {
    @Test fun idleObservationsReuseOnlyTheExactCurrentGeneration() {
        PhoneProcesses({ 0L }) { _, _, _, _ -> error("No idle runner launch") }.use { manager ->
            val first = manager.observations()
            assertEquals(manager.admission(), first.generation)
            assertTrue(first.finished.isEmpty())
            assertTrue(first.retired.isEmpty())
            assertTrue(first.outputCaptureFailures.isEmpty())
            assertEquals(null, first.payload())
            // Simulate the old 500 ms cadence for one hour. No repeated
            // allocation of the empty receipt or its three collections.
            repeat(7200) {
                assertTrue(first === manager.observations())
                manager.acceptObservations(first)
            }
            manager.revokeRuns()
            val successor = manager.observations()
            assertFalse(first === successor)
            assertEquals(first.generation + 1, successor.generation)
            manager.acceptObservations(first) // stale acknowledgement changes nothing
            assertTrue(successor === manager.observations())
            assertEquals(null, successor.payload())
        }
    }

    @Test fun activeOnlyObservationRetiresNonHandoffRunnerAndStopsWhenIdle() {
        val allowed = AtomicBoolean(true)
        val disconnected = CountDownLatch(1)
        val changed = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        val watch = PhoneProcesses::class.java.getDeclaredField("observationWatch").apply { isAccessible = true }
        try {
            withBooleanLauncher(::now) { _, uid, config, _ ->
                val boot = JSONObject(config.toString(Charsets.UTF_8))
                thread(isDaemon = true) {
                    try {
                        Socket("127.0.0.1", boot.getInt("port")).use { socket ->
                            socket.soTimeout = 10_000
                            socket.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                            completeTerminalBootstrap(boot, uid, outputHandoff = false)
                            assertEquals("start", socket.receive().getString("op"))
                            socket.send(JSONObject().put("type", "started").put("uid", uid))
                            assertEquals("read", socket.receive().getString("op"))
                            socket.send(JSONObject().put("type", "read").put("text", "").put("running", true)
                                .put("output_closed", false).put("cursor", 0).put("next_cursor", 0).put("lost_before", 0))
                            assertEquals(-1, socket.getInputStream().read())
                            disconnected.countDown()
                        }
                    } catch (problem: Throwable) { failure.set(problem) }
                }
                true
            }.use { manager ->
                manager.observeChanges({ task -> worker.execute { task() } }, { changed.countDown() })
                assertEquals(null, watch.get(manager)) // exact idle: no scheduled active fallback
                val start = manager.run(id, "android", 11316, start(), now() + 3000, manager.admission(),
                    authorized = allowed::get)
                assertEquals("completed", start.outcome)
                manager.acceptTerminal(id, start.report)
                assertTrue(watch.get(manager) != null)
                allowed.set(false)
                // No ordinary poll or manual revoke triggered this retirement.
                assertTrue(changed.await(7, TimeUnit.SECONDS))
                assertTrue(disconnected.await(2, TimeUnit.SECONDS))
                failure.get()?.let { throw it }
                val observation = manager.observations()
                assertTrue(observation.retired.containsKey(id))
                manager.acceptObservations(observation)
                assertEquals(null, watch.get(manager))
                assertFalse(manager.hasActiveObservations())
                manager.observeChanges(null)
            }
        } finally { worker.shutdownNow() }
    }

    @Test fun termuxServiceStartFailureExposesOnlyTheFixedFailureType() {
        assertEquals(null, termuxWorkerServiceStartFailure { true })
        assertEquals(ProcessStartFailure.TERMUX_SERVICE_NOT_STARTED, termuxWorkerServiceStartFailure { false })
        assertEquals(ProcessStartFailure.TERMUX_SERVICE_STATE_REJECTED,
            termuxWorkerServiceStartFailure { throw IllegalStateException("intentionally omitted from receipt") })
        assertEquals(ProcessStartFailure.TERMUX_SERVICE_PERMISSION_DENIED,
            termuxWorkerServiceStartFailure { throw SecurityException("intentionally omitted from receipt") })
        assertEquals(ProcessStartFailure.TERMUX_SERVICE_START_FAILED,
            termuxWorkerServiceStartFailure { throw RuntimeException("intentionally omitted from receipt") })
    }

    @Test fun reportsServiceRejectionAndMissingWorkerHandshakeAsDifferentStartFailures() {
        var clock = 0L
        val launchFailure = ProcessStartFailure.TERMUX_SERVICE_STATE_REJECTED
        PhoneProcesses({ clock }) { _, _, _, _ -> launchFailure }.use { manager ->
            val result = manager.run(id, "termux", 10533, start(), 10_000, manager.admission())
            assertEquals("unavailable", result.outcome)
            assertEquals(launchFailure, result.startFailure)
        }
        PhoneProcesses({ clock }) { _, _, _, _ -> clock = 6_000; null }.use { manager ->
            val result = manager.run(id, "termux", 10533, start(), 10_000, manager.admission())
            assertEquals("unavailable", result.outcome)
            assertEquals(ProcessStartFailure.WORKER_HANDSHAKE_UNAVAILABLE, result.startFailure)
            assertEquals(WorkerHandshakePhase.CONTROL_HELLO, result.handshakeFailure?.phase)
            assertEquals(WorkerHandshakeCause.NO_CONNECTION, result.handshakeFailure?.cause)
        }
    }

    @Test fun unavailableTermuxHandshakeReportsRejectedTerminalAfterAuthenticatedControl() {
        val finished = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        PhoneProcesses(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                try {
                    val port = boot.getInt("port")
                    Socket("127.0.0.1", port).use { control ->
                        control.soTimeout = 3000
                        control.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                        Socket("127.0.0.1", port).use { terminal ->
                            terminal.soTimeout = 3000
                            terminal.send(JSONObject().put("type", "terminal_hello").put("uid", uid).put("nonce", "wrong"))
                            assertEquals(-1, terminal.getInputStream().read())
                        }
                        // No START frame can cross the control socket without authenticated terminal hello.
                        assertEquals(-1, control.getInputStream().read())
                    }
                } catch (problem: Throwable) {
                    failure.set(problem)
                } finally {
                    finished.countDown()
                }
            }
            null
        }.use { manager ->
            val result = manager.run(id, "termux", 10533, start(), now() + 1200, manager.admission())
            assertEquals("unavailable", result.outcome)
            assertEquals(ProcessStartFailure.WORKER_HANDSHAKE_UNAVAILABLE, result.startFailure)
            assertEquals(WorkerHandshakePhase.TERMINAL_HELLO, result.handshakeFailure?.phase)
            assertEquals(WorkerHandshakeCause.CANDIDATE_REJECTED, result.handshakeFailure?.cause)
            assertEquals(null, result.report)
            assertTrue(finished.await(2, TimeUnit.SECONDS))
            failure.get()?.let { throw it }
        }
    }

    @Test fun lostReplyAfterWorkerReceivesStartKeepsOutcomeUnknownWithoutFailurePhase() {
        val startReceived = CountDownLatch(1)
        val workerFailure = AtomicReference<Throwable?>()
        PhoneProcesses(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                try {
                    Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                        worker.soTimeout = 3000
                        worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                        completeTerminalBootstrap(boot, uid)
                        assertEquals("start", worker.receive().getString("op"))
                        startReceived.countDown()
                    }
                } catch (failure: Throwable) {
                    workerFailure.set(failure)
                }
            }
            null
        }.use { manager ->
            val result = manager.run(id, "termux", 10533, start(), now() + 4_000, manager.admission())
            assertEquals("unknown", result.outcome)
            assertEquals(null, result.startFailure)
            assertEquals(null, result.handshakeFailure)
            assertTrue(startReceived.await(1, TimeUnit.SECONDS))
        }
        workerFailure.get()?.let { throw it }
    }

    private fun withBooleanLauncher(
        now: () -> Long, limits: PhoneProcesses.ResourceLimits = PhoneProcesses.ResourceLimits(),
        launch: (String, Int, ByteArray, () -> Boolean) -> Boolean,
    ) = PhoneProcesses(now, { target, uid, config, active ->
        ProcessStartFailure.WORKER_LAUNCH_REJECTED.takeUnless { launch(target, uid, config, active) }
    }, limits)

    @Test fun routesOnlyToTheAuthenticatedSessionWorker() {
        val remainedLive = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val caught = AtomicReference<Throwable?>()
        withBooleanLauncher(::now) { target, uid, config, _ ->
            assertEquals("android", target)
            assertEquals(11316, uid)
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            assertEquals("/system/bin/cat", boot.getString("executable"))
            assertEquals("/data/local/tmp", boot.getString("cwd"))
            val nonce = boot.getString("nonce")
            assertEquals(64, nonce.length)
            val port = boot.getInt("port")
            thread(isDaemon = true) {
                try {
                    Socket("127.0.0.1", port).use { rejected ->
                        rejected.soTimeout = 3000
                        rejected.send(JSONObject().put("type", "hello").put("uid", uid + 1).put("nonce", nonce))
                        assertEquals(-1, rejected.getInputStream().read())
                    }
                    Socket("127.0.0.1", port).use { worker ->
                        worker.soTimeout = 3000
                        worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", nonce))
                        Socket("127.0.0.1", port).use { rejected ->
                            rejected.soTimeout = 3000
                            rejected.send(JSONObject().put("type", "terminal_hello").put("uid", uid).put("nonce", "wrong"))
                            assertEquals(-1, rejected.getInputStream().read())
                        }
                        completeTerminalBootstrap(boot, uid, outputHandoff = true)
                        assertEquals("start", worker.receive().getString("op"))
                        worker.send(JSONObject().put("type", "started").put("uid", uid))
                        assertEquals("read", worker.receive().getString("op"))
                        worker.send(JSONObject().put("type", "read").put("text", "ready").put("running", true))
                        // This capable worker lost its beacon while the command was still active.
                        val liveUntil = now() + 2250
                        while (now() < liveUntil) {
                            worker.soTimeout = (liveUntil - now()).coerceAtLeast(1).toInt()
                            try {
                                // Lost status permits only a read-only completion probe, never stop.
                                assertEquals("take_output", worker.receive().getString("op"))
                                worker.send(JSONObject().put("type", "error").put("error", "output_open"))
                            } catch (_: SocketTimeoutException) { break }
                        }
                        worker.soTimeout = 3000
                        remainedLive.countDown()
                        // Losing the beacon allows recovery probes throughout the live exchange.
                        // The controller's first write can race another probe at this boundary.
                        var acknowledged = false
                        while (true) {
                            val request = try { worker.receive() } catch (_: EOFException) { break }
                            when (request.getString("op")) {
                                "take_output" -> worker.send(JSONObject().put("type", "error").put("error", "output_open"))
                                "write" -> {
                                    assertFalse("Only the authorized write may reach the worker", acknowledged)
                                    assertEquals("input 雪\u0000", request.getString("text"))
                                    assertEquals(0, request.getInt("seq"))
                                    worker.send(JSONObject().put("type", "ack").put("seq", request.getInt("seq")))
                                    acknowledged = true
                                }
                                else -> throw AssertionError("Unexpected worker operation: ${request.getString("op")}")
                            }
                        }
                        assertTrue("Worker disconnected before acknowledging the authorized write", acknowledged)
                    }
                } catch (failure: Throwable) {
                    caught.set(failure)
                } finally {
                    disconnected.countDown()
                }
            }
            true
        }.use { manager ->
            val first = manager.run(id, "android", 11316, start(), now() + 5000, manager.admission())
            assertEquals("completed", first.outcome)
            assertEquals("started", first.report?.getString("type"))
            assertEquals(id, first.report?.getString("runner_id"))
            assertEquals(11316, first.report?.getInt("uid"))
            assertTrue(remainedLive.await(3, TimeUnit.SECONDS))
            val write = io(JSONObject().put("op", "write").put("seq", 0).put("text", "input 雪\u0000"))
            assertEquals("unavailable", manager.run(id, "android", 11317, write, now() + 1000, manager.admission()).outcome)
            val blocked = manager.run(id, "android", 11316, write, now() + 1000, manager.admission(), operationAllowed = {
                phoneActionUnlocked(userUnlocked = true, deviceLocked = false, keyguardShowing = true,
                    keyguardSecure = true, allowNonsecureKeyguard = true)
            })
            assertEquals("cancelled", blocked.outcome)
            val accepted = manager.run(id, "android", 11316, write, now() + 1000, manager.admission(), operationAllowed = {
                phoneActionUnlocked(userUnlocked = true, deviceLocked = false, keyguardShowing = true,
                    keyguardSecure = false, allowNonsecureKeyguard = true)
            })
            assertEquals("Authorized write result: ${caught.get()}", "completed", accepted.outcome)
            assertEquals("ack", accepted.report?.getString("type"))
            assertEquals(0, accepted.report?.getInt("seq"))
            val admission = manager.admission()
            manager.revokeRuns()
            assertEquals("cancelled", manager.run(id, "android", 11316, start(), now() + 1000, admission).outcome)
            assertEquals("unavailable", manager.run(id, "android", 11316, write, now() + 1000, manager.admission()).outcome)
        }
        assertTrue(disconnected.await(4, TimeUnit.SECONDS))
        caught.get()?.let { throw it }
    }

    @Test fun closingRevokesPendingHandshakeAndFutureLaunches() {
        val launching = CountDownLatch(1)
        val returned = AtomicReference<PhoneProcesses.Result?>()
        val manager = withBooleanLauncher(::now) { _, _, _, _ -> launching.countDown(); true }
        val admission = manager.admission()
        val task = thread(isDaemon = true) {
            returned.set(manager.run(id, "android", 11316, start(), now() + 6000, admission))
        }
        try {
            assertTrue(launching.await(2, TimeUnit.SECONDS))
        } finally { manager.close() }
        task.join(2000)
        assertFalse(task.isAlive)
        assertEquals("cancelled", returned.get()?.outcome)
        assertEquals("cancelled", manager.run(id, "android", 11316, start(), now() + 1000, manager.admission()).outcome)
    }

    @Test fun rechecksAdmissionAfterHelloBeforeStart() {
        val stillUnlocked = AtomicBoolean(true)
        val closed = CountDownLatch(1)
        val received = AtomicReference<Int?>()
        withBooleanLauncher(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                    worker.soTimeout = 3000
                    stillUnlocked.set(false)
                    worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                    completeTerminalBootstrap(boot, uid)
                    received.set(worker.getInputStream().read())
                    closed.countDown()
                }
            }
            true
        }.use { manager ->
            val launch = manager.run(id, "android", 11316, start(), now() + 4000, manager.admission(),
                operationAllowed = stillUnlocked::get)
            assertEquals("unavailable", launch.outcome)
            assertTrue(closed.await(1, TimeUnit.SECONDS))
            assertEquals(-1, received.get())
        }
    }

    @Test fun closesConfirmedWorkerAsSoonAsItsEmptyTerminalReceiptIsAccepted() {
        val firstDisconnected = CountDownLatch(1)
        withBooleanLauncher(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                runCatching {
                    Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                        worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                        completeTerminalBootstrap(boot, uid)
                        assertEquals("start", worker.receive().getString("op"))
                        worker.send(JSONObject().put("type", "started").put("uid", uid))
                        while (worker.receive().getString("op") == "read") {
                            worker.send(JSONObject().put("type", "read").put("text", "").put("running", false)
                                .put("output_closed", true).put("output_end", "eof").put("exit_code", 0)
                                .put("cursor", 0).put("next_cursor", 0).put("lost_before", 0))
                        }
                    }
                }
                firstDisconnected.countDown()
            }
            true
        }.use { manager ->
            val result = manager.run(id, "android", 11316, start(), now() + 3000, manager.admission())
            assertEquals("completed", result.outcome)
            assertEquals("eof", result.report?.getString("output_end"))
            assertFalse(firstDisconnected.await(100, TimeUnit.MILLISECONDS))
            manager.acceptTerminal(id, result.report)
            assertTrue(firstDisconnected.await(1, TimeUnit.SECONDS))
        }
    }

    @Test fun acceptsMoreThanThirtyTwoWorkersAndKeepsUnreadOutputUntilItsDrainIsAccepted() {
        var launches = 0
        val disconnected = CountDownLatch(1)
        withBooleanLauncher(::now) { _, uid, config, _ ->
            val terminal = launches++ == 0
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                runCatching {
                    Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                        worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                        completeTerminalBootstrap(boot, uid)
                        assertEquals("start", worker.receive().getString("op"))
                        worker.send(JSONObject().put("type", "started").put("uid", uid))
                        while (true) {
                            val query = worker.receive()
                            if (query.getString("op") != "read") break
                            val cursor = query.getInt("cursor")
                            val text = if (!terminal) "running" else if (cursor == 0) "unread" else ""
                            val page = JSONObject().put("type", "read").put("text", text)
                                .put("running", !terminal).put("output_closed", terminal)
                                .put("cursor", cursor).put("next_cursor", cursor + text.length).put("lost_before", 0)
                            if (terminal) page.put("exit_code", 0)
                            worker.send(page)
                        }
                    }
                }
                if (terminal) disconnected.countDown()
            }
            true
        }.use { manager ->
            repeat(40) { index ->
                val runnerId = index.toString(16).padStart(32, '0')
                val result = manager.run(runnerId, "android", 11316, start(), now() + 3000, manager.admission())
                assertEquals("completed", result.outcome)
                manager.acceptTerminal(runnerId, result.report)
            }
            assertEquals(40, launches)
            assertFalse(disconnected.await(100, TimeUnit.MILLISECONDS))
            val first = PhoneProcessRequest.Io("0".repeat(32), "read", JSONObject().put("op", "read").put("cursor", 0))
            val retained = manager.run(id, "android", 11316, first, now() + 1000, manager.admission())
            assertEquals("completed", retained.outcome)
            assertEquals(false, retained.report?.opt("running"))
            assertEquals("unread", retained.report?.opt("text"))
            val drain = PhoneProcessRequest.Io(first.runnerId, "read",
                JSONObject().put("op", "read").put("cursor", 6))
            val terminal = manager.run(id, "android", 11316, drain, now() + 1000, manager.admission())
            assertEquals("", terminal.report?.opt("text"))
            assertFalse(disconnected.await(100, TimeUnit.MILLISECONDS))
            manager.acceptTerminal(first.runnerId, terminal.report, 6)
            assertTrue(disconnected.await(1, TimeUnit.SECONDS))
        }
    }

    @Test fun confirmedSpawnFailureClosesWorkerAndKeepsFailureReceipt() {
        val disconnected = CountDownLatch(1)
        withBooleanLauncher(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                    worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                    completeTerminalBootstrap(boot, uid)
                    assertEquals("start", worker.receive().getString("op"))
                    worker.send(JSONObject().put("type", "error").put("error", "spawn_failed"))
                    if (worker.getInputStream().read() == -1) disconnected.countDown()
                }
            }
            true
        }.use { manager ->
            val failed = manager.run(id, "android", 11316, start(), now() + 3000, manager.admission())
            assertEquals("failed", failed.outcome)
            assertEquals("spawn_failed", failed.report?.opt("error"))
            assertTrue(failed.reportAuthorized())
            assertTrue(disconnected.await(1, TimeUnit.SECONDS))
            val failurePacket = checkNotNull(failed.report).toString()
            val delivery = PhoneResultDelivery(failed.report, failed.reportAuthorized, failed.reportAuthorized)
            var published = 0
            assertTrue(delivery.send { allowed, packet ->
                assertTrue(allowed)
                publishStartForControl(manager, manager.admission(), checkNotNull(packet)) {
                    assertEquals(failurePacket, packet.toString())
                    published++
                }
            })
            assertEquals(1, published)
            assertTrue(manager.observations().retired.isEmpty())
            val read = PhoneProcessRequest.Io(id, "read", JSONObject().put("op", "read").put("cursor", 0))
            assertEquals("unavailable", manager.run(id, "android", 11316, read, now() + 1000, manager.admission()).outcome)
        }
    }

    @Test fun exhaustedStatusOnlyRetiresARevokedWorkerAndPreservesItsUnknownOutcome() {
        val allowed = AtomicBoolean(true)
        withBooleanLauncher(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                runCatching {
                    Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                        worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                        completeTerminalBootstrap(boot, uid)
                        assertEquals("start", worker.receive().getString("op"))
                        worker.send(JSONObject().put("type", "started").put("uid", uid))
                        while (true) {
                            val query = worker.receive()
                            val cursor = query.getInt("cursor")
                            val text = if (cursor == 0) "prefix" else "unread"
                            worker.send(JSONObject().put("type", "read").put("text", text)
                                .put("running", true).put("output_closed", false)
                                .put("cursor", cursor).put("next_cursor", cursor + text.length).put("lost_before", 0))
                        }
                    }
                }
            }
            true
        }.use { manager ->
            val started = manager.run(id, "android", 11316, start(), now() + 3000, manager.admission(),
                authorized = allowed::get)
            assertEquals("completed", started.outcome)
            manager.acceptTerminal(id, started.report)
            assertTrue(manager.observations().finished.isEmpty())
            assertTrue(manager.observations().retired.isEmpty())
            val request = PhoneProcessRequest.Io(id, "read", JSONObject().put("op", "read").put("cursor", 6))
            val unread = manager.run(id, "android", 11316, request, now() + 1000, manager.admission())
            assertEquals("unread", unread.report?.opt("text"))

            allowed.set(false)
            manager.revokeUnauthorized()
            val retired = manager.observations()
            assertTrue(retired.finished.isEmpty())
            assertEquals(mapOf(id to null), retired.retired)
            val event = requireNotNull(retired.payload()).getJSONObject(0)
            assertEquals(setOf("id", "state"), event.keys().asSequence().toSet())
            assertEquals("retired", event.getString("state"))
            manager.acceptObservations(retired)
            assertTrue(manager.observations().retired.isEmpty())
        }
    }

    @Test fun unresponsivePeerCannotPinTheCommandDispatcher() {
        val finish = CountDownLatch(1)
        val ready = CountDownLatch(1)
        try {
            withBooleanLauncher(::now) { _, uid, config, _ ->
                val boot = JSONObject(config.toString(Charsets.UTF_8))
                thread(isDaemon = true) {
                    Socket().use { peer ->
                        peer.receiveBufferSize = 1024
                        peer.connect(InetSocketAddress("127.0.0.1", boot.getInt("port")))
                        peer.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                        completeTerminalBootstrap(boot, uid)
                        peer.receive()
                        peer.send(JSONObject().put("type", "started").put("uid", uid))
                        peer.receive()
                        peer.send(JSONObject().put("type", "read").put("text", "ready").put("running", true))
                        ready.countDown()
                        finish.await(5, TimeUnit.SECONDS)
                    }
                }
                true
            }.use { manager ->
                assertEquals("completed", manager.run(id, "android", 11316, start(), now() + 3000, manager.admission()).outcome)
                assertTrue(ready.await(1, TimeUnit.SECONDS))
                val write = io(JSONObject().put("op", "write").put("seq", 0).put("text", "\u0000".repeat(16384)))
                val before = now()
                assertEquals("unknown", manager.run(id, "android", 11316, write, before + 400, manager.admission()).outcome)
                assertTrue(now() - before < 2000)
                assertEquals("unavailable", manager.run(id, "android", 11316, write, now() + 1000, manager.admission()).outcome)
            }
        } finally { finish.countDown() }
    }

    @Test fun watchdogWinnerTakesPrecedenceOverEof() {
        val eof = EOFException()
        assertEquals(ProcessIoFailureCause.DEADLINE,
            processIoFailureCause(ProcessIoPhase.READ_BODY, eof, watchdogExpired = true, authorizationWithdrawn = false))
        assertEquals(ProcessIoFailureCause.REMOTE_EOF,
            processIoFailureCause(ProcessIoPhase.READ_BODY, eof, watchdogExpired = false, authorizationWithdrawn = false))
    }

    @Test fun termuxReadReportsRemoteEofWithoutRetainingBrokenSocket() {
        val eof = observeFailedTermuxRead(timeoutMillis = 1000) { peer ->
            DataOutputStream(peer.getOutputStream()).apply { writeInt(8); writeByte(1); flush() }
        }
        assertEquals(ProcessIoPhase.READ_BODY, eof.phase)
        assertEquals(ProcessIoFailureCause.REMOTE_EOF, eof.cause)
        val diagnostic = eof.json()
        assertEquals(setOf("source", "phase", "cause", "elapsed_ms"), diagnostic.keys().asSequence().toSet())
        assertEquals("phone", diagnostic.getString("source"))
        assertEquals("read_body", diagnostic.getString("phase"))
        assertEquals("remote_eof", diagnostic.getString("cause"))
        assertEquals(eof.elapsedMillis, diagnostic.getLong("elapsed_ms"))
    }

    @Test fun resumesPartialHeaderAndBodyWithoutSendingAnotherRead() {
        val sendHeaderRest = CountDownLatch(1)
        val sendBodyRest = CountDownLatch(1)
        val bodyStarted = CountDownLatch(1)
        withTermuxWorker(peerScenario = { peer, _ ->
            assertEquals(0L, peer.receive().getLong("cursor"))
            val bytes = JSONObject().put("type", "read").put("text", "actual")
                .put("cursor", 0).put("next_cursor", 6).put("running", true).toString().toByteArray()
            val header = java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()
            peer.getOutputStream().write(header, 0, 2)
            assertTrue(sendHeaderRest.await(5, TimeUnit.SECONDS))
            peer.getOutputStream().write(header, 2, 2)
            peer.getOutputStream().write(bytes, 0, 3)
            bodyStarted.countDown()
            assertTrue(sendBodyRest.await(3, TimeUnit.SECONDS))
            peer.getOutputStream().write(bytes, 3, bytes.size - 3)
            assertEquals("stop", peer.receive().getString("op"))
            peer.send(JSONObject().put("type", "stopped").put("exit_code", 0))
        }) { manager ->
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 3000))
            sendHeaderRest.countDown()
            assertTrue(bodyStarted.await(1, TimeUnit.SECONDS))
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 200))
            sendBodyRest.countDown()
            val reply = termuxOperation(manager, readAt(0))
            assertEquals("completed", reply.outcome)
            assertEquals("actual", reply.report?.getString("text"))
            assertEquals(6L, reply.report?.getLong("next_cursor"))
            val stop = termuxOperation(manager, io(JSONObject().put("op", "stop")))
            assertEquals("stopped", stop.report?.getString("type"))
        }
    }

    @Test fun aDifferentCursorDrainsButDoesNotClaimTheEarlierResponse() {
        val respond = CountDownLatch(1)
        withTermuxWorker(peerScenario = { peer, _ ->
            assertEquals(0L, peer.receive().getLong("cursor"))
            assertTrue(respond.await(3, TimeUnit.SECONDS))
            peer.send(JSONObject().put("type", "read").put("cursor", 0).put("text", "old"))
            assertEquals(7L, peer.receive().getLong("cursor"))
            peer.send(JSONObject().put("type", "read").put("cursor", 7).put("text", "next"))
        }) { manager ->
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 200))
            respond.countDown()
            val next = termuxOperation(manager, readAt(7))
            assertEquals("completed", next.outcome)
            assertEquals("next", next.report?.getString("text"))
            assertEquals(7L, next.report?.getLong("cursor"))
        }
    }

    @Test fun malformedResponseToPendingReadPreventsSendingTheNextWrite() {
        val respond = CountDownLatch(1)
        withTermuxWorker(peerScenario = { peer, _ ->
            assertEquals("read", peer.receive().getString("op"))
            assertTrue(respond.await(3, TimeUnit.SECONDS))
            peer.send(JSONObject().put("type", "ack").put("seq", 0))
            assertEquals(-1, peer.getInputStream().read())
        }) { manager ->
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 200))
            respond.countDown()
            val write = io(JSONObject().put("op", "write").put("seq", 0).put("text", "never sent"))
            val result = termuxOperation(manager, write)
            assertEquals("unavailable", result.outcome)
            assertEquals(null, result.report)
        }
    }

    @Test fun aPendingReadDoesNotWriteInputAndStopStillClosesTheWorker() {
        withTermuxWorker(peerScenario = { peer, _ ->
            assertEquals("read", peer.receive().getString("op"))
            assertEquals(-1, peer.getInputStream().read())
        }) { manager ->
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 200))
            val write = io(JSONObject().put("op", "write").put("seq", 0).put("text", "never sent"))
            assertEquals("cancelled", termuxOperation(manager, write, waitMillis = 200).outcome)
            val stop = termuxOperation(manager, io(JSONObject().put("op", "stop")), waitMillis = 200)
            assertEquals("unknown", stop.outcome)
            assertEquals(ProcessIoFailureCause.DEADLINE, stop.ioFailure?.cause)
            assertEquals(null, stop.report)
        }
    }

    @Test fun revocationWhileReadResponseIsPendingClosesTheWorker() {
        val authorized = AtomicBoolean(true)
        val disconnected = CountDownLatch(1)
        withTermuxWorker(authorized = authorized::get, peerScenario = { peer, _ ->
            assertEquals("read", peer.receive().getString("op"))
            assertEquals(-1, peer.getInputStream().read())
            disconnected.countDown()
        }) { manager ->
            val deferred = termuxOperation(manager, readAt(0), waitMillis = 200)
            assertReadPending(deferred)
            authorized.set(false)
            manager.revokeUnauthorized()
            assertTrue(disconnected.await(1, TimeUnit.SECONDS))
            assertFalse(deferred.reportAuthorized())
            assertEquals("unavailable", termuxOperation(manager, readAt(0)).outcome)
        }
    }

    @Test fun terminalWatcherDrainsPendingReadBeforeTakingFinalOutput() {
        val complete = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        withTermuxWorker(outputHandoff = true, peerScenario = { peer, terminal ->
            assertEquals("read", peer.receive().getString("op"))
            assertTrue(complete.await(3, TimeUnit.SECONDS))
            DataOutputStream(terminal.getOutputStream()).apply { writeByte(1); writeInt(9); flush() }
            Thread.sleep(2450)
            peer.send(JSONObject().put("type", "read").put("text", "previous"))
            assertEquals("take_output", peer.receive().getString("op"))
            peer.send(JSONObject().put("type", "snapshot").put("text", "final")
                .put("replacement_widths", "").put("lost_before", 0).put("exit_code", 9).put("signal", JSONObject.NULL)
                .put("accepted_seq", JSONObject.NULL).put("delivered_seq", JSONObject.NULL))
            assertEquals(-1, peer.getInputStream().read())
            disconnected.countDown()
        }) { manager ->
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 200))
            complete.countDown()
            assertTrue(disconnected.await(5, TimeUnit.SECONDS))
            val terminal = termuxOperation(manager, readAt(0))
            assertEquals("completed", terminal.outcome)
            assertEquals("final", terminal.report?.getString("text"))
            assertEquals(9, terminal.report?.getInt("exit_code"))
        }
    }

    @Test fun lostTerminalRecoversNaturalCompletionWithoutControllerReads() {
        val disconnected = CountDownLatch(1)
        val text = "prefix\u0000😀tail"
        withTermuxWorker(outputHandoff = true, peerScenario = { peer, terminal ->
            terminal.close()
            assertEquals("take_output", peer.receive().getString("op"))
            peer.send(JSONObject().put("type", "error").put("error", "output_open"))
            assertEquals("take_output", peer.receive().getString("op"))
            peer.send(recoverySnapshot(text))
            assertEquals(-1, peer.getInputStream().read())
            disconnected.countDown()
        }) { manager ->
            assertTrue("Lost terminal must recover completed worker without controller reads",
                disconnected.await(6, TimeUnit.SECONDS))
            val retained = termuxOperation(manager, readAt(0))
            assertEquals("completed", retained.outcome)
            val page = requireNotNull(retained.report)
            assertEquals(text, page.getString("text"))
            assertEquals(17, page.getInt("exit_code"))
            assertFalse(page.getBoolean("running"))
            assertTrue(page.getBoolean("output_closed"))
            assertEquals(0L, page.getLong("cursor"))
            assertEquals(text.toByteArray(Charsets.UTF_8).size.toLong(), page.getLong("next_cursor"))
            // Handoff does not acknowledge or discard unread output.
            assertEquals(text, termuxOperation(manager, readAt(0)).report?.getString("text"))
            manager.acceptTerminal(id, page, 0)
            val end = page.getLong("next_cursor")
            val empty = termuxOperation(manager, readAt(end))
            assertEquals("", empty.report?.getString("text"))
            manager.acceptTerminal(id, empty.report, end)
            assertEquals("unavailable", termuxOperation(manager, readAt(end)).outcome)
        }
    }

    @Test fun lostTerminalSlowProbePreservesLiveWorkerAndOrdersControllerInput() {
        val partialHeader = CountDownLatch(1)
        val releaseHeader = CountDownLatch(1)
        val partialBody = CountDownLatch(1)
        val releaseBody = CountDownLatch(1)
        val written = CountDownLatch(1)
        withTermuxWorker(outputHandoff = true, peerScenario = { peer, terminal ->
            terminal.close()
            assertEquals("take_output", peer.receive().getString("op"))
            val bytes = JSONObject().put("type", "error").put("error", "output_open")
                .toString().toByteArray(Charsets.UTF_8)
            val header = java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()
            val output = peer.getOutputStream()
            output.write(header, 0, 2); output.flush(); partialHeader.countDown()
            assertTrue(releaseHeader.await(4, TimeUnit.SECONDS))
            output.write(header, 2, 2); output.write(bytes, 0, 7); output.flush(); partialBody.countDown()
            assertTrue(releaseBody.await(5, TimeUnit.SECONDS))
            // No duplicate probe or controller input may pass a pending response.
            peer.soTimeout = 200
            assertThrows(SocketTimeoutException::class.java) { peer.getInputStream().read() }
            peer.soTimeout = 4000
            output.write(bytes, 7, bytes.size - 7); output.flush()
            var request = peer.receive()
            while (request.getString("op") == "take_output") {
                peer.send(JSONObject().put("type", "error").put("error", "output_open"))
                request = peer.receive()
            }
            assertEquals("write", request.getString("op"))
            assertEquals("still live", request.getString("text"))
            assertEquals(0, request.getInt("seq"))
            peer.send(JSONObject().put("type", "ack").put("seq", 0))
            written.countDown()
            assertEquals(-1, peer.getInputStream().read())
        }) { manager ->
            assertTrue(partialHeader.await(3, TimeUnit.SECONDS))
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 100))
            val write = io(JSONObject().put("op", "write").put("seq", 0).put("text", "still live"))
            assertEquals("cancelled", termuxOperation(manager, write, waitMillis = 100).outcome)
            // Cancellation after admission must not discard an older read-only
            // transfer or close a live worker; neither new operation was sent.
            for (request in listOf(readAt(0), write)) {
                var checks = 0
                val cancelled = manager.run(id, "termux", 10533, request, now() + 1000,
                    manager.admission(), operationAllowed = { ++checks < 3 })
                assertEquals("Operation cancellation must preserve the pending recovery", "cancelled", cancelled.outcome)
                assertEquals(3, checks)
            }
            // Pause at the existing pre-progress admission callback so interruption
            // deterministically occurs before another socket operation/new input.
            // InterruptedException takes the same catch path as the recovery sleep.
            val interruptReady = CountDownLatch(1)
            val interruptRelease = CountDownLatch(1)
            val interruptedResult = AtomicReference<PhoneProcesses.Result>()
            val interruptRestored = AtomicBoolean(false)
            val interruptFailure = AtomicReference<Throwable?>()
            val reader = thread(name = "interrupted-recovery-reader", isDaemon = true) {
                var checks = 0
                try {
                    interruptedResult.set(manager.run(id, "termux", 10533, readAt(0), now() + 2000,
                        manager.admission(), operationAllowed = {
                            if (++checks == 3) {
                                interruptReady.countDown()
                                check(interruptRelease.await(2, TimeUnit.SECONDS))
                            }
                            true
                        }))
                    interruptRestored.set(Thread.currentThread().isInterrupted)
                } catch (failure: Throwable) {
                    interruptFailure.set(failure)
                }
            }
            try {
                assertTrue(interruptReady.await(1, TimeUnit.SECONDS))
                reader.interrupt()
                reader.join(1000)
                assertFalse("Interrupted recovery reader did not return", reader.isAlive)
                interruptFailure.get()?.let { throw it }
                assertEquals("Interrupted unsent read must preserve the pending recovery",
                    "cancelled", interruptedResult.get()?.outcome)
                assertTrue("Recovery cancellation must restore the thread interrupt flag", interruptRestored.get())
                assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 100))
            } finally {
                interruptRelease.countDown()
                reader.join(2500)
            }
            releaseHeader.countDown()
            assertTrue(partialBody.await(3, TimeUnit.SECONDS))
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 100))
            // Cross the old two-second watchdog interval without authorizing a kill.
            Thread.sleep(2200)
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 100))
            releaseBody.countDown()
            assertEquals("ack", termuxOperation(manager, write, waitMillis = 1500).report?.getString("type"))
            assertTrue(written.await(1, TimeUnit.SECONDS))
        }
    }

    @Test fun lostTerminalSettlesPendingReadBeforeOutputHandoff() {
        val noOvertake = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        withTermuxWorker(outputHandoff = true, peerScenario = { peer, terminal ->
            assertEquals("read", peer.receive().getString("op"))
            terminal.close()
            peer.soTimeout = 400
            assertThrows(SocketTimeoutException::class.java) { peer.getInputStream().read() }
            peer.soTimeout = 4000
            noOvertake.countDown()
            assertTrue(releaseRead.await(3, TimeUnit.SECONDS))
            peer.send(JSONObject().put("type", "read").put("text", "prefix"))
            assertEquals("take_output", peer.receive().getString("op"))
            peer.send(recoverySnapshot("prefix and unread tail"))
            assertEquals(-1, peer.getInputStream().read())
            disconnected.countDown()
        }) { manager ->
            assertReadPending(termuxOperation(manager, readAt(0), waitMillis = 100))
            assertTrue(noOvertake.await(2, TimeUnit.SECONDS))
            releaseRead.countDown()
            assertTrue(disconnected.await(6, TimeUnit.SECONDS))
            val output = requireNotNull(termuxOperation(manager, readAt(0)).report)
            assertEquals("prefix and unread tail", output.getString("text"))
            assertEquals(0L, output.getLong("cursor"))
            assertEquals(0L, output.getLong("lost_before"))
            assertEquals(17, output.getInt("exit_code"))
        }
    }

    private fun recoverySnapshot(text: String) = JSONObject().put("type", "snapshot").put("text", text)
        .put("replacement_widths", "").put("lost_before", 0).put("exit_code", 17).put("signal", JSONObject.NULL)
        .put("accepted_seq", JSONObject.NULL).put("delivered_seq", JSONObject.NULL)

    private fun assertReadPending(result: PhoneProcesses.Result) {
        assertEquals("completed", result.outcome)
        val page = requireNotNull(result.report)
        assertEquals("error", page.getString("type"))
        assertEquals("read_pending", page.getString("error"))
        assertFalse(page.has("next_cursor"))
        assertFalse(page.has("accepted_seq"))
    }

    private fun readAt(cursor: Long) = io(JSONObject().put("op", "read").put("cursor", cursor))

    private fun termuxOperation(manager: PhoneProcesses, request: PhoneProcessRequest, waitMillis: Long = 1500) =
        manager.run(id, "termux", 10533, request, now() + waitMillis, manager.admission())

    private fun withTermuxWorker(outputHandoff: Boolean = false, authorized: () -> Boolean = { true },
        limits: PhoneProcesses.ResourceLimits = PhoneProcesses.ResourceLimits(),
        peerScenario: (Socket, Socket) -> Unit, exercise: (PhoneProcesses) -> Unit) {
        val ended = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        PhoneProcesses(::now, PhoneProcesses.Launcher { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            val port = boot.getInt("port")
            val nonce = boot.getString("nonce")
            thread(isDaemon = true) {
                try {
                    Socket("127.0.0.1", port).use { peer ->
                        peer.soTimeout = 4000
                        peer.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", nonce))
                        Socket("127.0.0.1", port).use { terminal ->
                            terminal.send(JSONObject().put("type", "terminal_hello").put("uid", uid)
                                .put("nonce", nonce).put("output_handoff", outputHandoff))
                            assertEquals("start", peer.receive().getString("op"))
                            peer.send(JSONObject().put("type", "started").put("uid", uid))
                            assertEquals("read", peer.receive().getString("op"))
                            peer.send(JSONObject().put("type", "read").put("text", "").put("running", true))
                            peerScenario(peer, terminal)
                        }
                    }
                } catch (problem: Throwable) {
                    failure.set(problem)
                } finally {
                    ended.countDown()
                }
            }
            null
        }, limits).use { manager ->
            val started = manager.run(id, "termux", 10533, start(), now() + 3000, manager.admission(), authorized)
            assertEquals("completed", started.outcome)
            manager.acceptTerminal(id, started.report)
            exercise(manager)
        }
        assertTrue(ended.await(2, TimeUnit.SECONDS))
        failure.get()?.let { throw it }
    }

    @Test fun termuxReadDiagnosesUnexpectedResponseWithoutPublishingIt() {
        val invalid = observeFailedTermuxRead(timeoutMillis = 1000) { peer ->
            peer.send(JSONObject().put("type", "ack").put("fixture", "redacted"))
            assertEquals(-1, peer.getInputStream().read())
        }
        assertEquals(ProcessIoPhase.VALIDATE_RESPONSE, invalid.phase)
        assertEquals(ProcessIoFailureCause.INVALID_RESPONSE, invalid.cause)
    }

    private fun observeFailedTermuxRead(timeoutMillis: Long, answer: (Socket) -> Unit): ProcessIoFailure {
        val completed = CountDownLatch(1)
        val workerFailure = AtomicReference<Throwable?>()
        return PhoneProcesses(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                try {
                    Socket("127.0.0.1", boot.getInt("port")).use { peer ->
                        peer.soTimeout = 3000
                        peer.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                        completeTerminalBootstrap(boot, uid)
                        assertEquals("start", peer.receive().getString("op"))
                        peer.send(JSONObject().put("type", "started").put("uid", uid))
                        assertEquals("read", peer.receive().getString("op"))
                        peer.send(JSONObject().put("type", "read").put("text", "").put("running", true))
                        assertEquals("read", peer.receive().getString("op"))
                        answer(peer)
                    }
                } catch (failure: Throwable) {
                    workerFailure.set(failure)
                } finally {
                    completed.countDown()
                }
            }
            null
        }.use { manager ->
            val generation = manager.admission()
            assertEquals("completed", manager.run(id, "termux", 10533, start(), now() + 3000, generation).outcome)
            val read = io(JSONObject().put("op", "read").put("cursor", 0))
            val result = manager.run(id, "termux", 10533, read, now() + timeoutMillis, generation)
            assertEquals("unknown", result.outcome)
            assertEquals(null, result.report)
            assertTrue(completed.await(2, TimeUnit.SECONDS))
            workerFailure.get()?.let { throw it }
            assertEquals("unavailable", manager.run(id, "termux", 10533, read, now() + 1000, generation).outcome)
            requireNotNull(result.ioFailure)
        }
    }

    @Test fun grantRevokedWhileWaitingForInputAckSuppressesTheReceipt() {
        val allowed = AtomicBoolean(true)
        val closed = CountDownLatch(1)
        withBooleanLauncher(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                    worker.soTimeout = 3000
                    worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                    completeTerminalBootstrap(boot, uid)
                    worker.receive()
                    worker.send(JSONObject().put("type", "started").put("uid", uid))
                    worker.receive()
                    worker.send(JSONObject().put("type", "read").put("text", "ready").put("running", true))
                    val write = worker.receive()
                    allowed.set(false)
                    worker.send(JSONObject().put("type", "ack").put("seq", write.getInt("seq")))
                    if (worker.getInputStream().read() == -1) closed.countDown()
                }
            }
            true
        }.use { manager ->
            val started = manager.run(id, "termux", 10533, start(), now() + 3000, manager.admission(), allowed::get)
            assertEquals("completed", started.outcome)
            val write = io(JSONObject().put("op", "write").put("seq", 0).put("text", "queued"))
            val result = manager.run(id, "termux", 10533, write, now() + 1000, manager.admission())
            assertEquals("unknown", result.outcome)
            assertEquals(null, result.report)
            assertEquals(ProcessIoPhase.CHECK_AUTHORIZATION, result.ioFailure?.phase)
            assertEquals(ProcessIoFailureCause.AUTHORIZATION_WITHDRAWN, result.ioFailure?.cause)
            assertTrue(closed.await(1, TimeUnit.SECONDS))
            // A true grant again cannot revive this discarded worker's old receipt.
            allowed.set(true)
            assertFalse(started.reportAuthorized())
            assertEquals("unavailable", manager.run(id, "termux", 10533, write, now() + 1000, manager.admission()).outcome)
        }
    }

    @Test fun checksCapturedGrantAgainAtPublication() {
        val allowed = AtomicBoolean(true)
        val closed = CountDownLatch(1)
        withBooleanLauncher(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                    worker.soTimeout = 3000
                    worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                    completeTerminalBootstrap(boot, uid)
                    worker.receive()
                    worker.send(JSONObject().put("type", "started").put("uid", uid))
                    worker.receive()
                    worker.send(JSONObject().put("type", "read").put("text", "ready").put("running", true))
                    if (worker.getInputStream().read() == -1) closed.countDown()
                }
            }
            true
        }.use { manager ->
            val started = manager.run(id, "android", 11316, start(), now() + 3000, manager.admission(), allowed::get)
            assertEquals("completed", started.outcome)
            assertTrue(started.reportAuthorized())
            allowed.set(false)
            assertFalse(started.reportAuthorized())
            assertTrue(closed.await(1, TimeUnit.SECONDS))
        }
    }

    @Test fun readsOnlyNonnegativeIntegralGenerationFromProcessActions() {
        val request = JSONObject().put("action", "process_start").put("process_generation", 0)
        assertEquals(0L, PhoneAction.generation(request))
        request.put("action", "process_io").put("process_generation", 2147483648L)
        assertEquals(2147483648L, PhoneAction.generation(request))
        assertEquals(null, PhoneAction.generation(request.put("process_generation", -1)))
        assertEquals(null, PhoneAction.generation(request.put("process_generation", 1.5)))
        assertEquals(null, PhoneAction.generation(request.put("process_generation", "1")))
        assertEquals(null, PhoneAction.generation(request.put("action", "shell_exec").put("process_generation", 1)))
    }

    @Test fun rejectsMalformedInputAndPreservesUnicode() {
        val write = io(JSONObject().put("op", "write").put("seq", 0).put("text", "☃")) as PhoneProcessRequest.Io
        assertEquals("☃", write.frame.getString("text"))
        assertFalse(write.frame.has("runner_id"))
        assertThrows(IllegalArgumentException::class.java) {
            io(JSONObject().put("op", "write").put("seq", 0.5).put("text", "x"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            io(JSONObject().put("op", "write").put("seq", 0).put("text", "\ud800"))
        }
        assertThrows(IllegalArgumentException::class.java) { io(JSONObject().put("op", "stop").put("seq", 0)) }
        assertThrows(IllegalArgumentException::class.java) { io(JSONObject().put("op", "read").put("cursor", -1)) }
    }

    @Test fun releasesFinishedWorkerWithoutControllerReadsAndKeepsItsFinalOutput() = withFinishedWorker { manager ->
        fun interact(frame: JSONObject) =
            manager.run(id, "android", 11316, io(frame), now() + 1000, manager.admission())

        fun read(cursor: Long) =
            checkNotNull(interact(JSONObject().put("op", "read").put("cursor", cursor).put("limit", 4)).report)

        fun write(seq: Int, text: String) =
            checkNotNull(interact(JSONObject().put("op", "write").put("seq", seq).put("text", text)).report)

        val first = read(0)
        assertEquals("\ufffd\ufffd", first.getString("text"))
        assertFalse(first.has("output_end"))
        assertEquals(12L, first.getLong("lost_before"))
        assertEquals(15L, first.getLong("next_cursor"))
        assertEquals(9, first.getInt("exit_code"))
        assertFalse(first.getBoolean("running"))
        assertTrue(first.getBoolean("output_closed"))
        assertEquals(1L, first.getLong("accepted_seq"))
        assertEquals(0L, first.getLong("delivered_seq"))
        assertEquals(1L, first.getJSONObject("input_error").getLong("seq"))
        manager.acceptTerminal(id, first, 0)

        assertEquals("invalid_cursor", read(14).getString("error"))
        val literal = read(15)
        assertEquals("\ufffd", literal.getString("text"))
        assertEquals(18L, literal.getLong("next_cursor"))
        manager.acceptTerminal(id, literal, 15)
        assertEquals("invalid_cursor", read(16).getString("error"))
        val astral = read(18)
        assertEquals("😀", astral.getString("text"))
        assertEquals(22L, astral.getLong("next_cursor"))
        manager.acceptTerminal(id, astral, 18)
        assertEquals("invalid_cursor", read(21).getString("error"))
        val tail = read(22)
        assertEquals("\u0000z", tail.getString("text"))
        assertEquals(24L, tail.getLong("next_cursor"))
        manager.acceptTerminal(id, tail, 22)
        assertEquals("ack", write(1, "seed").getString("type"))
        assertEquals("invalid_sequence", write(1, "other").getString("error"))
        assertEquals("input_closed", write(2, "later").getString("error"))

        val empty = read(24)
        assertEquals("", empty.getString("text"))
        assertEquals(24L, empty.getLong("next_cursor"))
        manager.acceptTerminal(id, empty, 24)
        assertEquals("unavailable", interact(JSONObject().put("op", "read").put("cursor", 24)).outcome)
    }

    @Test fun captureFailureSurvivesSnapshotAndNegotiatedPublication() =
        withFinishedWorker(text = "prefix", widths = "", lostBefore = 0, outputEnd = "read_error") { manager ->
            val observations = manager.observations()
            assertEquals(9, observations.finished[id]?.exitCode)
            assertEquals(setOf(id), observations.outputCaptureFailures)
            assertEquals("finished", observations.payload()?.getJSONObject(0)?.getString("state"))
            assertFalse(checkNotNull(observations.payload()).getJSONObject(0).has("output_end"))
            manager.acceptObservations(observations)
            assertTrue(manager.observations().outputCaptureFailures.isEmpty())

            fun page(cursor: Long): JSONObject {
                val request = io(JSONObject().put("op", "read").put("cursor", cursor))
                val result = manager.run(id, "android", 11316, request, now() + 1000, manager.admission())
                assertEquals("completed", result.outcome)
                return checkNotNull(result.report)
            }

            val first = page(0L)
            assertEquals("prefix", first.getString("text"))
            assertEquals(6L, first.getLong("next_cursor"))
            assertEquals(9, first.getInt("exit_code"))
            assertTrue(first.getBoolean("output_closed"))
            assertEquals("read_error", processResultForBridge(first, true)?.getString("output_end"))
            val legacy = checkNotNull(processResultForBridge(first, false))
            assertFalse(legacy.has("output_end"))
            assertEquals("prefix", legacy.getString("text"))
            assertEquals(6L, legacy.getLong("next_cursor"))
            assertEquals(9, legacy.getInt("exit_code"))
            assertEquals("read_error", first.getString("output_end"))
            manager.acceptTerminal(id, first, 0L)

            val empty = page(6L)
            assertEquals("", empty.getString("text"))
            assertEquals(6L, empty.getLong("next_cursor"))
            assertEquals("read_error", empty.getString("output_end"))
            manager.acceptTerminal(id, empty, 6L)
            val request = io(JSONObject().put("op", "read").put("cursor", 6L))
            assertEquals("unavailable",
                manager.run(id, "android", 11316, request, now() + 1000, manager.admission()).outcome)
        }

    @Test fun revokingThePairingReleasesUndrainedFinishedOutput() = withFinishedWorker { manager ->
        val read = io(JSONObject().put("op", "read").put("cursor", 0))
        val old = manager.admission()
        val available = manager.run(id, "android", 11316, read, now() + 1000, old)
        assertEquals("completed", available.outcome)
        assertTrue(available.reportAuthorized())
        manager.revokeRuns()
        assertFalse(available.reportAuthorized())
        assertEquals("cancelled", manager.run(id, "android", 11316, read, now() + 1000, old).outcome)
        assertEquals("unavailable", manager.run(id, "android", 11316, read, now() + 1000, manager.admission()).outcome)
    }

    @Test fun retainsMaximumEscapedOutputAfterWorkerExit() =
        withFinishedWorker(text = "\u0000".repeat(65536), widths = "", lostBefore = 0) { manager ->
            assertEquals(9, manager.observations().finished[id]?.exitCode)
            var cursor = 0L
            while (cursor < 65536) {
                val read = io(JSONObject().put("op", "read").put("cursor", cursor).put("limit", 16384))
                val result = manager.run(id, "android", 11316, read, now() + 1000, manager.admission())
                assertEquals("completed", result.outcome)
                val page = checkNotNull(result.report)
                val next = page.getLong("next_cursor")
                assertTrue(next in (cursor + 1)..65536L)
                assertEquals("\u0000".repeat((next - cursor).toInt()), page.getString("text"))
                manager.acceptTerminal(id, page, cursor)
                cursor = next
            }
            assertEquals(65536L, cursor)
        }

    @Test fun defaultBudgetReservesLargestSnapshotWithoutIncreasingByteOrHandleCaps() {
        val limits = PhoneProcesses.ResourceLimits()
        val reservation = PhoneProcesses.ResourceLimits.outputReservationBytes
        assertEquals(400L * 1024, reservation)
        assertEquals(48L * 1024 * 1024, limits.outputBytes)
        assertEquals(256, limits.runners)
        assertEquals(122L, limits.outputBytes / reservation)
        assertTrue(122L * reservation <= limits.outputBytes)
        assertTrue(123L * reservation > limits.outputBytes)
    }

    @Test fun retirementClearsPendingBuffersAndKeepsChargeUntilInFlightHolderReturns() {
        // The two ordered reader kinds must obey the same retirement invariant.
        for (outputRecovery in listOf(false, true)) {
            val allowed = AtomicBoolean(true)
            val armed = AtomicBoolean(false)
            val checks = java.util.concurrent.atomic.AtomicInteger()
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val partial = CountDownLatch(1)
            val exchangeDone = CountDownLatch(1)
            val reservation = PhoneProcesses.ResourceLimits.outputReservationBytes
            var exchange: Thread? = null
            val readerThread = if (outputRecovery) "phone-worker-output" else "pending-buffer-reader"
            withTermuxWorker(outputHandoff = outputRecovery,
                limits = PhoneProcesses.ResourceLimits(2, reservation),
                authorized = {
                    if (armed.get() && Thread.currentThread().name == readerThread && checks.incrementAndGet() == 2) {
                        entered.countDown()
                        check(release.await(3, TimeUnit.SECONDS))
                    }
                    allowed.get()
                }, peerScenario = { peer, terminal ->
                    if (outputRecovery) terminal.close()
                    assertEquals(if (outputRecovery) "take_output" else "read", peer.receive().getString("op"))
                    DataOutputStream(peer.getOutputStream()).apply {
                        writeInt(if (outputRecovery) 400 * 1024 else 28 * 1024)
                        write("{\"type\"".toByteArray())
                        flush()
                    }
                    partial.countDown()
                    assertEquals(-1, peer.getInputStream().read())
                }) { manager ->
                try {
                    if (!outputRecovery) assertReadPending(termuxOperation(manager, readAt(0), 100))
                    assertTrue(partial.await(3, TimeUnit.SECONDS))
                    val runner = synchronized(registryLock(manager)) {
                        @Suppress("UNCHECKED_CAST")
                        (privateField(manager, "runs") as Map<String, Any>).getValue(id)
                    }
                    val field = if (outputRecovery) "pendingOutputTransfer" else "pendingTermuxRead"
                    assertEventually("Pending body was not allocated") {
                        val pending = privateField(runner, field)
                        pending != null && privateField(privateField(pending, "response")!!, "body") != null
                    }
                    val pending = privateField(runner, field)!!
                    armed.set(true)
                    if (!outputRecovery) exchange = thread(name = readerThread, isDaemon = true) {
                        try { termuxOperation(manager, readAt(0), 2000) }
                        finally { exchangeDone.countDown() }
                    }
                    // Both paths have taken a local pending reference before this
                    // authorization callback. Revocation must not refund it early.
                    assertTrue(entered.await(3, TimeUnit.SECONDS))
                    allowed.set(false)
                    manager.revokeUnauthorized()
                    assertEquals(null, privateField(runner, "pendingTermuxRead"))
                    assertEquals(null, privateField(runner, "pendingOutputTransfer"))
                    assertEquals(1, reservationCount(manager))
                    val refused = manager.run("f".repeat(32), "termux", 10533, start(), now() + 1000, manager.admission())
                    assertEquals(ProcessStartFailure.RESOURCE_CAPACITY, refused.startFailure)
                    // Simulate a delayed publisher holding the old reference: the
                    // closed guard must reject it and must not resurrect the field.
                    val install = runner.javaClass.getDeclaredMethod(
                        if (outputRecovery) "installOutput" else "installRead", pending.javaClass)
                    install.isAccessible = true
                    assertEquals(false, install.invoke(runner, pending))
                    assertEquals(null, privateField(runner, field))
                    release.countDown()
                    if (!outputRecovery) assertTrue(exchangeDone.await(2, TimeUnit.SECONDS))
                    assertEventually("Closed reader retained its output reservation") { reservationCount(manager) == 0 }
                    assertEquals(null, privateField(runner, field))
                    assertEventually("Revoked worker did not close its terminal channel") {
                        manager.observations().retired.containsKey(id)
                    }
                    val retired = manager.observations()
                    assertTrue(retired.retired.containsKey(id))
                    manager.acceptObservations(retired)
                    manager.acceptObservations(retired)
                    assertEquals(0, reservationCount(manager))
                } finally {
                    armed.set(false)
                    release.countDown()
                    exchange?.join(2500)
                }
            }
        }
    }

    private fun privateField(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)

    private fun registryLock(manager: PhoneProcesses) = privateField(manager, "lock")!!

    private fun reservationCount(manager: PhoneProcesses): Int = synchronized(registryLock(manager)) {
        (privateField(manager, "outputReservations") as Set<*>).size
    }

    private fun assertEventually(message: String, condition: () -> Boolean) {
        val until = now() + 2000
        while (!condition() && now() < until) Thread.sleep(5)
        assertTrue(message, condition())
    }

    @Test fun resourceBudgetsRejectBeforeLaunchAndReleaseFailedHandshakeReservations() {
        val unit = PhoneProcesses.ResourceLimits.outputReservationBytes
        // Exercise the count and byte gates independently, while a launch is pending.
        for (limits in listOf(PhoneProcesses.ResourceLimits(1, 2 * unit), PhoneProcesses.ResourceLimits(2, unit))) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val launches = java.util.concurrent.atomic.AtomicInteger()
            val outcome = AtomicReference<PhoneProcesses.Result>()
            PhoneProcesses(::now, { _, _, _, _ ->
                launches.incrementAndGet()
                entered.countDown()
                check(release.await(2, TimeUnit.SECONDS))
                ProcessStartFailure.WORKER_LAUNCH_REJECTED
            }, limits).use { manager ->
                val running = thread(isDaemon = true) {
                    outcome.set(manager.run(id, "android", 11316, start(), now() + 5000, manager.admission()))
                }
                try {
                    assertTrue(entered.await(1, TimeUnit.SECONDS))
                    repeat(10) {
                        val refused = manager.run("f".repeat(32), "android", 11316, start(), now() + 1000, manager.admission())
                        assertEquals("unavailable", refused.outcome)
                        assertEquals(ProcessStartFailure.RESOURCE_CAPACITY, refused.startFailure)
                    }
                    assertEquals(1, launches.get())
                } finally {
                    release.countDown()
                    running.join(2000)
                }
                assertFalse(running.isAlive)
                assertEquals(ProcessStartFailure.WORKER_LAUNCH_REJECTED, outcome.get()?.startFailure)
                repeat(3) {
                    val failed = manager.run("f".repeat(32), "android", 11316, start(), now() + 1000, manager.admission())
                    assertEquals(ProcessStartFailure.WORKER_LAUNCH_REJECTED, failed.startFailure)
                }
                assertEquals(4, launches.get())
            }
        }
    }

    @Test fun outputHandoffStaysChargedUntilDrainAcknowledgementAndDuplicateAckDoesNotReleaseTwice() =
        withFinishedWorker(text = "kept", widths = "", lostBefore = 0,
            limits = PhoneProcesses.ResourceLimits(2, PhoneProcesses.ResourceLimits.outputReservationBytes)) { manager ->
            fun launch() = manager.run("f".repeat(32), "android", 11316, start(), now() + 3000, manager.admission())
            fun read(cursor: Int) = manager.run(id, "android", 11316,
                io(JSONObject().put("op", "read").put("cursor", cursor)), now() + 1000, manager.admission())

            assertEquals(ProcessStartFailure.RESOURCE_CAPACITY, launch().startFailure)
            val kept = read(0)
            assertEquals("kept", kept.report?.getString("text"))
            manager.acceptTerminal(id, kept.report, 0)
            val drain = read(4)
            assertEquals("", drain.report?.getString("text"))
            // The receipt has not been acknowledged. Pressure must neither discard
            // output nor replay a launch; the same terminal read remains available.
            repeat(3) {
                assertEquals(ProcessStartFailure.RESOURCE_CAPACITY, launch().startFailure)
                assertTrue(drain.reportAuthorized())
                assertEquals(drain.report.toString(), read(4).report.toString())
            }
            manager.acceptTerminal(id, drain.report, 4)
            manager.acceptTerminal(id, drain.report, 4)
            val replacement = launch()
            assertEquals("completed", replacement.outcome)
            assertTrue(replacement.reportAuthorized())
            // The duplicate old acknowledgement did not mint another reservation.
            val excess = manager.run("e".repeat(32), "android", 11316, start(), now() + 1000, manager.admission())
            assertEquals(ProcessStartFailure.RESOURCE_CAPACITY, excess.startFailure)
            manager.revokeRuns()
            assertFalse(replacement.reportAuthorized())
            assertEquals("completed", launch().outcome)
        }

    @Test fun retiredOutputReleasesBytesButKeepsItsHandleUntilObservationAcceptance() {
        for (handleLimit in 1..2) {
            val allowed = AtomicBoolean(true)
            withFinishedWorker(text = "kept", widths = "", lostBefore = 0,
                limits = PhoneProcesses.ResourceLimits(handleLimit, PhoneProcesses.ResourceLimits.outputReservationBytes),
                authorized = allowed::get) { manager ->
                allowed.set(false)
                manager.revokeUnauthorized()
                fun launch() = manager.run("f".repeat(32), "android", 11316, start(), now() + 3000, manager.admission())
                if (handleLimit == 1) assertEquals(ProcessStartFailure.RESOURCE_CAPACITY, launch().startFailure)
                else assertEquals("completed", launch().outcome)
                val retired = manager.observations()
                assertTrue(retired.retired.containsKey(id))
                manager.acceptObservations(retired)
                manager.acceptObservations(retired)
                if (handleLimit == 1) assertEquals("completed", launch().outcome)
                val excess = manager.run("e".repeat(32), "android", 11316, start(), now() + 1000, manager.admission())
                assertEquals(ProcessStartFailure.RESOURCE_CAPACITY, excess.startFailure)
            }
        }
    }

    @Test fun retiredCaptureFailureMarksHistoryWithoutChangingSuccessfulExit() {
        val allowed = AtomicBoolean(true)
        val history = PhoneCommandHistory(enqueueMain = {})
        val transcript = PhoneSessionTranscript(history.startSession())
        transcript.queue(PhoneAction(id, "android", "process_start", process = start()))
        withFinishedWorker(text = "prefix", widths = "", lostBefore = 0,
            authorized = allowed::get, outputEnd = "read_error", exitCode = 0,
            onStarted = { transcript.finish(id, it.outcome, it.report, "process_result") },
            beforeSnapshot = { manager ->
                val exit = manager.observations()
                assertEquals(0, exit.finished[id]?.exitCode)
                assertTrue(exit.outputCaptureFailures.isEmpty())
                manager.acceptObservations(exit)
                transcript.observe(exit)
            }) { manager ->
                assertEquals(0, history.snapshot().single().exitCode)
                assertFalse(history.snapshot().single().outputOmitted)
                val read = readAt(0)
                val readId = "read-before-retirement"
                transcript.queue(PhoneAction(readId, "android", "process_io", process = read))
                transcript.dispatched(readId)
                // No poll has acknowledged the capture failure before retirement drops its bytes.
                allowed.set(false)
                manager.revokeUnauthorized()
                val unavailable = manager.run(readId, "android", 11316, read, now() + 1000, manager.admission())
                assertEquals("unavailable", unavailable.outcome)
                transcript.finish(readId, unavailable.outcome, unavailable.report, "process_result")
                assertFalse(history.snapshot().single().outputOmitted)
                assertEquals(0, history.snapshot().single().exitCode)
                val retired = manager.observations()
                assertEquals(0, retired.retired[id]?.exitCode)
                assertEquals(setOf(id), retired.outputCaptureFailures)
                manager.acceptObservations(retired)
                transcript.observe(retired)

                val row = history.snapshot().single()
                assertTrue(row.outputOmitted)
                assertEquals(PhoneCommandPhase.SUCCEEDED, row.phase)
                assertEquals(0, row.exitCode)
                assertEquals(null, row.output)
                assertTrue(manager.observations().outputCaptureFailures.isEmpty())
            }
    }

    @Test fun retirementDuringSnapshotHandoffKeepsExitWithoutReattachingOutput() {
        val allowed = AtomicBoolean(true)
        val partialSnapshot = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        withTermuxWorker(outputHandoff = true, authorized = allowed::get, peerScenario = { peer, terminal ->
            DataOutputStream(terminal.getOutputStream()).apply {
                writeByte(1)
                writeInt(0)
                flush()
            }
            assertEquals("take_output", peer.receive().getString("op"))
            val snapshot = recoverySnapshot("unadmitted prefix").put("exit_code", 0).put("output_end", "read_error")
                .toString().toByteArray(Charsets.UTF_8)
            DataOutputStream(peer.getOutputStream()).apply {
                writeInt(snapshot.size)
                write(snapshot, 0, snapshot.size - 1)
                flush()
            }
            partialSnapshot.countDown()
            try {
                // Retirement can close with part of the just-flushed frame still unread.
                assertEquals(-1, peer.getInputStream().read())
            } catch (failure: SocketException) {
                if (failure.message !in setOf("Connection reset", "Connection reset by peer")) throw failure
            } finally {
                // withTermuxWorker propagates peer failures after the exercise returns.
                disconnected.countDown()
            }
        }) { manager ->
            assertTrue(partialSnapshot.await(3, TimeUnit.SECONDS))
            allowed.set(false)
            manager.revokeUnauthorized()
            assertTrue(disconnected.await(3, TimeUnit.SECONDS))
            val retired = manager.observations()
            assertEquals(0, retired.retired[id]?.exitCode)
            assertTrue(retired.outputCaptureFailures.isEmpty())
            manager.acceptObservations(retired)
            allowed.set(true)
            val stale = termuxOperation(manager, readAt(0))
            assertEquals("unavailable", stale.outcome)
            assertEquals(null, stale.report)
            assertTrue(manager.observations().retired.isEmpty())
        }
    }

    @Test fun lostStartResultAckRetiresBeforeLocalAcceptanceWithoutRepublishing() {
        val allowed = AtomicBoolean(true)
        lateinit var started: PhoneProcesses.Result
        withFinishedWorker(text = "kept", widths = "", lostBefore = 0,
            limits = PhoneProcesses.ResourceLimits(1, PhoneProcesses.ResourceLimits.outputReservationBytes),
            authorized = allowed::get, acknowledgeStart = false, onStarted = { started = it }) { manager ->
            val generation = manager.admission()
            val delivery = PhoneResultDelivery(started.report, started.reportAuthorized, started.reportAuthorized)
            var packets = 0
            assertTrue(runCatching {
                delivery.send { admitted, packet ->
                    assertTrue(admitted)
                    assertEquals("started", packet!!.getString("type"))
                    assertTrue(packet.getBoolean("running"))
                    publishStartForControl(manager, generation, packet) {
                        packets++ // Fake bridge accepted this packet; its ACK was lost.
                        throw IOException("lost START result acknowledgement")
                    }
                }
            }.exceptionOrNull() is IOException)
            allowed.set(false)
            assertTrue(runCatching {
                delivery.send { _, _ -> error("Never publish after grant withdrawal") }
            }.exceptionOrNull() is PhoneResultAuthorizationLost)
            withdrawStartForControl(manager, generation)
            val retired = manager.observations()
            assertTrue("Lost START result ACK must retain a retirement observation before local acceptance",
                retired.retired.containsKey(id))
            assertTrue(retired.finished.isEmpty())
            assertEquals(1, packets)
            val replacementId = "f".repeat(32)
            assertEquals(ProcessStartFailure.RESOURCE_CAPACITY,
                manager.run(replacementId, "android", 11316, start(), now() + 1000, generation).startFailure)
            manager.acceptObservations(retired)
            manager.acceptObservations(retired)
            // A late START result ACK cannot resurrect the already retired local run.
            manager.acceptTerminal(id, started.report)
            assertTrue(manager.observations().retired.isEmpty())
            // Passing the capacity gate is enough; deny this fake replacement before launch.
            assertEquals(ProcessStartFailure.WORKER_LAUNCH_REJECTED,
                manager.run(replacementId, "android", 11316, start(), now() + 1000, generation,
                    authorized = { false }).startFailure)
        }
    }

    @Test fun retirementWaitsOnlyForLocalPublicationThenKeepsItsTombstone() {
        val allowed = AtomicBoolean(true)
        withFinishedWorker(text = "kept", widths = "", lostBefore = 0,
            authorized = allowed::get, acknowledgeStart = false) { manager ->
            val generation = manager.admission()
            assertTrue(runCatching {
                publishStartForControl(manager, generation) {
                    allowed.set(false)
                    manager.revokeUnauthorized()
                    assertTrue(manager.observations().retired.isEmpty())
                    throw IOException("remote commit still unknown")
                }
            }.exceptionOrNull() is IOException)
            val retired = manager.observations()
            assertTrue(retired.retired.containsKey(id))
            manager.acceptObservations(retired)
            assertTrue(manager.observations().retired.isEmpty())
        }
    }

    @Test fun neverPublishedStartAndPairRevocationDoNotLeaveTombstones() {
        val allowed = AtomicBoolean(true)
        withFinishedWorker(text = "kept", widths = "", lostBefore = 0,
            authorized = allowed::get, acknowledgeStart = false) { manager ->
            withdrawStartForControl(manager, manager.admission())
            assertTrue(manager.observations().retired.isEmpty())
        }
        withFinishedWorker(text = "kept", widths = "", lostBefore = 0,
            acknowledgeStart = false) { manager ->
            val old = manager.admission()
            publishStartForControl(manager, old) {
                manager.revokeRuns()
                assertFalse(manager.isCurrent(old))
            }
            withdrawStartForControl(manager, old)
            assertTrue(manager.observations().retired.isEmpty())
        }
    }

    @Test fun intactGrantRetriesIdenticalStartAndAcceptsNormally() {
        lateinit var started: PhoneProcesses.Result
        withFinishedWorker(text = "kept", widths = "", lostBefore = 0,
            acknowledgeStart = false, onStarted = { started = it }) { manager ->
            val generation = manager.admission()
            val delivery = PhoneResultDelivery(started.report, started.reportAuthorized, started.reportAuthorized)
            val packets = mutableListOf<String>()
            assertTrue(runCatching {
                delivery.send { _, packet -> publishStartForControl(manager, generation) {
                    packets += packet.toString()
                    throw IOException("lost ACK")
                } }
            }.exceptionOrNull() is IOException)
            assertTrue(delivery.send { _, packet -> publishStartForControl(manager, generation) {
                packets += packet.toString()
            } })
            assertEquals(2, packets.size)
            assertEquals(packets[0], packets[1])
            manager.acceptTerminal(id, started.report)
            assertTrue(started.reportAuthorized())
            assertTrue(manager.observations().retired.isEmpty())
        }
    }

    // The negative control uses these identical test bytes with the parent manager.
    // Absent APIs preserve the parent's send/discard path; assertions still demand retirement.
    private fun publishStartForControl(manager: PhoneProcesses, generation: Long,
        report: JSONObject = JSONObject().put("type", "started"), send: () -> Unit) {
        val method = manager.javaClass.methods.singleOrNull { it.name == "withStartPublication" }
        if (method == null) send() else try {
            method.invoke(manager, id, generation, report, send)
        } catch (failure: InvocationTargetException) { throw failure.targetException }
    }

    private fun withdrawStartForControl(manager: PhoneProcesses, generation: Long) {
        val method = manager.javaClass.methods.singleOrNull { it.name == "withdrawStartPublication" }
        if (method == null) manager.discard(id) else try {
            method.invoke(manager, id, generation)
        } catch (failure: InvocationTargetException) { throw failure.targetException }
    }

    private fun withFinishedWorker(
        text: String = "\ufffd\ufffd\ufffd😀\u0000z",
        widths: String = "123",
        lostBefore: Int = 12,
        limits: PhoneProcesses.ResourceLimits = PhoneProcesses.ResourceLimits(),
        authorized: () -> Boolean = { true },
        acknowledgeStart: Boolean = true,
        onStarted: (PhoneProcesses.Result) -> Unit = {},
        outputEnd: String? = null,
        exitCode: Int = 9,
        beforeSnapshot: ((PhoneProcesses) -> Unit)? = null,
        test: (PhoneProcesses) -> Unit,
    ) {
        val finish = CountDownLatch(1)
        val snapshotRequested = CountDownLatch(1)
        val sendSnapshot = CountDownLatch(if (beforeSnapshot == null) 0 else 1)
        val disconnected = CountDownLatch(1)
        val caught = AtomicReference<Throwable?>()
        withBooleanLauncher(::now, limits) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            val port = boot.getInt("port")
            val nonce = boot.getString("nonce")
            thread(isDaemon = true) {
                try {
                    Socket("127.0.0.1", port).use { worker ->
                        worker.soTimeout = 3000
                        worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", nonce))
                        Socket("127.0.0.1", port).use { terminal ->
                            terminal.send(JSONObject().put("type", "terminal_hello").put("uid", uid).put("nonce", nonce)
                                .put("output_handoff", true))
                            assertEquals("start", worker.receive().getString("op"))
                            worker.send(JSONObject().put("type", "started").put("uid", uid))
                            assertEquals("read", worker.receive().getString("op"))
                            worker.send(JSONObject().put("type", "read").put("text", "").put("running", true)
                                .put("output_closed", false).put("cursor", 0).put("next_cursor", 0).put("lost_before", 0))
                            assertTrue(finish.await(2, TimeUnit.SECONDS))
                            DataOutputStream(terminal.getOutputStream()).apply {
                                writeByte(1)
                                writeInt(exitCode)
                                flush()
                            }
                        }
                        assertEquals("take_output", worker.receive().getString("op"))
                        snapshotRequested.countDown()
                        assertTrue(sendSnapshot.await(3, TimeUnit.SECONDS))
                        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("seed".toByteArray())
                        worker.send(JSONObject().put("type", "snapshot").put("text", text)
                            .put("replacement_widths", widths).put("lost_before", lostBefore)
                            .put("output_end", outputEnd)
                            .put("accepted_seq", 1).put("delivered_seq", 0)
                            .put("input_error", JSONObject().put("seq", 1).put("error", "write_failed"))
                            .put("last_input_sha256", JSONArray(digest.map { it.toInt() and 255 }))
                            .put("exit_code", exitCode).put("signal", JSONObject.NULL))
                        assertEquals(-1, worker.getInputStream().read())
                        disconnected.countDown()
                    }
                } catch (failure: Throwable) {
                    caught.set(failure)
                }
            }
            true
        }.use { manager ->
            val started = manager.run(id, "android", 11316, start(), now() + 3000, manager.admission(), authorized)
            assertEquals("completed", started.outcome)
            if (acknowledgeStart) manager.acceptTerminal(id, started.report)
            onStarted(started)
            finish.countDown()
            if (beforeSnapshot != null) {
                try {
                    assertTrue(snapshotRequested.await(3, TimeUnit.SECONDS))
                    beforeSnapshot(manager)
                } finally {
                    sendSnapshot.countDown()
                }
            }
            assertTrue("Finished worker kept its command socket open", disconnected.await(2, TimeUnit.SECONDS))
            caught.get()?.let { throw it }
            test(manager)
        }
    }

    private fun start() = PhoneProcessRequest.parse("process_start", JSONObject().put("executable", "/system/bin/cat")
        .put("argv", JSONArray()).put("cwd", "/data/local/tmp").put("yield_ms", 0).put("limit", 16384))

    private fun io(body: JSONObject) = PhoneProcessRequest.parse("process_io", body.put("runner_id", id))

    private fun completeTerminalBootstrap(boot: JSONObject, uid: Int, outputHandoff: Boolean = false) {
        assertTrue(boot.getBoolean("report_terminal"))
        Socket("127.0.0.1", boot.getInt("port")).use { terminal ->
            terminal.send(JSONObject().put("type", "terminal_hello").put("uid", uid).put("nonce", boot.getString("nonce"))
                .put("output_handoff", outputHandoff))
        }
    }

    private fun Socket.receive(): JSONObject {
        val input = DataInputStream(getInputStream())
        val bytes = ByteArray(input.readInt()).also(input::readFully)
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }

    private fun Socket.send(message: JSONObject) {
        val bytes = message.toString().toByteArray(Charsets.UTF_8)
        DataOutputStream(getOutputStream()).apply { writeInt(bytes.size); write(bytes); flush() }
    }

    private fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    private companion object { const val id = "12ab12ab12ab12ab12ab12ab12ab12ab" }
}
