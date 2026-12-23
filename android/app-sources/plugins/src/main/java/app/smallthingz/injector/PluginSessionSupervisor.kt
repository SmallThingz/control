package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** One real child pipe. No Android, root acquisition, persistence, or process restart here. */
internal class PluginSessionSupervisor(
    private val process: Process,
    val id: String,
    initiallyStopped: Boolean = false,
    private val timing: Timing = Timing(),
) {
    internal data class Timing(val heartbeatMs: Long = 3000, val acknowledgementMs: Long = 15_000,
                               val readyMs: Long = 20_000, val stopMs: Long = 20_000,
                               val configurationMs: Long = acknowledgementMs)
    internal data class End(val restored: Boolean, val code: Int?, val summary: String, val log: String)
    private class Configuration(val sequence: Long, val frame: String, val beforeDispatch: (() -> Unit)?) {
        val result = CompletableFuture<Unit>()
        val requestedAt = System.nanoTime()
        var dispatched = false // Owned by watch().
    }
    val ready = CompletableFuture<Unit>()
    val terminal = CompletableFuture<End>()
    private val stopping = AtomicBoolean(initiallyStopped)
    private val disconnecting = AtomicBoolean(false)
    private val protocol = PluginSessionProtocol(id)
    private val configurationLock = Any()
    private var configuration: Configuration? = null
    private var configurationSequence = 0L

    init { Thread(::watch, "plugin-session-$id").apply { isDaemon = true; start() } }

    fun stop(): CompletableFuture<End> { stopping.set(true); return terminal }
    /** Loss of the service/owner closes stdin. The hook owns EOF restoration. */
    fun disconnect() { disconnecting.set(true); stopping.set(true) }

    fun configure(values: Map<String, Any>, beforeDispatch: (() -> Unit)? = null): CompletableFuture<Unit> = synchronized(configurationLock) {
        try {
            check(!stopping.get() && ready.isDone && !ready.isCompletedExceptionally && process.isAlive) {
                "Session is unavailable for configuration."
            }
            check(configuration == null) { "Session configuration is already pending." }
            check(configurationSequence < Long.MAX_VALUE) { "Session configuration sequence exhausted." }
            val sequence = configurationSequence + 1
            val request = Configuration(sequence, protocol.configure(sequence, values), beforeDispatch)
            configurationSequence = sequence
            configuration = request
            request.result
        } catch (error: RuntimeException) {
            CompletableFuture<Unit>().apply { completeExceptionally(error) }
        }
    }

    private fun pendingConfiguration() = synchronized(configurationLock) { configuration }

    private fun completeConfiguration(request: Configuration, error: Exception? = null) {
        synchronized(configurationLock) { configuration = null }
        if (error == null) request.result.complete(Unit) else request.result.completeExceptionally(error)
    }

    private fun watch() {
        val log = ByteArrayOutputStream()
        val line = ByteArrayOutputStream()
        var oversized = false
        var diagnostic = ""
        var failure: String? = null
        val start = System.nanoTime()
        var sentAt = start
        var stopAt: Long? = null
        var pipeClosed = false
        var pipeWrite: FutureTask<Unit>? = null
        val writer = Executors.newSingleThreadExecutor { task ->
            Thread(task, "plugin-session-write-$id").apply { isDaemon = true }
        }
        fun millis(since: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since)
        fun failConfiguration(message: String) {
            pendingConfiguration()?.let { completeConfiguration(it, IllegalStateException(message)) }
        }
        fun closePipe() {
            if (pipeClosed) return
            pipeClosed = true
            Thread({ runCatching { process.outputStream.close() } }, "plugin-session-close-$id")
                .apply { isDaemon = true; start() }
        }
        fun forceDestroy() {
            // Process cleanup can wait behind any blocked stdin write, including STOP.
            Thread({ runCatching { process.destroyForcibly() } }, "plugin-session-destroy-$id")
                .apply { isDaemon = true; start() }
        }
        fun send(frame: String) {
            process.outputStream.write(frame.toByteArray(StandardCharsets.US_ASCII))
            process.outputStream.flush()
        }
        fun writePipe(action: () -> Unit) {
            check(pipeWrite == null)
            val write = FutureTask<Unit> { action() }
            pipeWrite = write
            writer.execute(write)
        }
        fun finish(code: Int?): End {
            stopping.set(true)
            failConfiguration("Session ended before confirming configuration.")
            val restored = protocol.restored && code == 0
            val summary = when {
                restored -> failure?.let { "$it Original state was restored." } ?: "Session restored."
                failure != null -> failure!!
                code == 0 -> "Session exited without a restoration acknowledgement."
                diagnostic.isNotEmpty() -> diagnostic
                else -> "Session restoration is unconfirmed."
            }
            return End(restored, code, summary, log.toString("UTF-8"))
        }
        try {
            if (!stopping.get()) {
                val heartbeat = protocol.heartbeat()
                writePipe { send(heartbeat) }
                sentAt = System.nanoTime()
            }
            val buffer = ByteArray(8192)
            while (true) {
                val finishedWrite = pipeWrite?.takeIf { it.isDone }
                if (finishedWrite != null) {
                    pipeWrite = null
                    if (!stopping.get()) finishedWrite.get()
                }
                if (stopping.get()) {
                    if (stopAt == null) stopAt = System.nanoTime()
                    failConfiguration("Session stopped before confirming configuration.")
                    if (pipeWrite == null && !pipeClosed) {
                        if (disconnecting.get()) closePipe() else {
                            pipeClosed = true
                            writePipe {
                                try { send(protocol.stop()) }
                                finally { runCatching { process.outputStream.close() } }
                            }
                        }
                    }
                }
                // Bound each drain so an output flood cannot starve STOP/deadline handling.
                var budget = 65536
                while (budget > 0 && process.inputStream.available() > 0) {
                    val count = process.inputStream.read(buffer, 0, minOf(buffer.size, budget, process.inputStream.available()))
                    if (count <= 0) break
                    budget -= count
                    log.write(buffer, 0, minOf(count, 65536 - log.size()))
                    for (index in 0 until count) {
                        val byte = buffer[index]
                        if (byte.toInt() == 10) {
                            val text = line.toString("UTF-8").removeSuffix("\r")
                            if (oversized && text.substringBefore(' ') in setOf("READY", "ACK", "RESTORED"))
                                throw IllegalArgumentException("Oversized session frame")
                            if (protocol.isConfigurationReply(text)) {
                                val request = pendingConfiguration()
                                if (!oversized && request != null && request.dispatched && !stopping.get() &&
                                    millis(request.requestedAt) < timing.configurationMs
                                ) {
                                    when (protocol.configurationReply(text, request.sequence)) {
                                        true -> completeConfiguration(request)
                                        false -> completeConfiguration(request,
                                            IllegalArgumentException("Worker rejected session configuration."))
                                        null -> Unit
                                    }
                                }
                            } else if (!oversized && protocol.receive(text)) {
                                if (protocol.ready && protocol.acknowledged >= 1 && !stopping.get() && !protocol.restored)
                                    ready.complete(Unit)
                                if (protocol.restored) stopping.set(true)
                            } else if (text.isNotBlank()) diagnostic = text.take(300)
                            line.reset(); oversized = false
                        } else if (line.size() < 256) line.write(byte.toInt()) else oversized = true
                    }
                }
                if (!process.isAlive && process.inputStream.available() == 0) {
                    terminal.complete(finish(process.exitValue()))
                    return
                }
                if (!stopping.get()) {
                    val request = pendingConfiguration()
                    if (request != null && millis(request.requestedAt) >= timing.configurationMs)
                        failConfiguration("Session configuration was not acknowledged.")
                    if (!ready.isDone && millis(start) >= timing.readyMs) {
                        failure = "Session did not acknowledge startup."
                        stopping.set(true)
                    } else if (protocol.sent != protocol.acknowledged && millis(sentAt) >= timing.acknowledgementMs) {
                        failure = "Session heartbeat was not acknowledged."
                        stopping.set(true)
                    } else if (pipeWrite == null && protocol.sent == protocol.acknowledged &&
                        millis(sentAt) >= timing.heartbeatMs
                    ) {
                        val heartbeat = protocol.heartbeat()
                        writePipe { send(heartbeat) }
                        sentAt = System.nanoTime()
                    }
                    val pending = pendingConfiguration()
                    if (!stopping.get() && pipeWrite == null && pending != null && !pending.dispatched) {
                        // All writes share one slot; even a short control frame can meet a full pipe.
                        pending.dispatched = true
                        writePipe {
                            if (!stopping.get() && millis(pending.requestedAt) < timing.configurationMs) {
                                // Only this CONFIG is guarded. Rejection cannot stop the established
                                // session or suppress its heartbeats, STOP, or restoration cleanup.
                                try { pending.beforeDispatch?.invoke() }
                                catch (denied: Exception) {
                                    synchronized(configurationLock) {
                                        if (configuration === pending) completeConfiguration(pending, denied)
                                    }
                                    return@writePipe
                                }
                                send(pending.frame)
                            }
                        }
                    }
                }
                if (stopAt?.let { millis(it) >= timing.stopMs } == true) {
                    failure = "Session did not confirm restoration before the stop deadline."
                    forceDestroy()
                    process.waitFor(200, TimeUnit.MILLISECONDS)
                    terminal.complete(finish(null))
                    return
                }
                process.waitFor(20, TimeUnit.MILLISECONDS)
            }
        } catch (error: Exception) {
            failure = error.message ?: "Session channel failed."
            stopping.set(true)
            failConfiguration("Session channel failed before confirming configuration.")
            closePipe()
            // Keep the root worker's EOF/lease restoration opportunity. No replacement worker.
            try {
                process.waitFor(timing.stopMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            if (process.isAlive) forceDestroy()
            terminal.complete(finish(if (process.isAlive) null else process.exitValue()))
        } finally {
            writer.shutdownNow()
            closePipe()
            runCatching { process.inputStream.close() }
            if (!terminal.isDone) terminal.complete(finish(null))
            if (!ready.isDone) ready.completeExceptionally(IllegalStateException(terminal.getNow(null)?.summary ?: "Session ended before startup"))
        }
    }
}
