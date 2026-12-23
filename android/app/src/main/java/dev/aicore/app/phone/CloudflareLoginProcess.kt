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
import java.net.URI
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
import org.json.JSONObject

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

    enum class TerminalCategory {
        TRANSFER_FAILED, TRANSFER_EXHAUSTED, TRANSFER_SERVER_ERROR,
        CERTIFICATE_DECODE_FAILED, CERTIFICATE_ENCODE_FAILED, CERTIFICATE_WRITE_FAILED, UNCLASSIFIED,
    }

    enum class TransferCause {
        HTTP_PROTOCOL, REQUEST_EOF, REQUEST_TIMEOUT, REDIRECT_LIMIT, REQUEST_OTHER,
        TLS_HANDSHAKE_TIMEOUT, TLS_VERIFY_ROOTS_UNAVAILABLE, TLS_VERIFY_UNKNOWN_AUTHORITY,
        TLS_VERIFY_VALIDITY, TLS_VERIFY_HOSTNAME, TLS_VERIFY_OTHER, TLS_OTHER, DNS_LOOKUP,
        SOCKET_CONNECTION_REFUSED, SOCKET_CONNECTION_RESET, SOCKET_NETWORK_UNREACHABLE,
        SOCKET_PERMISSION_DENIED, SOCKET_BROKEN_PIPE, SOCKET_TIMEOUT, SOCKET_OTHER,
        UNEXPECTED_EOF, BODY_FRAMING, BODY_TIMEOUT, UNWRAPPED_OTHER,
    }

    data class TerminalError(
        val category: TerminalCategory,
        val httpStatus: Int? = null,
        val transferCause: TransferCause? = null,
    )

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
        drainClock: () -> Long = System::nanoTime,
    ): Child {
        val child: Child
        val process: java.lang.Process
        try {
            require(timeoutMillis in 1..LOGIN_TIMEOUT_MILLIS)
            child = Child(directory, ticket, onEvent, createMonitor, startMonitor, timeoutMillis, drainClock)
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
        private val drainClock: () -> Long,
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
        @Volatile private var drainCutoff = false
        @Volatile private var drainDeadlineNanos: Long? = null
        private var outputEofNanos: Long? = null // Read only after the reader has joined.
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
                while (!cancelled && !failed && !drainCutoff) {
                    val count = input.read(buffer)
                    if (drainCutoff) break
                    if (count < 0) {
                        outputEofNanos = drainClock()
                        break
                    }
                    if (count == 0) continue
                    if (drainDeadlineNanos?.let { it - drainClock() <= 0 } == true) break
                    parser.accept(buffer, count)
                    parser.failure?.let { fail(it); return }
                    val url = parser.url ?: continue
                    synchronized(events) {
                        if (!cancelled && !failed && !drainCutoff && !cleanupStarted && emittedUrl == null) {
                            emittedUrl = url
                            try { onEvent(ticket, Event.OpenBrowser(this, url)) }
                            catch (_: Throwable) { fail(Failure.CALLBACK_FAILED) }
                        }
                    }
                }
            } catch (_: Throwable) {
                if (!cancelled && !failed) fail(Failure.OUTPUT_READ_FAILED, observedReadFailureAt = drainClock())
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
                val observedAt = drainClock()
                val code = process.exitValue()
                val deadline = if (code != 0) observedAt + TimeUnit.MILLISECONDS.toNanos(MAX_REAP_MILLIS) else null
                synchronized(events) {
                    exitCode = code
                    if (!cancelled && !failed && !cleanupStarted) {
                        drainDeadlineNanos = deadline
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

        private fun fail(reason: Failure, observedReadFailureAt: Long? = null) {
            synchronized(events) {
                if (cancelled || failed || drainCutoff || cleanupStarted) return
                // A late read exception cannot replace an already ended drain window
                // just because the cleanup worker has yet to close the pipe.
                if (observedReadFailureAt != null && drainDeadlineNanos?.let { it - observedReadFailureAt < 0 } == true) return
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
        fun reap(timeoutMillis: Long, drainNonzeroExit: Boolean = false): Boolean {
            require(timeoutMillis in 0..MAX_REAP_MILLIS)
            if (reaped) return true
            // Only the first cleanup of a natural nonzero exit can drain. Later calls
            // may still join owned monitors but never open a second drain window.
            val drainDeadline = drainDeadlineNanos.takeIf { drainNonzeroExit && !drainCutoff && !cancelled && !failed }
            val deadline = drainDeadline ?: (System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis))
            fun remaining(): Long {
                val now = if (drainDeadline != null) drainClock() else System.nanoTime()
                return TimeUnit.NANOSECONDS.toMillis((deadline - now).coerceAtLeast(0))
            }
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
            finally {
                if (drainDeadline != null && !reaped && !cancelled && !failed) {
                    drainCutoff = true
                    runCatching { output?.close() }
                }
            }
        }

        /** A terminated child can have an exit value even when the waiter already reported a timeout. */
        internal fun reapedExitCode(): Int? {
            if (!reaped) return null
            return exitCode ?: runCatching { process.exitValue() }.getOrNull()
        }

        internal fun reapedTerminalError(): TerminalError? {
            if (!reaped || cancelled || failed) return null
            val deadline = drainDeadlineNanos ?: return null
            val eof = outputEofNanos ?: return unclassifiedTerminal
            return if (!drainCutoff && deadline - eof >= 0) parser.terminalError() else unclassifiedTerminal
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
        private var terminal: TerminalError? = null
        private var terminalUnclassified = false
        private var plainTerminal = false

        fun accept(bytes: ByteArray, count: Int = bytes.size) {
            require(count in 0..bytes.size)
            if (finished || failure != null) return
            for (index in 0 until count) {
                if (++total > MAX_OUTPUT_BYTES) { failure = Failure.OUTPUT_LIMIT; finish(); return }
                val value = bytes[index]
                if (value == 10.toByte()) {
                    val size = if (length > 0 && line[length - 1] == 13.toByte()) length - 1 else length
                    if (size > 0) consumeLine(size)
                    line.fill(0, 0, length); length = 0
                    if (failure != null) { finish(); return }
                } else {
                    if (length == line.size) { failure = Failure.LINE_TOO_LONG; finish(); return }
                    line[length++] = value
                }
            }
        }

        private fun consumeLine(size: Int) {
            val ascii = line.take(size).all { it.toInt() in 32..126 }
            if (!ascii && url == null) return
            val text = if (ascii) String(line, 0, size, Charsets.US_ASCII) else try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(line, 0, size)).toString()
            } catch (_: Exception) {
                if (!plainTerminal) terminalUnclassified = true
                return
            }
            if (ascii && text.startsWith("https://")) {
                val candidate = canonicalLoginUrl(text)
                if (candidate == null) failure = Failure.INVALID_URL
                else if (url != null && url != candidate) failure = Failure.CONFLICTING_URL
                else url = candidate
            } else if (url != null && !plainTerminal && !terminalUnclassified) {
                // Diagnostic recognition must never create a process failure.
                runCatching { observeTerminal(text) }.onFailure { terminalUnclassified = true }
            }
        }

        private fun observeTerminal(text: String) {
            if (text.isBlank() || text == LOGIN_BROWSER_FALLBACK || text == LOGIN_BROWSER_OPENED) return
            if (!text.startsWith('{')) {
                // The CLI prints its error as plain stderr after structured logging.
                // Continuation lines may contain a remote body and cannot change the category.
                plainTerminal = true
                val separator = text.indexOf(": ", CERTIFICATE_WRITE_PREFIX.length)
                if (text.startsWith(CERTIFICATE_WRITE_PREFIX) &&
                    separator > CERTIFICATE_WRITE_PREFIX.length && separator + 2 < text.length) {
                    noteTerminal(TerminalError(TerminalCategory.CERTIFICATE_WRITE_FAILED))
                }
                return
            }
            val record = strictLogRecord(text)
            if (record == null) {
                terminalUnclassified = true
                return
            }
            if (record.opt("level") != "error") return
            val message = record.opt("message") as? String ?: return
            val candidate = when {
                message.startsWith(TRANSFER_MESSAGE_PREFIX) -> transferError(record.opt("error") as? String, url ?: return)
                message == "failed to decode origin certificate" -> TerminalError(TerminalCategory.CERTIFICATE_DECODE_FAILED)
                message == "failed to encode origin certificate" -> TerminalError(TerminalCategory.CERTIFICATE_ENCODE_FAILED)
                else -> return
            }
            noteTerminal(candidate)
        }

        private fun noteTerminal(candidate: TerminalError) {
            if (terminal == null) terminal = candidate
            else if (terminal != candidate) terminalUnclassified = true
        }

        fun finish() {
            if (length != 0 || failure != null) terminalUnclassified = true
            line.fill(0)
            length = 0
            url = null
            finished = true
        }

        fun terminalError(): TerminalError = if (finished && !terminalUnclassified) terminal ?: unclassifiedTerminal
            else unclassifiedTerminal
    }

    // The pinned zerolog login records are compact flat objects of string fields.
    // Validate that grammar and field uniqueness before Android's lenient JSON parser.
    private const val JSON_STRING = """\x22(?:[^\x22\\\x00-\x1f]|\\(?:[\x22\\/bfnrt]|u[0-9a-fA-F]{4}))*+\x22"""
    private const val LOG_FIELD = """\x22([a-z]+)\x22:""" + JSON_STRING
    private val logRecord = Regex("""\{$LOG_FIELD(?:,$LOG_FIELD)*+\}""")
    private val logField = Regex(LOG_FIELD)
    private val serverErrorPrefix = Regex("""^error on request ([0-9]{3}): """)
    private val unclassifiedTerminal = TerminalError(TerminalCategory.UNCLASSIFIED)
    private const val CERTIFICATE_WRITE_PREFIX = "error writing cert to "
    private const val TRANSFER_MESSAGE_PREFIX = "Failed to write the certificate.\n\n" +
        "Your browser will download the certificate instead. You will have to manually\ncopy it to the following path:\n\n"
    private const val LOGIN_BROWSER_FALLBACK = "Leave cloudflared running to download the cert automatically."
    private const val LOGIN_BROWSER_OPENED = "If the browser failed to open, please visit the URL above directly in your browser."

    private fun strictLogRecord(text: String): JSONObject? {
        if (!logRecord.matches(text)) return null
        val fields = logField.findAll(text).map { it.groupValues[1] }.toList()
        if (fields.size != fields.toSet().size) return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private fun transferError(error: String?, loginUrl: String): TerminalError {
        // RunTransfer puts the remote body after this envelope. Only the status belongs in diagnostics.
        val status = error?.let { serverErrorPrefix.find(it) }?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it >= 500 }
        if (status != null) return TerminalError(TerminalCategory.TRANSFER_SERVER_ERROR, status)
        if (error == "Failed to fetch resource") return TerminalError(TerminalCategory.TRANSFER_EXHAUSTED)
        val cause = when {
            error == null -> null
            error.startsWith("Get ") -> {
                // net/url uses %q. Every byte of the expected padded capability is quote-safe ASCII.
                val key = LOGIN_URL.matchEntire(loginUrl)?.groupValues?.get(1)
                val prefix = "Get \"https://$TRANSFER_HOST/$key=\": "
                if (key != null && error.startsWith(prefix)) requestCause(error.substring(prefix.length))
                else TransferCause.REQUEST_OTHER
            }
            error == "unexpected EOF" -> TransferCause.UNEXPECTED_EOF
            error in bodyFramingErrors -> TransferCause.BODY_FRAMING
            error in bodyTimeoutErrors -> TransferCause.BODY_TIMEOUT
            else -> TransferCause.UNWRAPPED_OTHER
        }
        return TerminalError(TerminalCategory.TRANSFER_FAILED, transferCause = cause)
    }

    private fun requestCause(error: String): TransferCause {
        val http1Wrapper = http1ReadWrappers.firstOrNull { error.startsWith(it) }
        if (http1Wrapper != null) {
            val inner = error.substring(http1Wrapper.length)
            return when {
                inner == "EOF" || inner == "unexpected EOF" -> TransferCause.REQUEST_EOF
                malformedResponsePrefixes.any { inner.startsWith(it) } -> TransferCause.HTTP_PROTOCOL
                else -> TransferCause.REQUEST_OTHER
            }
        }
        return when {
            malformedResponsePrefixes.any { error.startsWith(it) } || http2Error.containsMatchIn(error) ||
                error == "http: server gave HTTP response to HTTPS client" -> TransferCause.HTTP_PROTOCOL
            error == "net/http: TLS handshake timeout" ||
                error == "net/http: TLS handshake timeout$REQUEST_TIMEOUT_SUFFIX" -> TransferCause.TLS_HANDSHAKE_TIMEOUT
            error.startsWith(TLS_VERIFY_PREFIX) -> tlsVerificationCause(error.substring(TLS_VERIFY_PREFIX.length))
            error.startsWith("tls: ") || error.startsWith("remote error: tls: ") -> TransferCause.TLS_OTHER
            isTransferDnsError(error) -> TransferCause.DNS_LOOKUP
            error in requestTimeoutErrors -> TransferCause.REQUEST_TIMEOUT
            error == "stopped after 10 redirects" -> TransferCause.REDIRECT_LIMIT
            error == "EOF" || error == "unexpected EOF" -> TransferCause.REQUEST_EOF
            else -> socketCause(error) ?: TransferCause.REQUEST_OTHER
        }
    }

    private fun tlsVerificationCause(error: String): TransferCause = when {
        error == TLS_ROOTS_UNAVAILABLE || error.startsWith("$TLS_ROOTS_UNAVAILABLE; ") ->
            TransferCause.TLS_VERIFY_ROOTS_UNAVAILABLE
        error == TLS_UNKNOWN_AUTHORITY || error.startsWith("$TLS_UNKNOWN_AUTHORITY (possibly because of \"") ->
            TransferCause.TLS_VERIFY_UNKNOWN_AUTHORITY
        error.startsWith("x509: certificate has expired or is not yet valid: ") ->
            TransferCause.TLS_VERIFY_VALIDITY
        error == "x509: certificate relies on legacy Common Name field, use SANs instead" ||
            error == "x509: certificate is not valid for any names, but wanted to match $TRANSFER_HOST" ||
            certificateNameMismatch.matches(error) -> TransferCause.TLS_VERIFY_HOSTNAME
        else -> TransferCause.TLS_VERIFY_OTHER
    }

    private fun isTransferDnsError(error: String): Boolean {
        val dial = tcpDialPrefix.find(error)
        val lookup = if (dial == null) error else error.substring(dial.range.last + 1)
        if (lookup.startsWith("lookup $TRANSFER_HOST: ")) return true
        val prefix = "lookup $TRANSFER_HOST on "
        if (!lookup.startsWith(prefix)) return false
        val end = lookup.indexOf(": ", prefix.length)
        return end >= 0 && isNumericEndpoint(lookup.substring(prefix.length, end))
    }

    private fun socketCause(error: String): TransferCause? {
        val operation = tcpOperationPrefix.find(error) ?: return null
        val start = operation.range.last + 1
        val end = error.indexOf(": ", start)
        if (end < 0 || !error.substring(start, end).split("->", limit = 2).all(::isNumericEndpoint)) return null
        val syscall = if (operation.groupValues[1] == "dial") "connect" else operation.groupValues[1]
        val leaf = error.substring(end + 2).removePrefix("$syscall: ")
        return when (leaf) {
            "connection refused" -> TransferCause.SOCKET_CONNECTION_REFUSED
            "connection reset by peer" -> TransferCause.SOCKET_CONNECTION_RESET
            "network is unreachable", "no route to host" -> TransferCause.SOCKET_NETWORK_UNREACHABLE
            "permission denied", "operation not permitted" -> TransferCause.SOCKET_PERMISSION_DENIED
            "broken pipe" -> TransferCause.SOCKET_BROKEN_PIPE
            "i/o timeout", "connection timed out" -> TransferCause.SOCKET_TIMEOUT
            else -> TransferCause.SOCKET_OTHER
        }
    }

    private fun isNumericEndpoint(endpoint: String): Boolean {
        val match = numericEndpoint.matchEntire(endpoint) ?: return false
        if (match.groupValues[2].toInt() > 65535) return false
        val host = match.groupValues[1]
        // URI validates the numeric IPv6 literal without resolving it. Scope names are never emitted.
        if (host.startsWith('[')) return runCatching { URI("http://$endpoint").host != null }.getOrDefault(false)
        return host.split('.').all { it.toInt() <= 255 }
    }

    private const val TRANSFER_HOST = "login.cloudflareaccess.org"
    private const val TLS_VERIFY_PREFIX = "tls: failed to verify certificate: "
    private const val TLS_ROOTS_UNAVAILABLE = "x509: failed to load system roots and no roots provided"
    private const val TLS_UNKNOWN_AUTHORITY = "x509: certificate signed by unknown authority"
    private const val REQUEST_TIMEOUT_SUFFIX = " (Client.Timeout exceeded while awaiting headers)"
    private const val BODY_TIMEOUT_SUFFIX = " (Client.Timeout or context cancellation while reading body)"
    private val http1ReadWrappers = listOf(
        "net/http: HTTP/1.x transport connection broken: ",
        "net/http: Transport failed to read from server: ",
    )
    private val malformedResponsePrefixes = listOf(
        "malformed HTTP response \"",
        "malformed HTTP status code \"",
        "malformed HTTP version \"",
        "malformed MIME header initial line: \"",
        "malformed MIME header line: \"",
        "malformed MIME header: missing colon: \"",
    )
    // Go's HTTP/2 error codes and envelope are local. The optional explanation can come from the peer.
    private const val HTTP2_CODE = "(?:NO_ERROR|PROTOCOL_ERROR|INTERNAL_ERROR|FLOW_CONTROL_ERROR|SETTINGS_TIMEOUT|" +
        "STREAM_CLOSED|FRAME_SIZE_ERROR|REFUSED_STREAM|CANCEL|COMPRESSION_ERROR|CONNECT_ERROR|ENHANCE_YOUR_CALM|" +
        "INADEQUATE_SECURITY|HTTP_1_1_REQUIRED|unknown error code 0x[0-9a-f]+)"
    private val http2Error = Regex(
        "^(?:stream error: stream ID [0-9]+; $HTTP2_CODE(?:; |\\z)|connection error: $HTTP2_CODE\\z|" +
            "http2: connection error: $HTTP2_CODE: )"
    )
    private val certificateNameMismatch = Regex(
        """x509: certificate is valid for (?:[A-Za-z0-9_.*-]++(?:, [A-Za-z0-9_.*-]++){0,98}, not |""" +
            """[1-9][0-9]{2,} names, but none matched )""" + Regex.escape(TRANSFER_HOST)
    )
    private val tcpDialPrefix = Regex("""^dial tcp[46]?: """)
    private val tcpOperationPrefix = Regex("""^(dial|read|write) tcp[46]? """)
    private val numericEndpoint = Regex("""((?:[0-9]{1,3}\.){3}[0-9]{1,3}|\[[0-9A-Fa-f:.]+(?:%[A-Za-z0-9_.-]+)?\]):([0-9]{1,5})""")
    private val requestTimeoutErrors = setOf(
        "context deadline exceeded",
        "i/o timeout",
        "context deadline exceeded$REQUEST_TIMEOUT_SUFFIX",
        "net/http: request canceled while waiting for connection$REQUEST_TIMEOUT_SUFFIX",
        "net/http: request canceled$REQUEST_TIMEOUT_SUFFIX",
        "i/o timeout$REQUEST_TIMEOUT_SUFFIX",
    )
    private val bodyFramingErrors = setOf(
        "malformed chunked encoding",
        "chunked encoding contains too much non-data",
        "header line too long",
        "chunked line ends with bare LF",
        "invalid CR in chunked line",
        "empty hex number for chunk length",
        "invalid byte in chunk length",
        "http chunk length too large",
    )
    private val bodyTimeoutErrors = setOf(
        "net/http: request canceled", "context deadline exceeded", "context canceled", "i/o timeout", "unexpected EOF",
    ).mapTo(mutableSetOf()) { it + BODY_TIMEOUT_SUFFIX }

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
