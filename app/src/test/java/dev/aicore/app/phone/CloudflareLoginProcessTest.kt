package dev.aicore.app.phone

import dev.aicore.app.phone.CloudflareLoginProcess.TerminalCategory
import dev.aicore.app.phone.CloudflareLoginProcess.TerminalError
import dev.aicore.app.phone.CloudflareLoginProcess.TransferCause
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Synthetic capability/certificate fixtures and fake Process only. No login, browser or network. */
class CloudflareLoginProcessTest {
    private fun url(seed: Int = 1): String {
        val key = Base64.getUrlEncoder().encodeToString(ByteArray(32) { seed.toByte() })
        return "https://dash.cloudflare.com/argotunnel?aud=&callback=https%3A%2F%2Flogin.cloudflareaccess.org%2F" +
            key.replace("=", "%3D")
    }

    private class FakeProcess(stdout: ByteArray = byteArrayOf(), private val input: InputStream = ByteArrayInputStream(stdout)) : Process() {
        private val ended = CountDownLatch(1)
        @Volatile private var code = 0
        @Volatile var alive = true
        @Volatile var allowKill = true
        @Volatile var kills = 0
        var streamFailure: Throwable? = null
        private val error = ByteArrayInputStream(byteArrayOf())
        private val output = ByteArrayOutputStream()
        fun finish(value: Int) { code = value; alive = false; ended.countDown() }
        override fun getInputStream(): InputStream {
            streamFailure?.let { throw it }
            return input
        }
        override fun getErrorStream() = error
        override fun getOutputStream() = output
        override fun isAlive() = alive
        override fun waitFor(): Int { ended.await(); return code }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = ended.await(timeout, unit)
        override fun exitValue(): Int { check(!alive); return code }
        override fun destroy() { kills++; if (allowKill) finish(137) }
        override fun destroyForcibly(): Process { destroy(); return this }
    }

    private class Fixture : AutoCloseable {
        val home = Files.createTempDirectory("cloudflare-login-test-").toFile()
        val events = CopyOnWriteArrayList<CloudflareLoginProcess.Event>()
        val browser = CountDownLatch(1)
        val exited = CountDownLatch(1)
        val failed = CountDownLatch(1)
        val children = mutableListOf<CloudflareLoginProcess.Child>()
        fun event(ticket: Long, event: CloudflareLoginProcess.Event) {
            events.add(event)
            when (event) {
                is CloudflareLoginProcess.Event.OpenBrowser -> browser.countDown()
                is CloudflareLoginProcess.Event.Exited -> exited.countDown()
                is CloudflareLoginProcess.Event.Failed -> failed.countDown()
            }
        }
        fun launch(process: FakeProcess, timeoutMillis: Long = 10000): CloudflareLoginProcess.Child =
            CloudflareLoginProcess.launchOwned(home, 19, ::event, { process }, timeoutMillis = timeoutMillis)
                .also { children.add(it) }
        fun certificate(bytes: ByteArray): File {
            val parent = File(home, ".cloudflared").also { check(it.mkdir()) }
            return File(parent, "cert.pem").also { it.writeBytes(bytes) }
        }
        override fun close() {
            children.forEach { child -> child.cancel(); check(child.reap(2000)); check(child.cleanup()) }
            home.deleteRecursively()
        }
    }

    private fun await(latch: CountDownLatch) = assertTrue("bounded callback deadline", latch.await(2, TimeUnit.SECONDS))

    @Test fun acceptsOnlyExactPinnedDefaultLoginUrl() {
        val valid = url()
        assertEquals(valid, CloudflareLoginProcess.canonicalLoginUrl(valid))
        for (invalid in listOf(valid + "#fragment", valid + "&aud=", valid + "&extra=x",
            valid.replace("aud=&", "aud=value&"), valid.replace("%3D", "="),
            valid.replace("https://dash.", "http://dash."), valid.replace("/argotunnel?", "/argotunnel/?"),
            valid.replace("dash.cloudflare.com", "dash.cloudflare.com.invalid"),
            valid.replace("login.cloudflareaccess.org", "attacker.invalid"),
            valid.replace("%3A", "%3a"))) {
            assertNull(CloudflareLoginProcess.canonicalLoginUrl(invalid))
        }
        // A decoder can accept non-zero unused padding bits; the encoder round-trip must not.
        val zeroKeyUrl = url(0)
        assertNull(CloudflareLoginProcess.canonicalLoginUrl(zeroKeyUrl.replace("A%3D", "B%3D")))
    }

