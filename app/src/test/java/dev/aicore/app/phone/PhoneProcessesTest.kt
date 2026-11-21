package dev.aicore.app.phone

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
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
    @Test fun routesOnlyToTheAuthenticatedSessionWorker() {
        val disconnected = CountDownLatch(1)
        val caught = AtomicReference<Throwable?>()
        PhoneProcesses(::now) { target, uid, config, _ ->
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
                        assertEquals("start", worker.receive().getString("op"))
                        worker.send(JSONObject().put("type", "started").put("uid", uid))
                        assertEquals("read", worker.receive().getString("op"))
                        worker.send(JSONObject().put("type", "read").put("text", "ready").put("running", true))
                        val write = worker.receive()
                        assertEquals("write", write.getString("op"))
                        assertEquals("input 雪\u0000", write.getString("text"))
                        worker.send(JSONObject().put("type", "ack").put("seq", write.getInt("seq")))
                        assertEquals(-1, worker.getInputStream().read())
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
            assertEquals("ack", accepted.report?.getString("type"))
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
        val manager = PhoneProcesses(::now) { _, _, _, _ -> launching.countDown(); true }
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
        PhoneProcesses(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                    worker.soTimeout = 3000
                    stillUnlocked.set(false)
                    worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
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

    @Test fun evictsOldestObservedTerminalWorkerAtCapacity() {
        val firstDisconnected = CountDownLatch(1)
        var startup = 0
        PhoneProcesses(::now) { _, uid, config, _ ->
            val index = startup++
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                runCatching {
                    Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                        worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
                        assertEquals("start", worker.receive().getString("op"))
                        worker.send(JSONObject().put("type", "started").put("uid", uid))
                        while (worker.receive().getString("op") == "read") {
                            worker.send(JSONObject().put("type", "read").put("text", "").put("running", false)
                                .put("output_closed", true).put("exit_code", 0))
                        }
                    }
                }
                if (index == 0) firstDisconnected.countDown()
            }
            true
        }.use { manager ->
            repeat(17) { index ->
                val newId = index.toString(16).padStart(32, '0')
                val result = manager.run(newId, "android", 11316, start(), now() + 3000, manager.admission())
                assertEquals("completed", result.outcome)
                manager.acceptTerminal(newId, result.report)
            }
            assertTrue(firstDisconnected.await(1, TimeUnit.SECONDS))
            val read = JSONObject().put("op", "read").put("cursor", 0)
            val expired = PhoneProcessRequest.Io("0".repeat(32), "read", read)
            val retained = PhoneProcessRequest.Io("0".repeat(31) + "1", "read", read)
            assertEquals("unavailable", manager.run(id, "android", 11316, expired, now() + 1000, manager.admission()).outcome)
            assertEquals("completed", manager.run(id, "android", 11316, retained, now() + 1000, manager.admission()).outcome)
        }
    }

    @Test fun unresponsivePeerCannotPinTheCommandDispatcher() {
        val finish = CountDownLatch(1)
        val ready = CountDownLatch(1)
        try {
            PhoneProcesses(::now) { _, uid, config, _ ->
                val boot = JSONObject(config.toString(Charsets.UTF_8))
                thread(isDaemon = true) {
                    Socket().use { peer ->
                        peer.receiveBufferSize = 1024
                        peer.connect(InetSocketAddress("127.0.0.1", boot.getInt("port")))
                        peer.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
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

    @Test fun grantRevokedWhileWaitingForInputAckSuppressesTheReceipt() {
        val allowed = AtomicBoolean(true)
        val closed = CountDownLatch(1)
        PhoneProcesses(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                    worker.soTimeout = 3000
                    worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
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
            val started = manager.run(id, "android", 11316, start(), now() + 3000, manager.admission(), allowed::get)
            assertEquals("completed", started.outcome)
            val write = io(JSONObject().put("op", "write").put("seq", 0).put("text", "queued"))
            val result = manager.run(id, "android", 11316, write, now() + 1000, manager.admission())
            assertEquals("unknown", result.outcome)
            assertEquals(null, result.report)
            assertTrue(closed.await(1, TimeUnit.SECONDS))
            // A true grant again cannot revive this discarded worker's old receipt.
            allowed.set(true)
            assertFalse(started.reportAuthorized())
            assertEquals("unavailable", manager.run(id, "android", 11316, write, now() + 1000, manager.admission()).outcome)
        }
    }

    @Test fun checksCapturedGrantAgainAtPublication() {
        val allowed = AtomicBoolean(true)
        val closed = CountDownLatch(1)
        PhoneProcesses(::now) { _, uid, config, _ ->
            val boot = JSONObject(config.toString(Charsets.UTF_8))
            thread(isDaemon = true) {
                Socket("127.0.0.1", boot.getInt("port")).use { worker ->
                    worker.soTimeout = 3000
                    worker.send(JSONObject().put("type", "hello").put("uid", uid).put("nonce", boot.getString("nonce")))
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

    private fun start() = PhoneProcessRequest.parse("process_start", JSONObject().put("executable", "/system/bin/cat")
        .put("argv", JSONArray()).put("cwd", "/data/local/tmp").put("yield_ms", 0).put("limit", 16384))

    private fun io(body: JSONObject) = PhoneProcessRequest.parse("process_io", body.put("runner_id", id))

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
