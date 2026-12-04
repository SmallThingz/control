package dev.aicore.app.phone

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import dev.aicore.app.phone.TunnelIncidentLog.NamedLogin.CertificateResult
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Only the pinned cloudflared login command. The facade owns attempts, UI, and cleanup retries.
 * Callbacks contain no raw output; OpenBrowser carries an ephemeral capability and must never be
 * logged or persisted. Callbacks may precede launch's return, including on the launching thread.
 * They must enqueue work without blocking or synchronously joining this child's monitors.
 * A URL is not authentication success: only a fresh certificate after exit/reap may be imported.
 */
internal object CloudflareLoginProcess {
    enum class Failure {
        TIMEOUT, MONITOR_FAILED, OUTPUT_READ_FAILED, LINE_TOO_LONG, OUTPUT_LIMIT,
        INVALID_URL, CONFLICTING_URL, CALLBACK_FAILED,
    }

    internal class CertificateReadException(val result: CertificateResult) :
        IllegalStateException("Cloudflare login certificate unavailable")

    sealed class Event {
        abstract val child: Child
        class OpenBrowser(override val child: Child, val url: String) : Event()
        class Exited(override val child: Child, val exitCode: Int) : Event()
        class Failed(override val child: Child, val reason: Failure) : Event()
        // No data-class toString: never turn a login URL into diagnostics.
    }

    fun launch(context: Context, ticket: Long, onEvent: (Long, Event) -> Unit): Child {
        var directory: File? = null
        val builder: ProcessBuilder
        try {
            check(context.getSystemService(UserManager::class.java)?.isUserUnlocked == true)
            val privateContext = context.applicationContext
            check(!privateContext.isDeviceProtectedStorage)
            val library = File(context.applicationInfo.nativeLibraryDir)
            val launcher = library.resolve("librc_tunnel_launcher.so")
            val binary = library.resolve("librc_cloudflared.so")
            check(Files.isRegularFile(launcher.toPath(), NOFOLLOW_LINKS) && launcher.canExecute())
            check(binary.canExecute() && pinnedBinary(binary.toPath()))
            val home = CloudflareLoginHomes.create(privateContext.noBackupFilesDir.toPath(), {
                Settings.Global.getInt(privateContext.contentResolver, Settings.Global.BOOT_COUNT, -1)
            }, SystemClock::elapsedRealtime).toFile()
            directory = home
            builder = ProcessBuilder(launcher.path, Process.myPid().toString(), binary.path,
                "tunnel", "--no-autoupdate", "--loglevel", "info", "--output", "json", "login")
                .directory(home).apply {
                    environment().clear()
                    environment().putAll(mapOf("HOME" to home.path, "TMPDIR" to home.path,
                        "PATH" to "/system/bin", "GODEBUG" to "netdns=cgo",
                        "SSL_CERT_DIR" to "/system/etc/security/cacerts"))
                    redirectInput(File("/dev/null"))
                    redirectErrorStream(true)
                    redirectOutput(ProcessBuilder.Redirect.PIPE)
                }
        } catch (_: Throwable) {
            directory?.delete() // No spawned process; remove only an empty private directory.
            throw IllegalStateException("Cloudflare login launch failed")
        }
        return launchOwned(checkNotNull(directory), ticket, onEvent, builder::start)
    }

    /** The actual launch path, with bounded host-test fault injection and no second scheduler. */
    internal fun launchOwned(
        directory: File,
        ticket: Long,
        onEvent: (Long, Event) -> Unit,
        spawn: () -> java.lang.Process,
        createMonitor: (Runnable, String) -> Thread = { task, name -> Thread(task, name).apply { isDaemon = true } },
        startMonitor: (Thread) -> Unit = { it.start() },
        timeoutMillis: Long = LOGIN_TIMEOUT_MILLIS,
    ): Child {
        val child: Child
        val process: java.lang.Process
        try {
            require(timeoutMillis in 1..LOGIN_TIMEOUT_MILLIS)
            child = Child(directory, ticket, onEvent, createMonitor, startMonitor, timeoutMillis)
            process = spawn()
        } catch (_: Throwable) {
            directory.delete()
            throw IllegalStateException("Cloudflare login launch failed")
        }
        child.attachAndStart(process)
        return child
    }

