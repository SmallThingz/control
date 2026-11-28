package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Synthetic capability/certificate fixtures and fake Process only. No login, browser or network. */
class CloudflareLoginProcessTest {
    private fun url(seed: Int = 1): String {
        val key = Base64.getUrlEncoder().encodeToString(ByteArray(32) { seed.toByte() })
        return "https://dash.cloudflare.com/argotunnel?aud=&callback=https%3A%2F%2Flogin.cloudflareaccess.org%2F" +
            key.replace("=", "%3D")
    }

    private class FakeProcess(stdout: ByteArray = byteArrayOf()) : Process() {
        private val ended = CountDownLatch(1)
        @Volatile private var code = 0
        @Volatile var alive = true
        @Volatile var allowKill = true
        @Volatile var kills = 0
        var streamFailure: Throwable? = null
        private val input = ByteArrayInputStream(stdout)
        private val error = ByteArrayInputStream(byteArrayOf())
        private val output = ByteArrayOutputStream()
        fun finish(value: Int) { code = value; alive = false; ended.countDown() }
        override fun getInputStream(): ByteArrayInputStream {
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
