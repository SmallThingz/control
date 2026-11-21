package dev.aicore.app.phone

import java.io.Closeable
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/** Owns the phone-local workers for a single admitted bridge session. */
internal class PhoneProcesses(private val now: () -> Long, private val launcher: Launcher) : Closeable {
    fun interface Launcher {
        fun launch(target: String, uid: Int, configuration: ByteArray, active: () -> Boolean): Boolean
    }

    class Result(val outcome: String, val report: JSONObject? = null, val reportAuthorized: () -> Boolean = { true })

    data class Termination(val exitCode: Int?, val signal: Int?)

    class Observations(val generation: Long, val finished: Map<String, Termination>, val retired: Map<String, Termination?>) {
        fun payload(): JSONArray? {
            if (finished.isEmpty() && retired.isEmpty()) return null
            return JSONArray().apply {
                finished.keys.forEach { put(JSONObject().put("id", it).put("state", "finished")) }
                retired.keys.forEach { put(JSONObject().put("id", it).put("state", "retired")) }
            }
        }
    }

    private val lock = Any()
    private val runs = mutableMapOf<String, Runner>()
    private val retiring = mutableMapOf<String, Runner>()
    private var closed = false
    private var generation = 0L

    fun admission(): Long = synchronized(lock) { generation }
    fun isCurrent(admitted: Long): Boolean = synchronized(lock) { !closed && generation == admitted }

    // The bridge orders requests for one runner. Independent runners and revocation may overlap.
    fun run(id: String, target: String, uid: Int, request: PhoneProcessRequest, deadline: Long, admitted: Long,
        authorized: () -> Boolean = { true }, operationAllowed: () -> Boolean = { true }): Result {
        if (now() >= deadline || !isCurrent(admitted)) return Result("cancelled")
        if (!operationAllowed()) return Result("cancelled")
        return when (request) {
            is PhoneProcessRequest.Start -> start(id, target, uid, request, deadline, admitted, authorized, operationAllowed)
            is PhoneProcessRequest.Io -> interact(target, uid, request, deadline, operationAllowed)
        }
    }

    private fun start(id: String, target: String, uid: Int, request: PhoneProcessRequest.Start, deadline: Long,
        admitted: Long, authorized: () -> Boolean, operationAllowed: () -> Boolean): Result {
        val runner = synchronized(lock) {
            if (closed || generation != admitted) return Result("cancelled")
            if (id in runs || id in retiring) return Result("unavailable")
            Runner(target, uid, authorized).also { runs[id] = it }
        }
        var started = false
        var startAttempted = false
        fun incomplete() = Result(when {
            startAttempted -> "unknown"
            !isCurrent(admitted) -> "cancelled"
            else -> "unavailable"
        })
        try {
            val startupDeadline = minOf(deadline, now() + startupTimeout)
            val nonce = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            val channel = ServerSocketChannel.open()
            val server = try {
                channel.bind(InetSocketAddress(loopback, 0), 4).socket()
            } catch (failure: Exception) {
                channel.closeQuietly()
                throw failure
            }
            if (!runner.attachServer(server)) return Result("cancelled")
            val config = request.command.json().put("uid", uid).put("port", server.localPort).put("nonce", nonce)
                .put("report_terminal", true).toString().toByteArray(Charsets.UTF_8)
            val active = { now() < startupDeadline && runner.isOpen() && runner.isAuthorized() && operationAllowed() }
            val dispatched = try {
                active() && launcher.launch(target, uid, config, active)
            } finally { config.fill(0) }
            if (!dispatched) return incomplete()
            val socket = authenticate(server, nonce, uid, "hello", startupDeadline,
                runner::attachSocket, runner::closeSocket)
            val terminal = authenticate(server, nonce, uid, "terminal_hello", startupDeadline,
                runner::attachTerminal, runner::closeTerminal)
            checkNotNull(terminal.channel).configureBlocking(false)
            runner.closeServer()
            val response = query(socket, JSONObject().put("op", "start"), startupDeadline) {
                check(active())
                startAttempted = true
            }
            if (response.opt("type") == "error") {
                // The authenticated worker confirmed that the OS did not start the child.
                if (response.opt("error") != "spawn_failed") return Result("failed")
                val failure = JSONObject().put("runner_id", id).put("uid", uid)
                    .put("type", "error").put("error", "spawn_failed")
                return Result("failed", failure) { isCurrent(admitted) && authorized() }
            }
            check(response.opt("type") == "started" && response.opt("uid") == uid)
            val yieldUntil = minOf(deadline, now() + request.yieldMillis)
            val frame = JSONObject().put("op", "read").put("cursor", 0).put("limit", request.limit)
            val allowRead = { check(operationAllowed() && ownsGrant(id, runner)) }
            var page = query(socket, frame, deadline, allowRead)
            while (page.opt("text") == "" && page.opt("running") == true && yieldUntil > now()) {
                Thread.sleep(minOf(35, yieldUntil - now()).coerceAtLeast(0))
                if (now() >= yieldUntil) break
                page = query(socket, frame, deadline, allowRead)
            }
            allowRead()
            check(page.opt("type") == "read")
            val result = receipt(id, uid, page.put("type", "started"), runner)
            started = true
            return result
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return incomplete()
        } catch (_: Exception) {
            return incomplete()
        } finally {
            if (!started) discard(id, runner)
        }
    }