    class Child internal constructor(
        private val directory: File,
        private val ticket: Long,
        private val onEvent: (Long, Event) -> Unit,
        createMonitor: (Runnable, String) -> Thread,
        private val startMonitor: (Thread) -> Unit,
        private val timeoutMillis: Long,
    ) {
        private lateinit var process: java.lang.Process
        private var output: InputStream? = null
        private val events = Any()
        private val files = Any()
        @Volatile private var cancelled = false
        @Volatile private var failed = false
        @Volatile private var exitCode: Int? = null
        @Volatile private var reaped = false
        @Volatile private var cleanupStarted = false
        private var certificateRead = false
        private var cleaned = false
        private var emittedUrl: String? = null
        private val failures = Failure.entries.map { Event.Failed(this, it) }.toTypedArray()
        private val parser = LoginOutput()
        private val buffer = ByteArray(8192)
        private val reader = createMonitor(Runnable { readOutput() }, "control-cloudflare-login-output")
        private val waiter = createMonitor(Runnable { waitForExit() }, "control-cloudflare-login-exit")
        val isAlive: Boolean get() = process.isAlive

        internal fun attachAndStart(ownedProcess: java.lang.Process) {
            process = ownedProcess // Record ownership before all fallible post-spawn setup.
            try {
                output = process.inputStream
                startMonitor(waiter)
                startMonitor(reader)
            } catch (_: Throwable) { fail(Failure.MONITOR_FAILED) }
        }

        private fun readOutput() {
            try {
                val input = checkNotNull(output)
                while (!cancelled && !failed) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    parser.accept(buffer, count)
                    parser.failure?.let { fail(it); return }
                    val url = parser.url ?: continue
                    synchronized(events) {
                        if (!cancelled && !failed && !cleanupStarted && emittedUrl == null) {
                            emittedUrl = url
                            try { onEvent(ticket, Event.OpenBrowser(this, url)) }
                            catch (_: Throwable) { fail(Failure.CALLBACK_FAILED) }
                        }
                    }
                }
            } catch (_: Throwable) {
                if (!cancelled && !failed) fail(Failure.OUTPUT_READ_FAILED)
            } finally {
                buffer.fill(0)
                parser.finish() // A partial final line is never a browser URL.
            }
        }

        private fun waitForExit() {
            try {
                if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                    fail(Failure.TIMEOUT)
                    return
                }
                val code = process.exitValue()
                synchronized(events) {
                    exitCode = code
                    if (!cancelled && !failed && !cleanupStarted) {
                        try { onEvent(ticket, Event.Exited(this, code)) }
                        catch (_: Throwable) { fail(Failure.CALLBACK_FAILED) }
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                if (!cancelled) fail(Failure.MONITOR_FAILED)
            } catch (_: Throwable) {
                if (!cancelled) fail(Failure.MONITOR_FAILED)
            }
        }

        private fun fail(reason: Failure) {
            synchronized(events) {
                if (cancelled || failed || cleanupStarted) return
                failed = true
                emittedUrl = null
                try { onEvent(ticket, failures[reason.ordinal]) }
                catch (_: Throwable) { /* No callback text or output reaches diagnostics. */ }
                finally { runCatching { process.destroyForcibly() } }
            }
        }

        /** Revocation is synchronous; stream closure and monitor joins belong to the worker's reap. */
        fun cancel() {
            synchronized(events) {
                cancelled = true
                emittedUrl = null
            }
            runCatching { process.destroyForcibly() }
        }

        /** Does not cancel or erase a normal successful exit. False retains ALL child ownership. */
        fun reap(timeoutMillis: Long): Boolean {
            require(timeoutMillis in 0..MAX_REAP_MILLIS)
            if (reaped) return true
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
            fun remaining() = TimeUnit.NANOSECONDS.toMillis((deadline - System.nanoTime()).coerceAtLeast(0))
            try {
                if (process.isAlive && !process.waitFor(remaining(), TimeUnit.MILLISECONDS)) return false
                if (process.isAlive) return false
                if (cancelled || failed) runCatching { output?.close() }
                // Normal completion drains remaining URL/output before exposing the certificate.
                for (monitor in listOf(reader, waiter)) {
                    if (monitor === Thread.currentThread()) return false
                    if (monitor.isAlive) {
                        val left = remaining()
                        if (left <= 0) return false
                        monitor.join(left)
                        if (monitor.isAlive) return false
                    }
                }
                runCatching { output?.close() }
                runCatching { process.errorStream.close() }
                runCatching { process.outputStream.close() }
                reaped = true
                return true
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            } catch (_: Throwable) { return false }
        }

        /** A terminated child can have an exit value even when the waiter already reported a timeout. */
        internal fun reapedExitCode(): Int? {
            if (!reaped) return null
            return exitCode ?: runCatching { process.exitValue() }.getOrNull()
        }

        /** Caller owns/wipes returned bytes. No imported session or certificate text is retained here. */
        fun readCertificate(): ByteArray = synchronized(files) {
            var bytes: ByteArray? = null
            try {
                check(reaped && exitCode == 0 && !cancelled && !failed && !cleanupStarted && !certificateRead)
                check(synchronized(events) { emittedUrl != null })
                certificateRead = true
                val home = directory.toPath()
                val config = home.resolve(".cloudflared")
                val certificate = config.resolve("cert.pem")
                check(Files.isDirectory(home, NOFOLLOW_LINKS))
                check(Files.readAttributes(config, BasicFileAttributes::class.java, NOFOLLOW_LINKS).isDirectory)
                val attributes = Files.readAttributes(certificate, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                check(attributes.isRegularFile && attributes.size() in 1..MAX_CERTIFICATE_BYTES.toLong())
                Files.newByteChannel(certificate, setOf(READ, NOFOLLOW_LINKS)).use { channel ->
                    val bounded = ByteBuffer.allocate(MAX_CERTIFICATE_BYTES + 1)
                    try {
                        while (bounded.hasRemaining()) {
                            val count = channel.read(bounded)
                            if (count < 0) break
                            check(count > 0)
                        }
                        check(bounded.position() in 1..MAX_CERTIFICATE_BYTES)
                        bytes = bounded.array().copyOf(bounded.position())
                    } finally { bounded.array().fill(0) }
                }
                check(!cancelled && !failed && !cleanupStarted)
                checkNotNull(bytes)
            } catch (failure: Throwable) {
                bytes?.fill(0)
                throw CertificateReadException(if (failure is NoSuchFileException) CertificateResult.MISSING
                    else CertificateResult.UNREADABLE)
            }
        }

        /** Never follows symlinks or touches another HOME. False requires retaining this handle. */
        fun cleanup(): Boolean = synchronized(files) {
            if (!reaped) return@synchronized false
            cleanupStarted = true
            synchronized(events) { emittedUrl = null }
            if (cleaned) return@synchronized true
            val root = directory.toPath()
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MAX_REAP_MILLIS)
            var visits = 0
            fun withinBudget() = ++visits <= 64 && System.nanoTime() < deadline
            try {
                if (Files.isSymbolicLink(root)) return@synchronized false
                if (!Files.exists(root, NOFOLLOW_LINKS)) { cleaned = true; return@synchronized true }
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
                cleaned = !Files.exists(root, NOFOLLOW_LINKS)
                cleaned
            } catch (_: Throwable) { false }
        }
    }