    @Test fun fullLineParserIsChunkSafeAndRejectsConflictingUrls() {
        val parser = CloudflareLoginProcess.LoginOutput()
        ("diagnostic\n\n" + url() + "\n").toByteArray().forEach { parser.accept(byteArrayOf(it)) }
        assertEquals(url(), parser.url)
        assertNull(parser.failure)
        parser.accept((url(2) + "\n").toByteArray())
        assertEquals(CloudflareLoginProcess.Failure.CONFLICTING_URL, parser.failure)
    }

    @Test fun partialOrEmbeddedUrlCannotOpenBrowserAndBudgetsFailClosed() {
        val parser = CloudflareLoginProcess.LoginOutput()
        parser.accept(("prefix " + url() + "\n" + url()).toByteArray())
        parser.finish()
        assertNull(parser.url)
        val longLine = CloudflareLoginProcess.LoginOutput()
        longLine.accept(ByteArray(CloudflareLoginProcess.MAX_LINE_BYTES + 1) { 65 })
        assertEquals(CloudflareLoginProcess.Failure.LINE_TOO_LONG, longLine.failure)
        val stream = CloudflareLoginProcess.LoginOutput()
        stream.accept(ByteArray(CloudflareLoginProcess.MAX_OUTPUT_BYTES + 1) { 10 })
        assertEquals(CloudflareLoginProcess.Failure.OUTPUT_LIMIT, stream.failure)
    }

    @Test fun terminalClassifierUsesOnlyPinnedMarkersAndTransferErrorContext() {
        val exhaustion = "Failed to fetch resource"
        val forgedRecord = log("failed to encode origin certificate")
        val rawServerError = "error on request 503: ${requestError("net/http: TLS handshake timeout")}\n" +
            "$forgedRecord\nerror writing cert to /private-canary: fake\n"
        val cases = listOf(
            log(TRANSFER_MESSAGE, "TLS canary ${url()}") to transferFailure(TransferCause.UNWRAPPED_OTHER),
            log(TRANSFER_MESSAGE, exhaustion) to TerminalError(TerminalCategory.TRANSFER_EXHAUSTED),
            (log(TRANSFER_MESSAGE, rawServerError) + rawServerError) to TerminalError(TerminalCategory.TRANSFER_SERVER_ERROR, 503),
            log(TRANSFER_MESSAGE, "error on request 499: body canary") to transferFailure(TransferCause.UNWRAPPED_OTHER),
            log(TRANSFER_MESSAGE, "prefix error on request 503: body canary") to transferFailure(TransferCause.UNWRAPPED_OTHER),
            log("failed to decode origin certificate", exhaustion) to TerminalError(TerminalCategory.CERTIFICATE_DECODE_FAILED),
            forgedRecord to TerminalError(TerminalCategory.CERTIFICATE_ENCODE_FAILED),
            "error writing cert to /private-canary: permission denied\n" to TerminalError(TerminalCategory.CERTIFICATE_WRITE_FAILED),
            rawServerError to TerminalError(TerminalCategory.UNCLASSIFIED),
        )
        for ((lines, expected) in cases) assertEquals(expected, terminal(lines))
        assertEquals("stage=named-login-child-exit exit_code=1 category=transfer_server_error http_status=503",
            TunnelIncidentLog.NamedLogin.ChildExit(1, terminal(log(TRANSFER_MESSAGE, rawServerError))).message())
    }

