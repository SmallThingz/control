package dev.aicore.app.phone

import java.io.Closeable
import java.io.DataOutputStream
import java.io.EOFException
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
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal enum class ProcessStartFailure {
    EXECUTION_IDENTITY_UNAVAILABLE,
    EXECUTION_AUTHORIZATION_UNAVAILABLE,
    RESOURCE_CAPACITY,
    LOCAL_WORKER_SETUP,
    WORKER_LAUNCH_REJECTED,
    WORKER_HANDSHAKE_UNAVAILABLE,
    TERMUX_SERVICE_NOT_STARTED,
    TERMUX_SERVICE_STATE_REJECTED,
    TERMUX_SERVICE_PERMISSION_DENIED,
    TERMUX_SERVICE_START_FAILED;

    val wire: String get() = name.lowercase()
}

internal enum class WorkerHandshakePhase { CONTROL_HELLO, TERMINAL_HELLO }

internal enum class WorkerHandshakeCause {
    NO_CONNECTION, CANDIDATE_TIMEOUT, CANDIDATE_EOF, CANDIDATE_REJECTED, CANDIDATE_IO, LISTENER_UNAVAILABLE,
}

internal data class WorkerHandshakeFailure(
    val phase: WorkerHandshakePhase,
    val cause: WorkerHandshakeCause,
    val elapsedMillis: Long,
)

internal enum class ProcessIoPhase {
    REQUEST_SETUP, WRITE_REQUEST, READ_HEADER, VALIDATE_HEADER, READ_BODY, DECODE_RESPONSE,
    CHECK_AUTHORIZATION, VALIDATE_RESPONSE, BUILD_RECEIPT, PUBLISH_RECEIPT,
}

internal enum class ProcessIoFailureCause { DEADLINE, REMOTE_EOF, IO_ERROR, INVALID_RESPONSE, AUTHORIZATION_WITHDRAWN, OTHER }

internal data class ProcessIoFailure(
    val phase: ProcessIoPhase,
    val cause: ProcessIoFailureCause,
    val elapsedMillis: Long,
) {
    fun json(): JSONObject = JSONObject()
        .put("source", "phone")
        .put("phase", phase.name.lowercase())
        .put("cause", cause.name.lowercase())
        .put("elapsed_ms", elapsedMillis)
}

internal fun processIoElapsedMillis(start: Long, now: Long): Long = (now - start).coerceIn(0L, 120_000L)

internal fun processIoFailureCause(
    phase: ProcessIoPhase,
    error: Exception,
    watchdogExpired: Boolean,
    authorizationWithdrawn: Boolean,
): ProcessIoFailureCause = when {
    watchdogExpired || error is SocketTimeoutException -> ProcessIoFailureCause.DEADLINE
    error is EOFException -> ProcessIoFailureCause.REMOTE_EOF
    authorizationWithdrawn -> ProcessIoFailureCause.AUTHORIZATION_WITHDRAWN
    error is JSONException || phase == ProcessIoPhase.VALIDATE_HEADER || phase == ProcessIoPhase.VALIDATE_RESPONSE ||
        phase == ProcessIoPhase.BUILD_RECEIPT || phase == ProcessIoPhase.DECODE_RESPONSE ->
        ProcessIoFailureCause.INVALID_RESPONSE
    error is IOException -> ProcessIoFailureCause.IO_ERROR
    else -> ProcessIoFailureCause.OTHER
}

