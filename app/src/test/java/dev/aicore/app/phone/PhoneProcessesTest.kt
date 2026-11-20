package dev.aicore.app.phone

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
        PhoneProcesses(::now) { target, uid, config ->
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
            assertEquals("ack", manager.run(id, "android", 11316, write, now() + 1000, manager.admission()).report?.getString("type"))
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
        val returned = AtomicReference<ShellResult?>()
        val manager = PhoneProcesses(::now) { _, _, _ -> launching.countDown(); true }
        val admission = manager.admission()
        val task = thread(isDaemon = true) {
            returned.set(manager.run(id, "android", 11316, start(), now() + 6000, admission))
        }
        try {
            assertTrue(launching.await(2, TimeUnit.SECONDS))
        } finally { manager.close() }
        task.join(2000)
        assertFalse(task.isAlive)
        assertEquals("unknown", returned.get()?.outcome)
        assertEquals("cancelled", manager.run(id, "android", 11316, start(), now() + 1000, manager.admission()).outcome)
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