    @Test fun transferCauseClassifiesPinnedRequestAndBodyFamilies() {
        val verify = "tls: failed to verify certificate: "
        val requestTimeout = " (Client.Timeout exceeded while awaiting headers)"
        val bodyTimeout = " (Client.Timeout or context cancellation while reading body)"
        val tcpPeer = "192.0.2.1:443"
        val tcpPair = "[2001:db8::2]:12345->[2001:db8::3]:443"
        val http1 = "net/http: HTTP/1.x transport connection broken: "
        val readServer = "net/http: Transport failed to read from server: "
        val requests = listOf(
            "net/http: TLS handshake timeout" to TransferCause.TLS_HANDSHAKE_TIMEOUT,
            "net/http: TLS handshake timeout$requestTimeout" to TransferCause.TLS_HANDSHAKE_TIMEOUT,
            "${verify}x509: failed to load system roots and no roots provided; /private-root-canary" to
                TransferCause.TLS_VERIFY_ROOTS_UNAVAILABLE,
            "${verify}x509: certificate signed by unknown authority (possibly because of \"private-hint-canary\" " +
                "while trying to verify candidate authority certificate \"private-ca-canary\")" to
                TransferCause.TLS_VERIFY_UNKNOWN_AUTHORITY,
            "${verify}x509: certificate has expired or is not yet valid: private-time-canary" to
                TransferCause.TLS_VERIFY_VALIDITY,
            "${verify}x509: certificate is valid for private-san.invalid, *.private-san.invalid, not $TRANSFER_HOST" to
                TransferCause.TLS_VERIFY_HOSTNAME,
            "${verify}x509: certificate is valid for 100 names, but none matched $TRANSFER_HOST" to
                TransferCause.TLS_VERIFY_HOSTNAME,
            "${verify}x509: certificate is not valid for any names, but wanted to match $TRANSFER_HOST" to
                TransferCause.TLS_VERIFY_HOSTNAME,
            "${verify}x509: certificate relies on legacy Common Name field, use SANs instead" to
                TransferCause.TLS_VERIFY_HOSTNAME,
            "${verify}x509: certificate is valid for private-san.invalid, not other.invalid" to
                TransferCause.TLS_VERIFY_OTHER,
            "tls: first record does not look like a TLS handshake" to TransferCause.TLS_OTHER,
            "remote error: tls: handshake failure" to TransferCause.TLS_OTHER,
            "lookup $TRANSFER_HOST: no such host" to TransferCause.DNS_LOOKUP,
            "dial tcp: lookup $TRANSFER_HOST on [2001:db8::1]:53: server misbehaving" to TransferCause.DNS_LOOKUP,
            "dial tcp $tcpPeer: connect: connection refused" to TransferCause.SOCKET_CONNECTION_REFUSED,
            "read tcp6 $tcpPair: read: connection reset by peer" to TransferCause.SOCKET_CONNECTION_RESET,
            "dial tcp4 $tcpPeer: connect: network is unreachable" to TransferCause.SOCKET_NETWORK_UNREACHABLE,
            "dial tcp $tcpPeer: connect: no route to host" to TransferCause.SOCKET_NETWORK_UNREACHABLE,
            "dial tcp $tcpPeer: connect: permission denied" to TransferCause.SOCKET_PERMISSION_DENIED,
            "dial tcp $tcpPeer: connect: operation not permitted" to TransferCause.SOCKET_PERMISSION_DENIED,
            "write tcp6 $tcpPair: write: broken pipe" to TransferCause.SOCKET_BROKEN_PIPE,
            "dial tcp $tcpPeer: connect: connection timed out" to TransferCause.SOCKET_TIMEOUT,
            "read tcp6 $tcpPair: i/o timeout" to TransferCause.SOCKET_TIMEOUT,
            "dial tcp $tcpPeer: connect: address already in use" to TransferCause.SOCKET_OTHER,
            "dial tcp $tcpPeer: dial: connection refused" to TransferCause.SOCKET_OTHER,
            "context deadline exceeded" to TransferCause.REQUEST_TIMEOUT,
            "net/http: request canceled while waiting for connection$requestTimeout" to TransferCause.REQUEST_TIMEOUT,
            "stopped after 10 redirects" to TransferCause.REDIRECT_LIMIT,
            "EOF" to TransferCause.REQUEST_EOF,
            "unexpected EOF" to TransferCause.REQUEST_EOF,
            "${http1}EOF" to TransferCause.REQUEST_EOF,
            "${readServer}unexpected EOF" to TransferCause.REQUEST_EOF,
            "${http1}malformed HTTP response \"net/http: TLS handshake timeout\"" to TransferCause.HTTP_PROTOCOL,
            "${readServer}malformed MIME header line: \"dial tcp $tcpPeer: connect: connection refused\"" to
                TransferCause.HTTP_PROTOCOL,
            "malformed HTTP status code \"private-http-canary\"" to TransferCause.HTTP_PROTOCOL,
            "malformed HTTP version \"private-http-canary\"" to TransferCause.HTTP_PROTOCOL,
            "malformed MIME header initial line: \"private-http-canary\"" to TransferCause.HTTP_PROTOCOL,
            "malformed MIME header: missing colon: \"private-http-canary\"" to TransferCause.HTTP_PROTOCOL,
            "http: server gave HTTP response to HTTPS client" to TransferCause.HTTP_PROTOCOL,
            "stream error: stream ID 1; INTERNAL_ERROR; net/http: TLS handshake timeout" to TransferCause.HTTP_PROTOCOL,
            "http2: connection error: PROTOCOL_ERROR: lookup $TRANSFER_HOST: no such host" to TransferCause.HTTP_PROTOCOL,
            "connection error: unknown error code 0xf" to TransferCause.HTTP_PROTOCOL,
        )
        for ((detail, expected) in requests) assertTransferCause(expected, requestError(detail))

        val bodyErrors = listOf(
            "malformed chunked encoding", "chunked encoding contains too much non-data", "header line too long",
            "chunked line ends with bare LF", "invalid CR in chunked line", "empty hex number for chunk length",
            "invalid byte in chunk length", "http chunk length too large",
        )
        for (error in bodyErrors) assertTransferCause(TransferCause.BODY_FRAMING, error)
        for (base in listOf("net/http: request canceled", "context deadline exceeded", "context canceled",
            "i/o timeout", "unexpected EOF")) {
            assertTransferCause(TransferCause.BODY_TIMEOUT, base + bodyTimeout)
        }
        assertTransferCause(TransferCause.UNEXPECTED_EOF, "unexpected EOF")
    }

