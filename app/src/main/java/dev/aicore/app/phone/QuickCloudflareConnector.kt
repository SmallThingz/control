package dev.aicore.app.phone

import android.content.Context
import android.os.Process
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.io.IOException
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Real accountless connector only. PhoneTunnel remains the sole retry/generation owner.
 *
 * PRECONDITION: loopbackOrigin comes from an owned native PendingOAuthLease whose MCP
 * port is already bound and returns 503 for every public request, without static fallback.
 * This class never starts a listener, selects a provider, reads named credentials or activates auth.
 *
 * onEvent normally runs on a child reader/waiter thread. Monitoring setup failure invokes Failed
 * synchronously on the launching thread BEFORE launch returns; the consumer may not yet have
 * assigned its running child handle. Failed MUST synchronously close the captured native lease
 * without relying on that assignment, before queueing cleanup. Origin must be queued to PhoneTunnel's
 * scheduler, which checks ticket, event.child identity and isAlive before one-shot activation,
 * and checks them again before publishing readiness. A parser result is not a ready endpoint.
 */
internal object QuickCloudflareConnector {
    enum class Failure {
        PROCESS_EXITED, DISCOVERY_TIMEOUT, LINE_TOO_LONG, OUTPUT_LIMIT, INVALID_RECORD,
        INVALID_ORIGIN, CONFLICTING_ORIGIN, NO_ORIGIN, OUTPUT_CLOSED, OUTPUT_READ_FAILED,
        MONITOR_FAILED, CALLBACK_FAILED, RATE_LIMITED,
    }

    sealed class Event {
        abstract val child: Child
        class Origin(override val child: Child, val origin: String) : Event()
        class Failed(override val child: Child, val reason: Failure) : Event()
        // Provisioning evidence can arrive after the single terminal Failed event.
        class RateLimited(override val child: Child) : Event()
        // Deliberately no data-class toString: diagnostics must not acquire origins or raw output.
    }

    internal class TunnelCommand(loopbackOrigin: String) {
        private val endpoint = URI(loopbackOrigin)

        init {
            require(endpoint.scheme == "http" && endpoint.host == "127.0.0.1" &&
                endpoint.port in 1024..65535 && endpoint.rawUserInfo == null &&
                endpoint.rawPath.isNullOrEmpty() && endpoint.rawQuery == null && endpoint.rawFragment == null &&
                loopbackOrigin == "http://127.0.0.1:${endpoint.port}") { "Expected the bound native pending-listener origin" }
        }

        // cloudflared routes to --url but otherwise forwards the public Host to the loopback listener.
        fun arguments(metricsPort: Int) = listOf(
            "tunnel", "--no-autoupdate", "--loglevel", "info", "--output", "json",
            "--metrics", "127.0.0.1:$metricsPort", "--url", endpoint.toString(),
            "--http-host-header", endpoint.rawAuthority,
        )
    }