    /** Pinned token/transfer.go prints the URL as a full ASCII stderr line even with JSON logging. */
    internal class LoginOutput {
        var url: String? = null
            private set
        var failure: Failure? = null
            private set
        private val line = ByteArray(MAX_LINE_BYTES)
        private var length = 0
        private var total = 0
        private var finished = false
        fun accept(bytes: ByteArray, count: Int = bytes.size) {
            require(count in 0..bytes.size)
            if (finished || failure != null) return
            for (index in 0 until count) {
                if (++total > MAX_OUTPUT_BYTES) { failure = Failure.OUTPUT_LIMIT; finish(); return }
                val value = bytes[index]
                if (value == 10.toByte()) {
                    val size = if (length > 0 && line[length - 1] == 13.toByte()) length - 1 else length
                    if (size > 0 && line.take(size).all { it.toInt() in 32..126 }) {
                        val text = String(line, 0, size, Charsets.US_ASCII)
                        if (text.startsWith("https://")) {
                            val candidate = canonicalLoginUrl(text)
                            if (candidate == null) failure = Failure.INVALID_URL
                            else if (url != null && url != candidate) failure = Failure.CONFLICTING_URL
                            else url = candidate
                        }
                    }
                    line.fill(0, 0, length); length = 0
                    if (failure != null) { finish(); return }
                } else {
                    if (length == line.size) { failure = Failure.LINE_TOO_LONG; finish(); return }
                    line[length++] = value
                }
            }
        }
        fun finish() { line.fill(0); length = 0; url = null; finished = true }
    }

    /** Exact Go url.Values.Encode output, with canonical padded base64url for the ephemeral key. */
    internal fun canonicalLoginUrl(value: String): String? {
        val match = LOGIN_URL.matchEntire(value) ?: return null
        val key = match.groupValues[1] + "="
        return try {
            val decoded = Base64.getUrlDecoder().decode(key)
            try {
                value.takeIf { decoded.size == 32 && Base64.getUrlEncoder().encodeToString(decoded) == key }
            } finally { decoded.fill(0) }
        } catch (_: IllegalArgumentException) { null }
    }

    internal fun pinnedBinary(path: Path): Boolean = try {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) false else {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(64 * 1024)
                try {
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        check(count > 0)
                        total += count
                        check(total <= 128L * 1024 * 1024)
                        digest.update(buffer, 0, count)
                    }
                } finally { buffer.fill(0) }
            }
            digest.digest().joinToString("") { "%02x".format(it) } == BINARY_SHA256
        }
    } catch (_: Exception) { false }

    private val LOGIN_URL = Regex("https://dash\\.cloudflare\\.com/argotunnel\\?aud=&callback=https%3A%2F%2Flogin\\.cloudflareaccess\\.org%2F([A-Za-z0-9_-]{43})%3D")
    internal const val BINARY_SHA256 = "be226f356c308a3e66511650185cdc4008e92a81227d7c787a31cec062f29a02"
    internal const val MAX_CERTIFICATE_BYTES = 32 * 1024
    internal const val MAX_LINE_BYTES = 4096
    internal const val MAX_OUTPUT_BYTES = 256 * 1024
    private const val LOGIN_TIMEOUT_MILLIS = 10 * 60_000L
    private const val MAX_REAP_MILLIS = 2000L
}