    @Test fun transferCauseKeepsUnownedAndOpaqueDataOutOfDiagnostics() {
        val detail = "net/http: TLS handshake timeout"
        val target = transferTarget()
        val requests = listOf(
            requestError(detail, target.replace(TRANSFER_HOST, "other.invalid")),
            requestError(detail, transferTarget(2)),
            requestError(detail, target.replace("$TRANSFER_HOST/", "$TRANSFER_HOST/redirect/")),
            requestError(detail, target.replace("$TRANSFER_HOST/", "$TRANSFER_HOST:443/")),
            requestError(detail, target.removeSuffix("=")),
            requestError(detail, target.removeSuffix("=") + "%3D"),
            requestError(detail, "$target?private-query-canary"),
            requestError(detail, "$target#private-fragment-canary"),
            requestError(detail, target.replace("/", "\\/")),
            "Get '$target': $detail",
            requestError("lookup other.invalid: $detail"),
            requestError("dial tcp: lookup $TRANSFER_HOST on resolver.invalid:53: $detail"),
            requestError("dial tcp 192.0.2.999:443: connect: connection refused"),
            requestError("dial tcp [2001:db8:::1]:443: connect: connection refused"),
            requestError("dial tcp 192.0.2.1:65536: connect: connection refused"),
            requestError("dial tcp peer.invalid:443: connect: connection refused"),
            requestError("net/http: HTTP/1.x transport connection broken: $detail"),
            requestError("net/http: Transport failed to read from server: " +
                "net/http: HTTP/1.x transport connection broken: EOF"),
            requestError("private-request-canary (Client.Timeout exceeded while awaiting headers)"),
        )
        for (error in requests) assertTransferCause(TransferCause.REQUEST_OTHER, error)
        for (error in listOf("EOF", "private-body-canary (Client.Timeout or context cancellation while reading body)",
            "unexpected EOF (Client.Timeout or context cancellation while reading body) private-body-canary",
            "prefix malformed chunked encoding", "net/http: TLS handshake timeout",
            "Failed to fetch resource private-body-canary")) {
            assertTransferCause(TransferCause.UNWRAPPED_OTHER, error)
        }

        val recognized = log(TRANSFER_MESSAGE, requestError(detail))
        val differentCause = log(TRANSFER_MESSAGE, requestError("EOF"))
        val ambiguous = TerminalError(TerminalCategory.UNCLASSIFIED)
        val missingError = JSONObject(recognized).apply { remove("error") }.toString() + "\n"
        assertEquals(transferFailure(null), terminal(missingError))
        assertEquals(ambiguous, terminal(recognized + differentCause))
        assertEquals(ambiguous, terminal(recognized.trimEnd()))
        assertEquals(ambiguous, terminal(recognized.replace("\"error\":", "\"error\":\"duplicate\",\"error\":")))
        assertEquals(ambiguous, terminal(recognized.replace(TRANSFER_MESSAGE.substringBefore('.'), "Unrelated message")))
        assertEquals(ambiguous, terminal(recognized.replace("\"level\":\"error\"", "\"level\":\"info\"")))
        assertEquals(ambiguous, terminal("", beforeUrl = recognized))
        assertEquals(ambiguous, terminal("plain error $detail\n$recognized"))
    }