    private fun interact(target: String, uid: Int, request: PhoneProcessRequest.Io, deadline: Long,
        operationAllowed: () -> Boolean): Result {
        val runner = synchronized(lock) { runs[request.runnerId] }
        if (runner == null || runner.target != target || runner.uid != uid) return Result("unavailable")
        if (!ownsGrant(request.runnerId, runner)) return Result("unavailable")
        val socket = runner.control() ?: return Result("unavailable")
        if (!operationAllowed()) return Result("cancelled")
        var attempted = false
        var denied = false
        try {
            val response = query(socket, request.frame, deadline) {
                denied = !ownsGrant(request.runnerId, runner)
                check(!denied && operationAllowed())
                attempted = true
            }
            check(ownsGrant(request.runnerId, runner) && operationAllowed())
            val expected = when (request.op) {
                "read" -> "read"
                "stop" -> "stopped"
                else -> "ack"
            }
            check(response.opt("type") in setOf(expected, "error"))
            if (response.opt("type") == "stopped") runner.close()
            return receipt(request.runnerId, uid, response, runner)
        } catch (_: Exception) {
            val outcome = when {
                attempted -> "unknown"
                denied || socket.isClosed -> "unavailable"
                else -> "cancelled"
            }
            if (outcome != "cancelled") discard(request.runnerId, runner)
            return Result(outcome)
        }
    }

    private fun ownsGrant(id: String, runner: Runner): Boolean {
        val allowed = runner.isAuthorized()
        if (allowed && synchronized(lock) { runs[id] === runner }) return true
        if (!allowed) retire(id, runner)
        return false
    }

    private fun authenticate(server: ServerSocket, nonce: String, uid: Int, type: String, deadline: Long,
        attach: (Socket) -> Boolean, closeCandidate: () -> Unit): Socket {
        while (true) {
            server.soTimeout = remaining(deadline)
            val candidate = server.accept()
            if (!attach(candidate)) throw IOException("Session closed")
            val accepted = try {
                candidate.sendBufferSize = 8192
                val hello = read(candidate, minOf(deadline, now() + 250))
                val actual = (hello.opt("nonce") as? String)?.toByteArray(Charsets.US_ASCII)
                hello.opt("type") == type && hello.opt("uid") == uid && actual != null &&
                    MessageDigest.isEqual(nonce.toByteArray(Charsets.US_ASCII), actual)
            } catch (_: Exception) { false }
            if (accepted) return candidate
            closeCandidate()
        }
    }