    fun launch(context: Context, loopbackOrigin: String, ticket: Long, onEvent: (Long, Event) -> Unit): Child {
        val command = TunnelCommand(loopbackOrigin)
        val library = File(context.applicationInfo.nativeLibraryDir)
        val launcher = library.resolve("librc_tunnel_launcher.so")
        val binary = library.resolve("librc_cloudflared.so")
        check(launcher.isFile && launcher.canExecute() && binary.isFile && binary.canExecute()) { "Quick tunnel client unavailable" }
        val directory = Files.createTempDirectory(deviceStorage(context).cacheDir.toPath(), "rc-quick-",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toFile()
        // Allocate the same loopback metrics endpoint used by PhoneTunnel's existing health polling.
        // This is NOT the origin port; the origin is already bound by the native lease.
        val builder: ProcessBuilder
        val metricsPort: Int
        try {
            metricsPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val args = listOf(launcher.path, Process.myPid().toString(), binary.path) + command.arguments(metricsPort)
            builder = ProcessBuilder(args).directory(directory).apply {
                environment().clear()
                environment().putAll(mapOf("HOME" to directory.path, "TMPDIR" to directory.path,
                    "PATH" to "/system/bin", "GODEBUG" to "netdns=cgo", "SSL_CERT_DIR" to "/system/etc/security/cacerts"))
                TunnelIncidentLog.configureLauncherEnvironment(context, environment())
                redirectInput(File("/dev/null"))
                redirectErrorStream(true)
                // Both output channels are drained through one bounded parser, never a disk log.
                redirectOutput(ProcessBuilder.Redirect.PIPE)
            }
        } catch (_: Throwable) {
            directory.delete() // Launch has not produced an owned child; remove only an empty directory.
            throw IllegalStateException("Quick tunnel launch failed")
        }
        return launchOwned(directory, metricsPort, ticket, onEvent, builder::start)
    }

    /** Small fault-injection seam for the actual launch path; no additional lifecycle owner.
     * Construct the receipt, callbacks and BOTH threads before a process can exist. After spawn,
     * attachAndStart retains that receipt even if stream acquisition or Thread.start throws Error.
     */
    internal fun launchOwned(
        directory: File,
        metricsPort: Int,
        ticket: Long,
        onEvent: (Long, Event) -> Unit,
        spawn: () -> java.lang.Process,
        createMonitor: (Runnable, String) -> Thread = { task, name -> Thread(task, name).apply { isDaemon = true } },
        startMonitor: (Thread) -> Unit = { it.start() },
    ): Child {
        val child: Child
        val process: java.lang.Process
        try {
            child = Child(directory, metricsPort, ticket, onEvent, createMonitor, startMonitor)
            process = spawn()
        } catch (_: Throwable) {
            directory.delete() // No process was returned; remove only our empty launch directory.
            throw IllegalStateException("Quick tunnel launch failed")
        }
        // Nothing fallible is initialized between receiving the process and recording its owner.
        child.attachAndStart(process)
        return child
    }

    class Child internal constructor(
        private val directory: File,
        val metricsPort: Int,
        private val ticket: Long,
        private val onEvent: (Long, Event) -> Unit,
        createMonitor: (Runnable, String) -> Thread,
        private val startMonitor: (Thread) -> Unit,
    ) {
        private lateinit var process: java.lang.Process
        val isAlive: Boolean get() = process.isAlive
        private val closing = AtomicBoolean(false)
        private val failed = AtomicBoolean(false)
        private val discovered = AtomicBoolean(false)
        @Volatile private var rateLimited = false
        private var startedNanos = 0L
        private var output: InputStream? = null
        // Failure reporting itself must not allocate an event after a monitor allocation failure.
        private val failureEvents = Failure.entries.map { Event.Failed(this, it) }.toTypedArray()
        private val rateLimitEvent = Event.RateLimited(this)
        private val reader = createMonitor(Runnable { readOutput() }, "control-quick-output")
        private val waiter = createMonitor(Runnable { waitForExit() }, "control-quick-exit")

        internal fun attachAndStart(ownedProcess: java.lang.Process) {
            process = ownedProcess
            try {
                startedNanos = System.nanoTime()
                output = process.inputStream
                // Exit observation is independent of the reader, health polling and scheduler backlog.
                startMonitor(waiter)
                startMonitor(reader)
            } catch (_: Throwable) {
                fail(Failure.MONITOR_FAILED)
            }
        }

        private fun readOutput() {
            val parser = QuickTunnelOriginParser()
            val buffer = ByteArray(8192)
            try {
                val input = checkNotNull(output)
                while (!closing.get()) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    parser.accept(buffer, count)
                    parser.failure?.let { fail(Failure.valueOf(it.name)); return }
                    val origin = parser.origin
                    if (origin != null && !failed.get() && !closing.get() && isAlive && discovered.compareAndSet(false, true)) {
                        try { onEvent(ticket, Event.Origin(this, origin)) }
                        catch (_: Exception) { fail(Failure.CALLBACK_FAILED); return }
                    }
                }
                parser.finish()
                if (parser.failure == QuickTunnelOriginParser.Failure.RATE_LIMITED) {
                    fail(Failure.RATE_LIMITED)
                    return
                }
                if (!closing.get()) fail(when {
                    !isAlive -> Failure.PROCESS_EXITED
                    parser.failure != null -> Failure.NO_ORIGIN
                    else -> Failure.OUTPUT_CLOSED
                })
            } catch (_: Exception) {
                if (!closing.get()) fail(Failure.OUTPUT_READ_FAILED)
            } finally {
                parser.finish()
                buffer.fill(0)
                // Also covers an unexpected reader termination, without emitting exception text.
                if (!closing.get() && !failed.get()) fail(Failure.OUTPUT_CLOSED)
                // The reader is the sole source of this event. Finish can find a complete
                // unterminated diagnostic after a read exception has already reported failure.
                if (parser.failure == QuickTunnelOriginParser.Failure.RATE_LIMITED) {
                    rateLimited = true
                    runCatching { onEvent(ticket, rateLimitEvent) }
                }
            }
        }

        private fun waitForExit() {
            try {
                val left = DISCOVERY_TIMEOUT_MILLIS - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos)
                val exited = process.waitFor(left.coerceAtLeast(1), TimeUnit.MILLISECONDS)
                if (!exited && !discovered.get() && !closing.get()) fail(Failure.DISCOVERY_TIMEOUT)
                process.waitFor()
                if (!closing.get()) fail(Failure.PROCESS_EXITED)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                if (!closing.get()) fail(Failure.MONITOR_FAILED)
            } catch (_: Exception) {
                if (!closing.get()) fail(Failure.MONITOR_FAILED)
            }
        }