    @Test fun terminalClassifierIsUnclassifiedOnConflictingMalformedOrIncompleteOutput() {
        val decoded = log("failed to decode origin certificate")
        val encoded = log("failed to encode origin certificate")
        assertEquals(TerminalError(TerminalCategory.CERTIFICATE_DECODE_FAILED), terminal(decoded + decoded))
        val invalid = listOf(
            decoded + encoded,
            decoded + "error writing cert to /private-canary: synthetic conflict\n",
            decoded.trimEnd(),
            decoded + "incomplete",
            decoded + "{\"level\":\"error\",\"message\":\n",
            decoded + "{\"level\":\"error\",\"message\":\"unknown\",\"message\":\"failed to decode origin certificate\"}\n",
            decoded + "A".repeat(CloudflareLoginProcess.MAX_LINE_BYTES + 1) + "\n",
        )
        for (lines in invalid) assertEquals(TerminalError(TerminalCategory.UNCLASSIFIED), terminal(lines))
    }

    @Test fun naturalExitDeadlineUsesEofTimeEvenWhenReapStartsLate() {
        for ((readEndMillis, throwOnRead) in listOf(1999L to false, 2001L to false, 2001L to true)) Fixture().use { f ->
            val clock = AtomicLong(0)
            val waitingForEof = CountDownLatch(1)
            val releaseEof = CountDownLatch(1)
            val first = ByteArrayInputStream((url() + "\n" + log("failed to decode origin certificate")).toByteArray())
            val input = object : InputStream() {
                override fun read(): Int = error("buffered read required")
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    val count = first.read(bytes, offset, length)
                    if (count >= 0) return count
                    waitingForEof.countDown()
                    check(releaseEof.await(5, TimeUnit.SECONDS))
                    if (throwOnRead) throw IOException("late synthetic read failure")
                    return -1
                }
            }
            val process = FakeProcess(input = input)
            val monitors = mutableListOf<Thread>()
            val child = CloudflareLoginProcess.launchOwned(f.home, 19, f::event, { process },
                createMonitor = { work, name -> Thread(work, name).apply { isDaemon = true; monitors.add(this) } },
                drainClock = clock::get).also { f.children.add(it) }
            try {
                await(f.browser); await(waitingForEof)
                process.finish(1); await(f.exited)
                clock.set(TimeUnit.MILLISECONDS.toNanos(readEndMillis))
                releaseEof.countDown()
                monitors.forEach { it.join(2000); assertFalse(it.isAlive) }
                clock.set(TimeUnit.SECONDS.toNanos(3))
                assertTrue(child.reap(2000, drainNonzeroExit = true))
                val expected = if (readEndMillis < 2000) TerminalCategory.CERTIFICATE_DECODE_FAILED else TerminalCategory.UNCLASSIFIED
                assertEquals(TerminalError(expected), child.reapedTerminalError())
                assertFalse(f.events.any { it is CloudflareLoginProcess.Event.Failed })
            } finally { releaseEof.countDown() }
        }
    }

    private fun transferTarget(seed: Int = 1): String =
        "https://$TRANSFER_HOST/" + url(seed).substringAfterLast("%2F").removeSuffix("%3D") + "="

    private fun requestError(detail: String, target: String = transferTarget()) = "Get \"$target\": $detail"

    private fun transferFailure(cause: TransferCause?) = TerminalError(TerminalCategory.TRANSFER_FAILED, transferCause = cause)

    private fun assertTransferCause(cause: TransferCause, error: String) {
        val result = terminal(log(TRANSFER_MESSAGE, error))
        assertEquals(transferFailure(cause), result)
        assertEquals("stage=named-login-child-exit exit_code=1 category=transfer_failed transfer_cause=${cause.name.lowercase()}",
            TunnelIncidentLog.NamedLogin.ChildExit(1, result).message())
    }

    private fun terminal(lines: String, beforeUrl: String = ""): TerminalError {
        val parser = CloudflareLoginProcess.LoginOutput()
        val output = beforeUrl + url() + "\n\nLeave cloudflared running to download the cert automatically.\n" + lines
        output.toByteArray().asList().chunked(13).forEach { parser.accept(it.toByteArray()) }
        parser.finish()
        return parser.terminalError()
    }

    private fun log(message: String, error: String = "synthetic canary"): String =
        JSONObject().put("level", "error").put("error", error).put("time", "2000-01-01T00:00:00Z")
            .put("message", message).toString() + "\n"

    private companion object {
        const val TRANSFER_HOST = "login.cloudflareaccess.org"
        const val TRANSFER_MESSAGE = "Failed to write the certificate.\n\n" +
            "Your browser will download the certificate instead. You will have to manually\ncopy it to the following path:\n\n" +
            "/synthetic-private-path-canary\n"
    }

    @Test fun successfulReapPreservesCertificateUntilExplicitCleanup() = Fixture().use { f ->
        val expected = "synthetic certificate only".toByteArray()
        f.certificate(expected)
        val process = FakeProcess((url() + "\n").toByteArray())
        val child = f.launch(process)
        await(f.browser)
        assertThrows(IllegalStateException::class.java) { child.readCertificate() }
        assertFalse(child.cleanup())
        process.finish(0)
        await(f.exited)
        assertTrue(child.reap(2000))
        assertEquals(0, process.kills) // Reap is not cancel.
        assertTrue(f.home.exists())
        val bytes = child.readCertificate()
        try { assertArrayEquals(expected, bytes) } finally { bytes.fill(0) }
        assertThrows(IllegalStateException::class.java) { child.readCertificate() }
        assertTrue(child.cleanup())
        assertFalse(f.home.exists())
        assertTrue(child.cleanup())
        assertThrows(IllegalStateException::class.java) { child.readCertificate() }
        assertSame(child, f.events.filterIsInstance<CloudflareLoginProcess.Event.OpenBrowser>().single().child)
        assertFalse(f.events.first().toString().contains("dash.cloudflare.com"))
    }

    @Test fun nonzeroExitAndLateCancelNeverYieldReadableCertificate() {
        for (lateCancel in listOf(false, true)) Fixture().use { f ->
            f.certificate("synthetic certificate only".toByteArray())
            val process = FakeProcess((url() + "\n").toByteArray())
            val child = f.launch(process)
            await(f.browser)
            process.finish(if (lateCancel) 0 else 1)
            await(f.exited)
            assertTrue(child.reap(2000))
            if (lateCancel) child.cancel()
            val error = assertThrows(IllegalStateException::class.java) { child.readCertificate() }
            assertEquals("Cloudflare login certificate unavailable", error.message)
            assertNull(error.cause)
            assertTrue(child.cleanup())
        }
    }

    @Test fun missingUrlOversizeAndSymlinkCertificateAreRejectedWithoutFollowing() {
        for (variant in listOf("missing-url", "oversize", "symlink")) Fixture().use { f ->
            val outside = Files.createTempFile("cloudflare-outside-fixture-", ".pem").toFile()
            try {
                outside.writeText("outside synthetic fixture")
                val cert = f.certificate(ByteArray(if (variant == "oversize") 32769 else 10) { 65 })
                if (variant == "symlink") { check(cert.delete()); Files.createSymbolicLink(cert.toPath(), outside.toPath()) }
                val process = FakeProcess(if (variant == "missing-url") byteArrayOf() else (url() + "\n").toByteArray())
                val child = f.launch(process)
                if (variant != "missing-url") await(f.browser)
                process.finish(0)
                await(f.exited)
                assertTrue(child.reap(2000))
                assertThrows(IllegalStateException::class.java) { child.readCertificate() }
                assertTrue(child.cleanup())
                assertEquals("outside synthetic fixture", outside.readText())
            } finally { outside.delete() }
        }
    }

    @Test fun cancelRevokesBrowserBeforeDelayedReaderRuns() = Fixture().use { f ->
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val process = FakeProcess((url() + "\n").toByteArray())
        val child = CloudflareLoginProcess.launchOwned(f.home, 19, f::event, { process }, createMonitor = { task, name ->
            Thread({ if (name.endsWith("output")) { entered.countDown(); release.await() }; task.run() }, name)
                .apply { isDaemon = true }
        }).also { f.children.add(it) }
        try {
            await(entered)
            child.cancel()
            assertFalse(child.reap(0))
            release.countDown()
            assertTrue(child.reap(2000))
            assertTrue(f.events.none { it is CloudflareLoginProcess.Event.OpenBrowser })
            assertTrue(child.cleanup())
        } finally { release.countDown() }
    }

    @Test fun timeoutIsTypedAndRetainsHandleUntilReapAndCleanup() = Fixture().use { f ->
        val process = FakeProcess()
        val child = f.launch(process, timeoutMillis = 1)
        await(f.failed)
        assertEquals(CloudflareLoginProcess.Failure.TIMEOUT,
            f.events.filterIsInstance<CloudflareLoginProcess.Event.Failed>().single().reason)
        assertTrue(child.reap(2000))
        assertTrue(process.kills > 0)
        assertThrows(IllegalStateException::class.java) { child.readCertificate() }
        assertTrue(child.cleanup())
    }

    @Test fun monitorConstructionErrorCannotSpawn() {
        for (failAt in 1..2) Fixture().use { f ->
            val fault = OutOfMemoryError("synthetic monitor construction failure")
            var creates = 0
            var spawns = 0
            assertThrows(IllegalStateException::class.java) {
                CloudflareLoginProcess.launchOwned(f.home, 19, f::event,
                    { spawns++; FakeProcess() }, createMonitor = { task, name ->
                        if (++creates == failAt) throw fault
                        Thread(task, name)
                    })
            }
            assertEquals(0, spawns)
            assertFalse(f.home.exists())
        }
    }

    @Test fun startupErrorsAlwaysReturnOwnedHandleIncludingCallbackError() {
        for (variant in listOf("first-start", "second-start", "stream", "callback")) Fixture().use { f ->
            val fault = OutOfMemoryError("synthetic startup failure")
            val process = FakeProcess().apply {
                if (variant == "stream") streamFailure = fault
                if (variant == "first-start") allowKill = false
            }
            var starts = 0
            val child = CloudflareLoginProcess.launchOwned(f.home, 19, { ticket, event ->
                f.event(ticket, event)
                if (variant == "callback") throw fault
            }, { process }, startMonitor = { thread ->
                starts++
                if (variant != "second-start" || starts == 2) throw fault
                thread.start()
            }).also { f.children.add(it) }
            try {
                await(f.failed)
                assertSame(child, f.events.filterIsInstance<CloudflareLoginProcess.Event.Failed>().single().child)
                if (variant == "first-start") {
                    assertFalse(child.reap(0))
                    assertFalse(child.cleanup())
                    assertTrue(f.home.exists())
                    process.allowKill = true
                    child.cancel()
                }
                assertTrue(child.reap(2000))
                assertTrue(child.cleanup())
            } finally { process.allowKill = true; child.cancel() }
        }
    }

    @Test fun packagedBinaryMustMatchExactPinAndCannotBeASymlink() {
        val file = Files.createTempFile("cloudflare-binary-fixture-", ".bin")
        val link = file.resolveSibling(file.fileName.toString() + ".link")
        try {
            Files.write(file, byteArrayOf(1, 2, 3))
            assertFalse(CloudflareLoginProcess.pinnedBinary(file))
            Files.createSymbolicLink(link, file)
            assertFalse(CloudflareLoginProcess.pinnedBinary(link))
            assertEquals("be226f356c308a3e66511650185cdc4008e92a81227d7c787a31cec062f29a02", CloudflareLoginProcess.BINARY_SHA256)
        } finally { Files.deleteIfExists(link); Files.deleteIfExists(file) }
    }
}