/** Owns the phone-local workers for a single admitted bridge session. */
internal class PhoneProcesses(
    private val now: () -> Long,
    private val launcher: Launcher,
    private val limits: ResourceLimits,
) : Closeable {
    constructor(now: () -> Long, launcher: Launcher) : this(now, launcher, ResourceLimits())

    // Reserve the larger of a 400 KiB wire snapshot and 256 KiB decoded output
    // before launch, including silent workers. 48 MiB admits 122 output owners;
    // the separate handle ceiling remains 256. This is a retained payload budget,
    // not total RSS: objects, sockets and serialized decode scratch are additional.
    // Retired in-flight exchanges keep their charge until their last user returns.
    internal data class ResourceLimits(val runners: Int = 256, val outputBytes: Long = 48L * 1024 * 1024) {
        init {
            require(runners in 1..256 && outputBytes in outputReservationBytes..48L * 1024 * 1024)
        }

        companion object { const val outputReservationBytes = 400L * 1024 }
    }
    fun interface Launcher {
        // Null means the backend accepted launch. Validate the worker handshake separately.
        fun launch(target: String, uid: Int, configuration: ByteArray, active: () -> Boolean): ProcessStartFailure?
    }

    class Result(
        val outcome: String, val report: JSONObject? = null, val startFailure: ProcessStartFailure? = null,
        val ioFailure: ProcessIoFailure? = null,
        val handshakeFailure: WorkerHandshakeFailure? = null,
        val reportAuthorized: () -> Boolean = { true },
    )

    data class Termination(val exitCode: Int?, val signal: Int?)

    class Observations(
        val generation: Long,
        val finished: Map<String, Termination>,
        val retired: Map<String, Termination?>,
        val outputCaptureFailures: Set<String> = emptySet(),
    ) {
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
    private val outputReservations = mutableSetOf<Runner>()
    private val outputDecodeLock = Any()
    private var closed = false
    private var generation = 0L
    // Immutable idle observation; only the owner generation changes it.
    private var emptyObservations = Observations(generation, emptyMap(), emptyMap())
    private var workerWatch: ScheduledFuture<*>? = null
    // Separate active-only observation on the existing scheduler. Potentially
    // blocking authorization queries run on the existing owner process worker,
    // never on the output-recovery scheduler or deadline thread.
    private class ObservationOwner(val submit: (() -> Unit) -> Unit, val changed: () -> Unit)
    private data class ObservationKey(val generation: Long, val finished: Map<String, Termination>,
        val retired: Map<String, Termination?>, val outputCaptureFailures: Set<String>)
    private var observationOwner: ObservationOwner? = null
    private var observationWatch: ScheduledFuture<*>? = null
    private var observationInFlight: ObservationOwner? = null
    private var lastObservation: ObservationKey? = null

    fun hasActiveObservations(): Boolean = synchronized(lock) { runs.isNotEmpty() || retiring.isNotEmpty() }

    fun observeChanges(submit: ((() -> Unit) -> Unit)?, changed: (() -> Unit)? = null) = synchronized(lock) {
        check((submit == null) == (changed == null))
        observationWatch?.cancel(false)
        observationWatch = null
        observationInFlight = null
        lastObservation = null
        observationOwner = if (submit != null && changed != null && !closed) ObservationOwner(submit, changed) else null
        reconcileObservationWatchLocked()
    }

    private fun reconcileObservationWatchLocked() {
        val owner = observationOwner
        if (owner == null || closed || runs.isEmpty() && retiring.isEmpty()) {
            observationWatch?.cancel(false)
            observationWatch = null
            return
        }
        if (observationWatch == null) {
            observationWatch = workerWatches.scheduleWithFixedDelay(
                { queueObservation(owner) }, activeObservationInterval, activeObservationInterval, TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun queueObservation(owner: ObservationOwner) {
        synchronized(lock) {
            if (closed || observationOwner !== owner || observationInFlight != null ||
                runs.isEmpty() && retiring.isEmpty()) return
            observationInFlight = owner
        }
        try {
            owner.submit {
                try {
                    if (synchronized(lock) { !closed && observationOwner === owner }) {
                        revokeUnauthorized()
                        val observation = observations()
                        val key = ObservationKey(observation.generation, observation.finished,
                            observation.retired, observation.outputCaptureFailures)
                        val changed = synchronized(lock) {
                            if (closed || observationOwner !== owner || generation != key.generation) false
                            else {
                                val reportable = key.finished.isNotEmpty() || key.retired.isNotEmpty() ||
                                    key.outputCaptureFailures.isNotEmpty()
                                val changed = reportable && lastObservation != key
                                lastObservation = if (reportable) key else null
                                changed
                            }
                        }
                        if (changed) owner.changed()
                    }
                } finally {
                    synchronized(lock) {
                        if (observationInFlight === owner) observationInFlight = null
                        reconcileObservationWatchLocked()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            synchronized(lock) {
                if (observationInFlight === owner) observationInFlight = null
            }
        }
    }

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
            if (runs.size + retiring.size >= limits.runners ||
                (outputReservations.size.toLong() + 1) * ResourceLimits.outputReservationBytes > limits.outputBytes) {
                return Result("unavailable", startFailure = ProcessStartFailure.RESOURCE_CAPACITY)
            }
            Runner(target, uid, authorized).also {
                runs[id] = it
                outputReservations.add(it)
                it.outputUsers = 1 // Startup can hold a response while revocation closes its sockets.
                reconcileObservationWatchLocked()
            }
        }
        var started = false
        var startAttempted = false
        var failure = ProcessStartFailure.LOCAL_WORKER_SETUP
        val handshake = if (target == "termux") HandshakeObservation(now()) else null
        fun incomplete() = when {
            startAttempted -> Result("unknown")
            !isCurrent(admitted) -> Result("cancelled")
            else -> Result("unavailable", startFailure = failure, handshakeFailure =
                handshake?.takeIf { failure == ProcessStartFailure.WORKER_HANDSHAKE_UNAVAILABLE }?.failure(now()))
        }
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
            failure = ProcessStartFailure.WORKER_LAUNCH_REJECTED
            val rejected = try {
                if (active()) launcher.launch(target, uid, config, active) else failure
            } finally { config.fill(0) }
            if (rejected != null) {
                failure = rejected
                return incomplete()
            }
            failure = ProcessStartFailure.WORKER_HANDSHAKE_UNAVAILABLE
            val socket = authenticate(server, nonce, uid, "hello", startupDeadline,
                runner::attachSocket, runner::closeSocket, handshake)
            var outputHandoff = false
            handshake?.expectTerminal()
            val terminal = authenticate(server, nonce, uid, "terminal_hello", startupDeadline,
                runner::attachTerminal, runner::closeTerminal, handshake) { outputHandoff = it.opt("output_handoff") == true }
            failure = ProcessStartFailure.LOCAL_WORKER_SETUP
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
            var page = query(socket, frame, deadline, beforeSend = allowRead)
            while (page.opt("text") == "" && page.opt("running") == true && yieldUntil > now()) {
                Thread.sleep(minOf(35, yieldUntil - now()).coerceAtLeast(0))
                if (now() >= yieldUntil) break
                page = query(socket, frame, deadline, beforeSend = allowRead)
            }
            allowRead()
            check(page.opt("type") == "read")
            val result = receipt(id, uid, page.put("type", "started"), runner)
            started = true
            if (outputHandoff) synchronized(lock) {
                if (runs[id] === runner) {
                    runner.outputHandoff = true
                    watchWorker(runner)
                }
            }
            return result
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return incomplete()
        } catch (_: Exception) {
            return incomplete()
        } finally {
            if (!started) discard(id, runner)
            endOutputUse(runner)
        }
    }

    private fun beginOutputUse(id: String, runner: Runner): Boolean = synchronized(lock) {
        if (runs[id] !== runner || !runner.isOpen()) false else {
            runner.outputUsers++
            true
        }
    }

    private fun endOutputUse(runner: Runner) = synchronized(lock) {
        check(runner.outputUsers > 0)
        runner.outputUsers--
        releaseUnusedReservation(runner)
    }

    // Called under the registry lock. A closed runner may still have a local
    // pending-frame reference on an exchange stack, so removal alone is not enough.
    private fun releaseUnusedReservation(runner: Runner) {
        if (runner.outputUsers == 0 && !runner.isOpen() && runs.values.none { it === runner }) {
            outputReservations.remove(runner)
        }
    }

    private fun installRead(id: String, runner: Runner, pending: PendingTermuxRead) = synchronized(lock) {
        check(runs[id] === runner && runner.installRead(pending))
    }

    private fun installOutput(id: String, runner: Runner, pending: PendingOutputTransfer) = synchronized(lock) {
        check(runs[id] === runner && runner.installOutput(pending))
    }

    private fun interact(target: String, uid: Int, request: PhoneProcessRequest.Io, deadline: Long,
        operationAllowed: () -> Boolean): Result {
        val runner = synchronized(lock) { runs[request.runnerId] }
        if (runner == null || runner.target != target || runner.uid != uid) return Result("unavailable")
        if (!beginOutputUse(request.runnerId, runner)) return Result("unavailable")
        try {
            return runner.exchange.withLock {
                if (!ownsGrant(request.runnerId, runner)) return Result("unavailable")
                if (!operationAllowed() || now() >= deadline) return Result("cancelled")
                val initialOutput = runner.retainedOutput()
                val socket = runner.control()
                if (initialOutput == null && socket == null) return Result("unavailable")
                var attempted = false
                var denied = false
                val observed = if (target == "termux") ExchangeObservation(now()) else null
                var resumedPending = false
                fun checkAdmission() {
                    denied = !ownsGrant(request.runnerId, runner)
                    check(!denied)
                    if (!operationAllowed()) throw OperationCancelled()
                }
                val beforeSend = {
                    checkAdmission()
                    attempted = true
                }
                try {
                    if (runner.pendingOutputTransfer != null) {
                        resumedPending = true
                        try {
                            finishOutputTransfer(request.runnerId, runner, checkNotNull(socket), deadline, ::checkAdmission)
                        } catch (failure: SocketTimeoutException) {
                            checkAdmission()
                            when (request.op) {
                                "read" -> return@withLock receipt(request.runnerId, uid,
                                    JSONObject().put("type", "error").put("error", "read_pending"), runner)
                                "stop" -> { attempted = true; throw failure }
                                else -> return@withLock Result("cancelled")
                            }
                        }
                    }
                    val finished = runner.retainedOutput()
                    val response = when {
                        finished != null -> finished.reply(request.frame)
                        target == "termux" && (request.op == "read" || runner.pendingTermuxRead != null) -> {
                            val control = checkNotNull(socket)
                            val responseDeadline = minOf(deadline, now() + requestTimeout)
                            try {
                                termuxExchange(request.runnerId, runner, control, request, responseDeadline, observed, beforeSend) {
                                    checkAdmission()
                                    resumedPending = true
                                    attempted = request.op == "read"
                                }
                            } catch (failure: SocketTimeoutException) {
                                if (runner.pendingTermuxRead == null) throw failure
                                when (request.op) {
                                    "read" -> JSONObject().put("type", "error").put("error", "read_pending")
                                    "stop" -> {
                                        // The caller explicitly requested termination. No terminal status was verified.
                                        attempted = true
                                        throw failure
                                    }
                                    else -> return@withLock Result("cancelled")
                                }
                            }
                        }
                        else -> query(checkNotNull(socket), request.frame, deadline, observation = observed,
                            beforeSend = beforeSend)
                    }
                    observed?.phase = ProcessIoPhase.CHECK_AUTHORIZATION
                    try {
                        checkAdmission()
                    } catch (failure: Exception) {
                        observed?.authorizationWithdrawn = true
                        throw failure
                    }
                    observed?.phase = ProcessIoPhase.VALIDATE_RESPONSE
                    val expected = when (request.op) {
                        "read" -> "read"
                        "stop" -> "stopped"
                        else -> "ack"
                    }
                    check(response.opt("type") in setOf(expected, "error"))
                    if (response.opt("type") == "stopped") runner.close()
                    observed?.phase = ProcessIoPhase.BUILD_RECEIPT
                    receipt(request.runnerId, uid, response, runner)
                } catch (failure: Exception) {
                    if (failure is InterruptedException) Thread.currentThread().interrupt()
                    val outcome = when {
                        (failure is OperationCancelled || failure is InterruptedException) && !attempted -> "cancelled"
                        attempted -> "unknown"
                        denied || socket?.isClosed == true || resumedPending &&
                            (runner.pendingTermuxRead != null || runner.pendingOutputTransfer != null) -> "unavailable"
                        else -> "cancelled"
                    }
                    val diagnostic = if (attempted) observed?.failure(failure, now()) else null
                    if (outcome != "cancelled") discard(request.runnerId, runner)
                    Result(outcome, ioFailure = diagnostic)
                }
            }
        } finally {
            endOutputUse(runner)
        }
    }

    private class OperationCancelled : Exception()

    // One response can be outstanding on the ordered socket. Only read-only requests are resumable.
    private data class PendingTermuxRead(val cursor: Long, val limit: Int?, val response: ResponseReader)

    private data class PendingOutputTransfer(val request: ByteBuffer, val response: ResponseReader,
        val terminalAtIssue: Termination?)

    // A recovery probe is read-only, but its ordered reply must be settled before
    // controller input can use the same channel. Partial writes and reads survive
    // timeouts; only an explicit stop may close a slow, otherwise live worker.
    private fun finishOutputTransfer(id: String, runner: Runner, socket: Socket, deadline: Long,
        beforeProgress: () -> Unit) {
        while (runner.pendingOutputTransfer != null) {
            remaining(deadline)
            beforeProgress()
            try {
                if (advanceOutputTransfer(id, runner, socket, minOf(deadline, now() + outputRecoverySlice))) return
            } catch (_: SocketTimeoutException) {
                // Keep the exact partially received response for the next slice.
            }
            Thread.sleep(5)
        }
    }

    private fun advanceOutputTransfer(id: String, runner: Runner, socket: Socket, deadline: Long): Boolean {
        val pending = runner.pendingOutputTransfer ?: return true
        check(ownsGrant(id, runner))
        if (pending.request.hasRemaining()) {
            val channel = checkNotNull(socket.channel)
            val blocking = channel.isBlocking
            try {
                channel.configureBlocking(false)
                channel.write(pending.request)
            } finally {
                if (channel.isOpen) channel.configureBlocking(blocking)
            }
            if (pending.request.hasRemaining()) return false
        }
        // No withSocketDeadline: an unanswered probe does not authorize termination.
        pending.response.receive(socket, deadline, null)
        check(ownsGrant(id, runner))
        val knownBeforeDecode = runner.observeTerminal()
        // Only completed-frame decoding and parsing are serialized. Socket reads,
        // ownership callbacks, publication and close all remain outside this lock.
        val decoded: Pair<Termination, FinishedProcessOutput>? = synchronized(outputDecodeLock) {
            try {
                val frame = pending.response.decode()
                if (frame.opt("type") == "error") {
                    check(frame.opt("error") == "output_open")
                    // A delayed output_open may precede a later terminal beacon.
                    check(pending.terminalAtIssue == null)
                    null
                } else {
                    val code = if (frame.isNull("exit_code")) null else checkNotNull(frame.opt("exit_code") as? Int)
                    val signal = if (frame.isNull("signal")) null else checkNotNull(frame.opt("signal") as? Int)
                    check(code != null && code in 0..255 && signal == null || signal != null && signal > 0 && code == null)
                    val termination = Termination(code, signal)
                    knownBeforeDecode?.let { check(it == termination) }
                    termination to FinishedProcessOutput.parse(frame, termination)
                }
            } finally {
                // Do not retain raw wire bytes/JSONObject alongside the parsed output.
                pending.response.releasePayload()
            }
        }
        check(ownsGrant(id, runner))
        if (decoded != null) {
            val (termination, output) = decoded
            // Order the whole admission with registry removal and retirement observations.
            synchronized(lock) {
                check(runs[id] === runner && runner.acceptFinishedOutput(termination, output))
                runner.watch = false
            }
        }
        runner.finishOutput(pending)
        return true
    }

    private fun termuxExchange(id: String, runner: Runner, socket: Socket, request: PhoneProcessRequest.Io, deadline: Long,
        observation: ExchangeObservation?, beforeSend: () -> Unit, beforeResume: () -> Unit): JSONObject {
        val cursor = request.frame.optLong("cursor")
        val limit = request.frame.optInt("limit").takeIf { request.frame.has("limit") }
        val pending = runner.pendingTermuxRead
        if (pending != null) {
            beforeResume()
            val reply = finishPendingTermuxRead(runner, socket, pending, deadline, observation)
            if (request.op == "read" && pending.cursor == cursor && pending.limit == limit) return reply
        }
        if (request.op != "read") return query(socket, request.frame, deadline, observation = observation, beforeSend = beforeSend)
        val payload = encodeFrame(request.frame)
        withSocketDeadline(socket, deadline, observation) {
            beforeSend()
            writeFrame(socket, payload, observation)
        }
        val issued = PendingTermuxRead(cursor, limit, ResponseReader(maxResponseBytes))
        installRead(id, runner, issued)
        // A read timeout leaves the partial response intact without disconnecting the worker.
        return finishPendingTermuxRead(runner, socket, issued, deadline, observation)
    }

    private fun finishPendingTermuxRead(runner: Runner, socket: Socket, pending: PendingTermuxRead,
        deadline: Long, observation: ExchangeObservation? = null): JSONObject {
        val reply = pending.response.read(socket, deadline, observation)
        if (now() >= deadline) throw SocketTimeoutException()
        observation?.phase = ProcessIoPhase.VALIDATE_RESPONSE
        check(reply.opt("type") == "read" || reply.opt("type") == "error")
        runner.finishRead(pending)
        return reply
    }

    private class ExchangeObservation(private val started: Long) {
        var phase = ProcessIoPhase.REQUEST_SETUP
        var expired = false
        var authorizationWithdrawn = false

        fun failure(error: Exception, now: Long) = ProcessIoFailure(
            phase,
            processIoFailureCause(phase, error, expired, authorizationWithdrawn),
            processIoElapsedMillis(started, now),
        )
    }

    // Uses the registry lock so watch changes cannot lose a newer completion.
    private fun watchWorker(runner: Runner) {
        runner.watch = true
        if (workerWatch == null) {
            workerWatch = workerWatches.scheduleWithFixedDelay(
                ::collectFinishedOutput, workerWatchInterval, workerWatchInterval, TimeUnit.MILLISECONDS,
            )
        }
    }

    // Local cleanup keeps running through controller disconnects. It shares the
    // control exchange with controller requests so only one can use the socket.
    private fun collectFinishedOutput() {
        val workers = synchronized(lock) { runs.filterValues { it.watch } }
        for ((id, runner) in workers) {
            if (!runner.exchange.tryLock()) continue
            if (!beginOutputUse(id, runner)) { runner.exchange.unlock(); continue }
            try {
                val socket = runner.control()
                if (socket == null) {
                    synchronized(lock) { runner.watch = false }
                    continue
                }
                val termination = runner.observeTerminal()
                if (termination == null && !runner.terminalObservationLost() && runner.pendingOutputTransfer == null) continue
                if (termination == null) {
                    if (now() < runner.nextOutputRecovery) continue
                    runner.nextOutputRecovery = now() + outputRecoveryInterval
                }
                if (!ownsGrant(id, runner)) continue
                val pending = runner.pendingTermuxRead
                if (pending != null) {
                    try {
                        finishPendingTermuxRead(runner, socket, pending, now() + outputRecoverySlice)
                    } catch (_: SocketTimeoutException) {
                        // Do not lose verified terminal output while an earlier read reply is still pending.
                        continue
                    }
                }
                if (runner.pendingOutputTransfer == null) {
                    val payload = encodeFrame(JSONObject().put("op", "take_output"))
                    val frame = ByteBuffer.allocate(Int.SIZE_BYTES + payload.size).putInt(payload.size).put(payload)
                    frame.flip()
                    installOutput(id, runner,
                        PendingOutputTransfer(frame, ResponseReader(maxSnapshotBytes), termination))
                }
                advanceOutputTransfer(id, runner, socket, now() + outputRecoverySlice)
            } catch (_: SocketTimeoutException) {
                // Preserve a live worker and the ordered partial response without replay.
            } catch (_: Exception) {
                retire(id, runner)
            } finally {
                runner.exchange.unlock()
                endOutputUse(runner)
            }
        }
        synchronized(lock) {
            if (runs.values.none { it.watch }) {
                workerWatch?.cancel(false)
                workerWatch = null
            }
        }
    }

    private fun ownsGrant(id: String, runner: Runner): Boolean {
        val allowed = runner.isAuthorized()
        if (allowed && synchronized(lock) { runs[id] === runner }) return true
        if (!allowed) retire(id, runner)
        return false
    }

    private class HandshakeObservation(private val started: Long) {
        private var phase = WorkerHandshakePhase.CONTROL_HELLO
        var cause = WorkerHandshakeCause.NO_CONNECTION

        fun expectTerminal() {
            phase = WorkerHandshakePhase.TERMINAL_HELLO
            cause = WorkerHandshakeCause.NO_CONNECTION
        }

        fun failure(now: Long) = WorkerHandshakeFailure(phase, cause, processIoElapsedMillis(started, now))
    }

    private fun authenticate(server: ServerSocket, nonce: String, uid: Int, type: String, deadline: Long,
        attach: (Socket) -> Boolean, closeCandidate: () -> Unit, observation: HandshakeObservation?,
        onAuthenticated: (JSONObject) -> Unit = {}): Socket {
        while (true) {
            val candidate = try {
                server.soTimeout = remaining(deadline)
                server.accept().also { if (!attach(it)) throw IOException("Session closed") }
            } catch (failure: Exception) {
                if (failure !is SocketTimeoutException) observation?.cause = WorkerHandshakeCause.LISTENER_UNAVAILABLE
                throw failure
            }
            val accepted = try {
                candidate.sendBufferSize = 8192
                val hello = read(candidate, minOf(deadline, now() + 250))
                val actual = (hello.opt("nonce") as? String)?.toByteArray(Charsets.US_ASCII)
                val authenticated = hello.opt("type") == type && hello.opt("uid") == uid && actual != null &&
                    MessageDigest.isEqual(nonce.toByteArray(Charsets.US_ASCII), actual)
                if (authenticated) onAuthenticated(hello)
                else observation?.cause = WorkerHandshakeCause.CANDIDATE_REJECTED
                authenticated
            } catch (failure: Exception) {
                observation?.cause = when (failure) {
                    is SocketTimeoutException -> WorkerHandshakeCause.CANDIDATE_TIMEOUT
                    is EOFException -> WorkerHandshakeCause.CANDIDATE_EOF
                    is java.nio.charset.CharacterCodingException -> WorkerHandshakeCause.CANDIDATE_REJECTED
                    is IOException -> WorkerHandshakeCause.CANDIDATE_IO
                    else -> WorkerHandshakeCause.CANDIDATE_REJECTED
                }
                false
            }
            if (accepted) return candidate
            closeCandidate()
        }
    }

    private enum class QueryState { WAITING, COMPLETED, EXPIRED }

    private fun query(socket: Socket, frame: JSONObject, deadline: Long, responseBytes: Int = maxResponseBytes,
        observation: ExchangeObservation? = null, beforeSend: () -> Unit = {}): JSONObject {
        val payload = encodeFrame(frame)
        val responseDeadline = minOf(deadline, now() + requestTimeout)
        return withSocketDeadline(socket, responseDeadline, observation) {
            beforeSend()
            writeFrame(socket, payload, observation)
            read(socket, responseDeadline, responseBytes, observation)
        }
    }

    private fun encodeFrame(frame: JSONObject): ByteArray = frame.toString().toByteArray(Charsets.UTF_8).also {
        check(it.size in 1..maxRequestBytes)
    }

    private fun writeFrame(socket: Socket, payload: ByteArray, observation: ExchangeObservation?) {
        observation?.phase = ProcessIoPhase.WRITE_REQUEST
        DataOutputStream(socket.getOutputStream()).apply {
            writeInt(payload.size)
            write(payload)
            flush()
        }
    }

    private fun <T> withSocketDeadline(socket: Socket, deadline: Long, observation: ExchangeObservation?,
        operation: () -> T): T {
        val waiting = AtomicReference(QueryState.WAITING)
        val watchdog = timeouts.schedule({
            if (waiting.compareAndSet(QueryState.WAITING, QueryState.EXPIRED)) socket.closeQuietly()
        }, remaining(deadline).toLong(), TimeUnit.MILLISECONDS)
        try {
            val reply = operation()
            if (!waiting.compareAndSet(QueryState.WAITING, QueryState.COMPLETED)) throw SocketTimeoutException()
            return reply
        } catch (failure: Exception) {
            val state = waiting.getAndSet(QueryState.COMPLETED)
            observation?.expired = state == QueryState.EXPIRED
            throw failure
        } finally {
            waiting.set(QueryState.COMPLETED)
            watchdog.cancel(false)
        }
    }

    private fun read(socket: Socket, deadline: Long, maxBytes: Int = maxResponseBytes,
        observation: ExchangeObservation? = null): JSONObject = ResponseReader(maxBytes).read(socket, deadline, observation)

    private inner class ResponseReader(private val maxBytes: Int) {
        private val header = ByteBuffer.allocate(Int.SIZE_BYTES)
        private var body: ByteBuffer? = null
        private var decoded: JSONObject? = null

        fun read(socket: Socket, deadline: Long, observation: ExchangeObservation?): JSONObject {
            decoded?.let { return it }
            receive(socket, deadline, observation)
            return decode(observation)
        }

        fun receive(socket: Socket, deadline: Long, observation: ExchangeObservation?) {
            if (decoded != null) return
            val input = socket.getInputStream()
            fun fill(buffer: ByteBuffer) {
                while (buffer.hasRemaining()) {
                    socket.soTimeout = remaining(deadline)
                    val count = input.read(buffer.array(), buffer.position(), buffer.remaining())
                    if (count < 0) throw EOFException()
                    buffer.position(buffer.position() + count)
                }
            }
            val payload = body ?: run {
                observation?.phase = ProcessIoPhase.READ_HEADER
                fill(header)
                observation?.phase = ProcessIoPhase.VALIDATE_HEADER
                val size = header.getInt(0)
                check(size in 1..maxBytes)
                ByteBuffer.allocate(size).also { body = it }
            }
            observation?.phase = ProcessIoPhase.READ_BODY
            fill(payload)
        }

        // Only a fully consumed snapshot calls this; it is never resumed afterward.
        fun releasePayload() { body = null; decoded = null }

        fun decode(observation: ExchangeObservation? = null): JSONObject {
            decoded?.let { return it }
            val payload = checkNotNull(body)
            check(!payload.hasRemaining())
            observation?.phase = ProcessIoPhase.DECODE_RESPONSE
            payload.flip()
            return JSONObject(Charsets.UTF_8.newDecoder().decode(payload).toString()).also { decoded = it }
        }
    }

    private fun remaining(deadline: Long): Int {
        val millis = deadline - now()
        if (millis <= 0L) throw SocketTimeoutException()
        return millis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun receipt(id: String, uid: Int, frame: JSONObject, runner: Runner): Result {
        if (ProcessOutputEnd.parse(frame) != null)
            check(frame.opt("type") in setOf("started", "read") && frame.opt("output_closed") == true)
        frame.put("runner_id", id).put("uid", uid)
        // Keep room for the bridge's session, receipt metadata, and result envelope.
        check(frame.toString().toByteArray(Charsets.UTF_8).size <= 30 * 1024)
        return Result("completed", frame) { ownsGrant(id, runner) }
    }

    fun discard(id: String) = discard(id, null)

    /** Enter only at the authorized START-result transport boundary, not at worker launch. */
    fun withStartPublication(id: String, admitted: Long, report: JSONObject, send: () -> Unit) {
        // An authenticated spawn_failed report is truthful even though startup
        // already discarded its local runner. It must still be delivered normally.
        if (report.opt("type") != "started") {
            send()
            return
        }
        val runner = synchronized(lock) {
            if (closed || generation != admitted) throw PhoneResultAuthorizationLost()
            runs[id] ?: throw PhoneResultAuthorizationLost()
        }
        if (!ownsGrant(id, runner)) throw PhoneResultAuthorizationLost()
        synchronized(lock) {
            if (closed || generation != admitted || runs[id] !== runner || !runner.isOpen()) {
                throw PhoneResultAuthorizationLost()
            }
            runner.startPublicationAttempted = true
            runner.startPublications++
        }
        try {
            send()
        } finally {
            // This settles only the local send. A timed-out POST may still reach the bridge.
            synchronized(lock) {
                check(runner.startPublications > 0)
                runner.startPublications--
            }
        }
    }

    fun withdrawStartPublication(id: String, admitted: Long) {
        val runner = synchronized(lock) {
            if (generation != admitted) return
            runs[id]
        } ?: return
        retire(id, runner)
    }

    private fun discard(id: String, expected: Runner?) {
        val removed = synchronized(lock) {
            runs[id]?.takeIf { expected == null || it === expected }?.also {
                runs.remove(id)
                reconcileObservationWatchLocked()
            }
        }
        removed?.let {
            it.close()
            synchronized(lock) { releaseUnusedReservation(it) }
        }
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
            if (ProcessOutputEnd.parse(page) == ProcessOutputEnd.READ_ERROR) runner.captureFailureObserved = true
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
                runs.remove(id).also { reconcileObservationWatchLocked() }
            } else {
                if (terminal && runner.outputHandoff && runner.control() != null) watchWorker(runner)
                if (cursor <= maxOf(runner.coveredOutput, lostBefore)) {
                    runner.coveredOutput = maxOf(runner.coveredOutput, next)
                }
                null
            }
        }
        drained?.let {
            it.close()
            synchronized(lock) { releaseUnusedReservation(it) }
        }
    }

    private fun JSONObject.processOffset(name: String): Long? = when (val value = opt(name)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }?.takeIf { it >= 0L }

    fun observations(): Observations = synchronized(lock) {
        if (runs.isEmpty() && retiring.isEmpty()) {
            if (emptyObservations.generation != generation)
                emptyObservations = Observations(generation, emptyMap(), emptyMap())
            return@synchronized emptyObservations
        }
        val finished = mutableMapOf<String, Termination>()
        val retired = mutableMapOf<String, Termination?>()
        val outputCaptureFailures = mutableSetOf<String>()
        var bytes = 2 // Array brackets. Runner IDs and event names are ASCII.
        for ((id, runner) in runs) {
            if (!runner.accepted) continue
            // Local only. A snapshot can settle after the exit observation was acknowledged.
            if (!runner.captureFailureObserved && runner.hasCaptureFailure())
                outputCaptureFailures += id
            if (runner.finished) continue
            val terminal = runner.observeTerminal() ?: continue
            bytes += id.length + 64
            if (bytes > maxObservationBytes) break
            finished[id] = terminal
        }
        for ((id, runner) in retiring) {
            if (runner.startPublications != 0) continue
            val termination = runner.observeTerminal()
            if (!runner.terminalObservationClosed()) continue
            bytes += id.length + 64
            if (bytes > maxObservationBytes) break
            retired[id] = termination
            if (runner.accepted && !runner.captureFailureObserved && runner.hasCaptureFailure())
                outputCaptureFailures += id
        }
        Observations(generation, finished, retired, outputCaptureFailures)
    }

    fun acceptObservations(observations: Observations) {
        synchronized(lock) {
            if (observations.generation != generation) return
            observations.finished.keys.forEach { runs[it]?.finished = true }
            observations.outputCaptureFailures.forEach { runs[it]?.captureFailureObserved = true }
            observations.retired.keys.forEach { id -> retiring.remove(id)?.let {
                it.close()
                releaseUnusedReservation(it)
            } }
            // A later new observation may wake once after this exact ACK.
            lastObservation = null
            reconcileObservationWatchLocked()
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
            if (runner.accepted || runner.startPublicationAttempted) {
                runner.revokeControl()
                // A lost result ACK can leave a native run even before local acceptance.
                // Keep its handle until terminal closure and acknowledged retirement.
                retiring[id] = runner
            } else {
                runner.close()
            }
            releaseUnusedReservation(runner)
            reconcileObservationWatchLocked()
        }
    }

    fun revokeRuns() {
        val (previous, owner) = synchronized(lock) {
            generation++
            workerWatch?.cancel(false)
            workerWatch = null
            lastObservation = null
            val previous = (runs.values + retiring.values).also {
                runs.clear()
                retiring.clear()
            }
            reconcileObservationWatchLocked()
            previous to observationOwner.takeUnless { closed }
        }
        previous.forEach {
            it.close()
            synchronized(lock) { releaseUnusedReservation(it) }
        }
        owner?.changed?.invoke()
    }

    override fun close() {
        synchronized(lock) { closed = true; observationOwner = null }
        revokeRuns()
    }

    private class Runner(val target: String, val uid: Int, private val authorized: () -> Boolean) : Closeable {
        // These flags and output coverage are guarded by the registry lock.
        var accepted = false
        var startPublicationAttempted = false
        var startPublications = 0
        var finished = false
        var captureFailureObserved = false
        var watch = false
        var outputHandoff = false
        val exchange = ReentrantLock()
        var outputUsers = 0 // Registry lock; includes readers holding detached buffers.
        @Volatile var pendingTermuxRead: PendingTermuxRead? = null
            private set
        @Volatile var pendingOutputTransfer: PendingOutputTransfer? = null
            private set
        @Synchronized fun installRead(value: PendingTermuxRead): Boolean {
            if (closed) return false
            check(pendingTermuxRead == null && pendingOutputTransfer == null)
            pendingTermuxRead = value
            return true
        }
        @Synchronized fun installOutput(value: PendingOutputTransfer): Boolean {
            if (closed) return false
            check(pendingTermuxRead == null && pendingOutputTransfer == null)
            pendingOutputTransfer = value
            return true
        }
        @Synchronized fun finishRead(value: PendingTermuxRead) {
            if (pendingTermuxRead === value) pendingTermuxRead = null
        }
        @Synchronized fun finishOutput(value: PendingOutputTransfer) {
            if (pendingOutputTransfer === value) pendingOutputTransfer = null
        }
        var nextOutputRecovery = 0L
        var coveredOutput = 0L
        fun isAuthorized() = runCatching(authorized).getOrDefault(false)
        private var closed = false
        private var server: ServerSocket? = null
        private var socket: Socket? = null
        private var terminal: Socket? = null
        private var terminalConfirmed: Termination? = null
        private var output: FinishedProcessOutput? = null
        private var captureFailed = false
        private val terminalFrame = ByteBuffer.allocate(5)

        @Synchronized fun isOpen() = !closed
        @Synchronized fun control() = socket
        @Synchronized fun retainedOutput() = output
        @Synchronized fun hasCaptureFailure() = captureFailed
        @Synchronized fun acceptFinishedOutput(termination: Termination, value: FinishedProcessOutput): Boolean {
            if (closed) return false
            // Validate a beacon that arrived during decoding as well.
            observeTerminal()?.let { check(it == termination) }
            confirmTerminal(termination)
            // Retirement must discard bytes immediately. Keep only the observed failure.
            captureFailed = value.outputEnd == ProcessOutputEnd.READ_ERROR
            output = value
            closeSocket()
            return true
        }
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
        @Synchronized fun terminalObservationLost() = terminal == null && terminalConfirmed == null
        @Synchronized fun revokeControl() {
            closed = true
            output = null
            pendingTermuxRead = null
            pendingOutputTransfer = null
            closeServer()
            closeSocket()
        }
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
        val maxSnapshotBytes = ResourceLimits.outputReservationBytes.toInt()
        const val workerWatchInterval = 200L
        // Previous 4s actual full-poll cadence, now only while real runners
        // need terminal observations or platform auth lacks change callbacks.
        const val activeObservationInterval = 4_000L
        const val outputRecoveryInterval = 2_000L
        const val outputRecoverySlice = 50L
        const val maxObservationBytes = 24 * 1024
        val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val random = SecureRandom()
        val workerWatches = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "phone-worker-output").apply { isDaemon = true }
        }.apply {
            removeOnCancelPolicy = true
            setKeepAliveTime(1, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }
        val timeouts = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "phone-worker-timeout").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
        fun Closeable.closeQuietly() { runCatching { close() } }
    }
}