    private fun query(socket: Socket, frame: JSONObject, deadline: Long, beforeSend: () -> Unit = {}): JSONObject {
        val payload = frame.toString().toByteArray(Charsets.UTF_8)
        check(payload.size in 1..maxRequestBytes)
        val responseDeadline = minOf(deadline, now() + requestTimeout)
        val waiting = AtomicBoolean(true)
        val watchdog = timeouts.schedule({
            if (waiting.compareAndSet(true, false)) socket.closeQuietly()
        }, remaining(responseDeadline).toLong(), TimeUnit.MILLISECONDS)
        try {
            beforeSend()
            DataOutputStream(socket.getOutputStream()).apply {
                writeInt(payload.size)
                write(payload)
                flush()
            }
            val reply = read(socket, responseDeadline)
            if (!waiting.compareAndSet(true, false)) throw SocketTimeoutException()
            return reply
        } finally {
            waiting.set(false)
            watchdog.cancel(false)
        }
    }

    private fun read(socket: Socket, deadline: Long): JSONObject {
        val input = socket.getInputStream()
        fun readExactly(size: Int): ByteArray {
            val bytes = ByteArray(size)
            var offset = 0
            while (offset < size) {
                socket.soTimeout = remaining(deadline)
                val count = input.read(bytes, offset, size - offset)
                if (count < 0) throw IOException("Worker disconnected")
                offset += count
            }
            return bytes
        }
        val size = ByteBuffer.wrap(readExactly(Int.SIZE_BYTES)).int
        check(size in 1..maxResponseBytes)
        return JSONObject(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(readExactly(size))).toString())
    }

    private fun remaining(deadline: Long): Int {
        val millis = deadline - now()
        if (millis <= 0L) throw SocketTimeoutException()
        return millis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun receipt(id: String, uid: Int, frame: JSONObject, runner: Runner): Result {
        frame.put("runner_id", id).put("uid", uid)
        // Keep room for the bridge's session, receipt metadata, and result envelope.
        check(frame.toString().toByteArray(Charsets.UTF_8).size <= 30 * 1024)
        return Result("completed", frame) { ownsGrant(id, runner) }
    }

    fun discard(id: String) = discard(id, null)

    private fun discard(id: String, expected: Runner?) {
        val removed = synchronized(lock) {
            runs[id]?.takeIf { expected == null || it === expected }?.also { runs.remove(id) }
        }
        removed?.close()
    }

    fun acceptTerminal(id: String, report: JSONObject?, requestedCursor: Long? = null) {
        val page = report ?: return
        val kind = page.opt("type")
        if (kind == "stopped") {
            discard(id)
            return
        }
        if (kind != "started" && kind != "read") return
        val drained = synchronized(lock) {
            val runner = runs[id] ?: return
            if (kind == "started") runner.accepted = true
            val terminal = page.opt("running") == false && page.opt("output_closed") == true
            if (terminal) {
                runner.finished = true
                runner.confirmTerminal(Termination(page.opt("exit_code") as? Int, page.opt("signal") as? Int))
            }
            val cursor = page.processOffset("cursor") ?: return
            val next = page.processOffset("next_cursor") ?: return
            val lostBefore = page.processOffset("lost_before") ?: return
            val requested = if (kind == "started") 0L else requestedCursor
            if (terminal && requested == runner.coveredOutput && cursor == requested && next == cursor) {
                runs.remove(id)
            } else {
                if (cursor <= maxOf(runner.coveredOutput, lostBefore)) {
                    runner.coveredOutput = maxOf(runner.coveredOutput, next)
                }
                null
            }
        }
        drained?.close()
    }

    private fun JSONObject.processOffset(name: String): Long? = when (val value = opt(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }?.takeIf { it >= 0L }

    fun observations(): Observations = synchronized(lock) {
        val finished = mutableMapOf<String, Termination>()
        val retired = mutableMapOf<String, Termination?>()
        var bytes = 2 // Array brackets. Runner IDs and event names are ASCII.
        for ((id, runner) in runs) {
            if (!runner.accepted || runner.finished) continue
            val terminal = runner.observeTerminal() ?: continue
            bytes += id.length + 64
            if (bytes > maxObservationBytes) break
            finished[id] = terminal
        }
        for ((id, runner) in retiring) {
            val termination = runner.observeTerminal()
            if (!runner.terminalObservationClosed()) continue
            bytes += id.length + 64
            if (bytes > maxObservationBytes) break
            retired[id] = termination
        }
        Observations(generation, finished, retired)
    }

    fun acceptObservations(observations: Observations) {
        synchronized(lock) {
            if (observations.generation != generation) return
            observations.finished.keys.forEach { runs[it]?.finished = true }
            observations.retired.keys.forEach { retiring.remove(it)?.close() }
        }
    }

    fun revokeUnauthorized() {
        val observed = synchronized(lock) { runs.toMap() }
        observed.forEach { (id, runner) ->
            if (!runner.isAuthorized()) retire(id, runner)
        }
    }

    private fun retire(id: String, runner: Runner) {
        synchronized(lock) {
            if (runs[id] !== runner) return
            runs.remove(id)
            if (runner.accepted) {
                runner.revokeControl()
                // Keep the status channel until the owned helper confirms termination.
                retiring[id] = runner
            } else {
                runner.close()
            }
        }
    }

    fun revokeRuns() {
        val previous = synchronized(lock) {
            generation++
            (runs.values + retiring.values).also {
                runs.clear()
                retiring.clear()
            }
        }
        previous.forEach(Runner::close)
    }

    override fun close() {
        synchronized(lock) { closed = true }
        revokeRuns()
    }

    private class Runner(val target: String, val uid: Int, private val authorized: () -> Boolean) : Closeable {
        // These flags and output coverage are guarded by the registry lock.
        var accepted = false
        var finished = false
        var coveredOutput = 0L
        fun isAuthorized() = runCatching(authorized).getOrDefault(false)
        private var closed = false
        private var server: ServerSocket? = null
        private var socket: Socket? = null
        private var terminal: Socket? = null
        private var terminalConfirmed: Termination? = null
        private val terminalFrame = ByteBuffer.allocate(5)

        @Synchronized fun isOpen() = !closed
        @Synchronized fun control() = socket
        @Synchronized fun attachServer(server: ServerSocket): Boolean {
            if (closed) { server.closeQuietly(); return false }
            this.server = server
            return true
        }
        @Synchronized fun attachSocket(socket: Socket): Boolean {
            if (closed) { socket.closeQuietly(); return false }
            this.socket = socket
            return true
        }
        @Synchronized fun attachTerminal(socket: Socket): Boolean {
            if (closed) { socket.closeQuietly(); return false }
            terminal = socket
            return true
        }
        @Synchronized fun confirmTerminal(value: Termination) {
            terminalConfirmed = value
            closeTerminal()
        }
        @Synchronized fun observeTerminal(): Termination? {
            terminalConfirmed?.let { return it }
            val channel = terminal?.channel ?: return null
            val count = try {
                channel.read(terminalFrame)
            } catch (_: IOException) {
                -1
            }
            if (count < 0) {
                closeTerminal()
                return null
            }
            if (terminalFrame.hasRemaining()) return null
            terminalFrame.flip()
            val kind = terminalFrame.get().toInt()
            val value = terminalFrame.int
            when {
                kind == 1 && value >= 0 -> confirmTerminal(Termination(value, null))
                kind == 2 && value > 0 -> confirmTerminal(Termination(null, value))
                else -> closeTerminal()
            }
            return terminalConfirmed
        }
        // Only revoked workers can retire without a confirmed termination.
        @Synchronized fun terminalObservationClosed() = terminal == null
        @Synchronized fun revokeControl() { closed = true; closeServer(); closeSocket() }
        @Synchronized fun closeServer() { server?.closeQuietly(); server = null }
        @Synchronized fun closeSocket() { socket?.closeQuietly(); socket = null }
        @Synchronized fun closeTerminal() { terminal?.closeQuietly(); terminal = null }
        @Synchronized override fun close() { revokeControl(); closeTerminal() }
    }

    private companion object {
        const val startupTimeout = 6_000L
        const val requestTimeout = 2_000
        const val maxRequestBytes = 256 * 1024
        const val maxResponseBytes = 28 * 1024
        const val maxObservationBytes = 24 * 1024
        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val random = SecureRandom()
        val timeouts = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "phone-worker-timeout").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
        fun Closeable.closeQuietly() { runCatching { close() } }
    }
}