        private fun fail(reason: Failure) {
            if (reason == Failure.RATE_LIMITED) rateLimited = true
            if (closing.get() || !failed.compareAndSet(false, true)) return
            try {
                // The consumer closes the captured native gate HERE, not later on its worker.
                onEvent(ticket, failureEvents[reason.ordinal])
            } catch (_: Throwable) {
                // Never log callback details or raw process output. Force termination below; the
                // PhoneTunnel owner also observes isAlive and retains responsibility for cleanup.
            } finally {
                // Destroy can close the pipe, including unread output from an already exited child.
                runCatching { if (process.isAlive) process.destroyForcibly() }
            }
        }

        /** Called on the tunnel worker after gate revocation, before closing the output pipe. */
        fun rateLimitedAfterExitDrain(): Boolean {
            if (!isAlive && !discovered.get() && !rateLimited && !closing.get()) {
                try {
                    reader.join(EXIT_DRAIN_MILLIS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            return rateLimited
        }

        /** Only after the consumer has synchronously closed its native gate. */
        fun closeOutput() {
            closing.set(true)
            runCatching { output?.close() }
        }

        /** False means the process or its monitors could not be confirmed stopped.
         * After reaping, bounded deletion is best effort. Residue stays in the private app cache.
         */
        fun terminateAndReap(timeoutMillis: Long): Boolean {
            require(timeoutMillis in 0..MAX_REAP_MILLIS)
            closing.set(true)
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            fun remaining() = TimeUnit.NANOSECONDS.toMillis((deadline - System.nanoTime()).coerceAtLeast(0))
            if (process.isAlive) runCatching { process.destroyForcibly() }
            try {
                if (process.isAlive && !process.waitFor(remaining(), TimeUnit.MILLISECONDS)) return false
                if (process.isAlive) return false
                runCatching { output?.close() }
                runCatching { process.errorStream.close() }
                runCatching { process.outputStream.close() }
                for (thread in listOf(reader, waiter)) {
                    if (thread === Thread.currentThread()) return false
                    if (thread.isAlive) {
                        val left = remaining()
                        if (left <= 0) return false
                        thread.join(left) // Never join(0), which would wait without a bound.
                        if (thread.isAlive) return false
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            } catch (_: Throwable) {
                return false
            }
            deleteOwnedDirectory(deadline)
            return true
        }

        private fun deleteOwnedDirectory(deadline: Long) {
            try {
                val root = directory.toPath()
                if (Files.isSymbolicLink(root) || !Files.exists(root, NOFOLLOW_LINKS)) return
                var visited = 0
                fun withinBudget() = ++visited <= 256 && System.nanoTime() < deadline
                // No FOLLOW_LINKS: delete a child symlink itself, never anything it points at.
                Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                        if (withinBudget()) FileVisitResult.CONTINUE else FileVisitResult.TERMINATE

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (!withinBudget()) return FileVisitResult.TERMINATE
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                        if (error != null) throw error
                        if (!withinBudget()) return FileVisitResult.TERMINATE
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                })
            } catch (_: Throwable) {
                // A cache deletion failure cannot keep the reaped child's listener reserved.
            }
        }
    }

    private const val DISCOVERY_TIMEOUT_MILLIS = 60_000L
    private const val EXIT_DRAIN_MILLIS = 1_000L
    private const val MAX_REAP_MILLIS = 2_000L
}
