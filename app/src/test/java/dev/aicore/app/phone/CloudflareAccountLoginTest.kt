package dev.aicore.app.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Actual facade/scheduler and actual Child receipts. Only the OS Process and main
 * delivery queue are controlled; no browser, account, network or alternate lifecycle model.
 */
class CloudflareAccountLoginTest {
    private class FakeProcess(private val input: InputStream) : Process() {
        private val ended = CountDownLatch(1)
        val deadObserved = CountDownLatch(1)
        @Volatile var alive = true
        @Volatile var allowKill = true
        @Volatile var kills = 0
            private set
        @Volatile private var code = 0
        fun finish(value: Int) { code = value; alive = false; ended.countDown() }
        override fun getInputStream() = input
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun isAlive(): Boolean = alive.also { if (!it) deadObserved.countDown() }
        override fun waitFor(): Int { ended.await(); return code }
        override fun waitFor(timeout: Long, unit: TimeUnit) = ended.await(timeout, unit)
        override fun exitValue(): Int { check(!alive); return code }
        override fun destroy() { kills++; if (allowKill) finish(137) }
        override fun destroyForcibly(): Process { destroy(); return this }
    }

    private class GatedLoginOutput(private val failTail: Boolean = false) : InputStream() {
        private val first = ByteArrayInputStream((url() + "\n").toByteArray())
        private val tail = ByteArrayInputStream(("{\"level\":\"error\",\"message\":\"failed to decode origin certificate\"}\n").toByteArray())
        val readingTail = CountDownLatch(1)
        val releaseTail = CountDownLatch(1)
        val closed = CountDownLatch(1)

        override fun read(): Int = error("buffered read required")
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            val count = first.read(bytes, offset, length)
            if (count >= 0) return count
            readingTail.countDown()
            check(releaseTail.await(8, TimeUnit.SECONDS))
            if (failTail) throw IOException("synthetic terminal reader failure")
            // Model a read already in flight that can return buffered bytes after close.
            return tail.read(bytes, offset, length)
        }

        override fun close() = closed.countDown()
    }

    private class Fixture(input: InputStream = ByteArrayInputStream((url() + "\n").toByteArray())) : AutoCloseable {
        val home = Files.createTempDirectory("cloudflare-login-facade-").toFile()
        val process = FakeProcess(input)
        val posted = LinkedBlockingQueue<() -> Unit>()
        val events = CopyOnWriteArrayList<CloudflareAccountLogin.Event>()
        val diagnostics = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val failedEntered = CountDownLatch(1)
        val browserObserved = CountDownLatch(1)
        val exitedObserved = CountDownLatch(1)
        val launched = CountDownLatch(1)
        var callback: (CloudflareAccountLogin.Event) -> Unit = {}
        @Volatile var child: CloudflareLoginProcess.Child? = null
        val login = CloudflareAccountLogin.controlled(launch = { ticket, event ->
            CloudflareLoginProcess.launchOwned(home, ticket, { value, notification ->
                when (notification) {
                    is CloudflareLoginProcess.Event.Failed -> failedEntered.countDown()
                    is CloudflareLoginProcess.Event.OpenBrowser -> browserObserved.countDown()
                    is CloudflareLoginProcess.Event.Exited -> exitedObserved.countDown()
                }
                event(value, notification)
            }, { process }).also { child = it; launched.countDown() }
        }, post = { posted.add(it) }, record = { diagnostics.add(it.message() to process.isAlive) })
        lateinit var attempt: CloudflareAccountLogin.Attempt
        fun begin() {
            attempt = login.begin(17) { ticket, event ->
                assertEquals(17L, ticket)
                events += event
                callback(event)
            }
        }
        fun certificate() {
            val parent = home.resolve(".cloudflared"); check(parent.mkdir())
            parent.resolve("cert.pem").writeBytes(CloudflareCertificateSessionTest.pem())
        }
        fun deliver(): Boolean {
            val task = posted.poll(5, TimeUnit.SECONDS) ?: return false
            task(); return true
        }
        fun until(predicate: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (!predicate() && System.nanoTime() < deadline) deliver()
            assertTrue("bounded facade completion", predicate())
        }
        override fun close() {
            val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
            val cleanup = Thread({
                try {
                    process.allowKill = true
                    process.finish(137)
                    if (::attempt.isInitialized) {
                        attempt.cancel()
                        until {
                            events.any { event -> event.attempt === attempt &&
                                (event is CloudflareAccountLogin.Event.Ready || event is CloudflareAccountLogin.Event.Failed) }
                        }
                    }
                    if (launched.count != 0L) Files.deleteIfExists(home.toPath()) // Empty, never child-owned.
                    assertFalse(home.exists())
                    while (true) (posted.poll() ?: break).invoke()
                } catch (error: Throwable) { failure.set(error) }
            }, "controlled-facade-cleanup").apply { isDaemon = true; start() }
            // A negative old-body run can leave Attempt.lock permanently held. Never
            // reacquire it on the JUnit thread or hide await(returned)'s original failure.
            // The external runner timeout still owns termination of deadlocked workers.
            cleanup.join(9000)
            assertFalse("cleanup bounded; outer runner must terminate a deadlocked parent", cleanup.isAlive)
            failure.get()?.let { throw it }
        }
    }

    @Test fun successRequiresExitReapParseAndPrivateCleanupThenClaimOnce() = Fixture().use { f ->
        f.begin(); await(f.launched); await(f.browserObserved)
        assertNull(f.attempt.takeSession())
        assertTrue(f.deliver())
        assertTrue(f.events.single() is CloudflareAccountLogin.Event.OpenBrowser)
        // Browser pause is deliberately no lifecycle action; the owned attempt remains live.
        assertTrue(f.process.isAlive)
        f.certificate(); f.process.finish(0)
        f.until { f.events.any { it is CloudflareAccountLogin.Event.Ready } }
        assertFalse(f.home.exists())
        val session = requireNotNull(f.attempt.takeSession())
        assertEquals(CloudflareCertificateSessionTest.ACCOUNT, session.certificateBinding.accountId)
        assertNull(f.attempt.takeSession()); session.close()
    }

    @Test fun cancelBeforeQueuedBrowserDeliverySuppressesItAndNeverReturnsSession() = Fixture().use { f ->
        f.begin(); await(f.launched); await(f.browserObserved)
        f.attempt.cancel()
        f.until { f.events.any { it is CloudflareAccountLogin.Event.Failed } }
        assertTrue(f.events.none { it is CloudflareAccountLogin.Event.OpenBrowser || it is CloudflareAccountLogin.Event.Ready })
        assertEquals(CloudflareAccountLogin.Failure.CANCELLED, (f.events.last() as CloudflareAccountLogin.Event.Failed).reason)
        assertNull(f.attempt.takeSession()); assertFalse(f.home.exists())
    }

    @Test fun firstMonitorFailureIsRecordedBeforeItsCleanupExit() {
        val failRead = CountDownLatch(1)
        val first = ByteArrayInputStream((url() + "\n").toByteArray())
        val input = object : InputStream() {
            override fun read(): Int = error("buffered read required")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val count = first.read(bytes, offset, length)
                if (count >= 0) return count
                check(failRead.await(5, TimeUnit.SECONDS))
                throw IOException("synthetic private data canary")
            }
        }
        Fixture(input).use { f ->
            f.begin(); await(f.launched); await(f.browserObserved)
            assertTrue(f.deliver())
            failRead.countDown()
            f.until { f.events.any { it is CloudflareAccountLogin.Event.Failed } }
            val failed = f.events.filterIsInstance<CloudflareAccountLogin.Event.Failed>().single()
            assertEquals(CloudflareAccountLogin.Failure.PROCESS_FAILED, failed.reason)
            assertEquals(CloudflareLoginProcess.Failure.OUTPUT_READ_FAILED, failed.processFailure)
            assertEquals(listOf(
                "stage=named-login-process-failure failure=output_read_failed" to true,
                "stage=named-login-child-exit exit_code=137" to false,
            ), f.diagnostics)
        }
    }

    @Test fun naturalNonzeroExitDrainsTerminalOutputBeforeClosing() {
        val output = GatedLoginOutput()
        Fixture(output).use { f ->
            try {
                f.begin(); await(f.launched); await(f.browserObserved)
                assertTrue(f.deliver()); await(output.readingTail)
                f.process.finish(1); await(f.process.deadObserved)
                assertEquals(0, f.process.kills)
                assertEquals(1L, output.closed.count)
                output.releaseTail.countDown()
                f.until { f.events.any { it is CloudflareAccountLogin.Event.Failed } }
                val failure = f.events.filterIsInstance<CloudflareAccountLogin.Event.Failed>().single()
                assertEquals(CloudflareAccountLogin.Failure.PROCESS_FAILED, failure.reason)
                assertNull(failure.processFailure)
                assertEquals(listOf(
                    "stage=named-login-child-exit exit_code=1 category=certificate_decode_failed" to false,
                ), f.diagnostics)
                assertNull(f.attempt.takeSession())
                assertFalse(f.home.exists())
            } finally { output.releaseTail.countDown() }
        }
    }

    @Test fun naturalNonzeroDrainCutoffDiscardsLateOutputAndKeepsOwnershipUntilReaped() {
        val output = GatedLoginOutput()
        Fixture(output).use { f ->
            try {
                f.begin(); await(f.launched); await(f.browserObserved)
                assertTrue(f.deliver()); await(output.readingTail)
                f.process.finish(1)
                assertTrue("bounded drain closed the pipe", output.closed.await(4, TimeUnit.SECONDS))
                f.until { f.events.any { it is CloudflareAccountLogin.Event.Cleaning } }
                assertEquals(0, f.process.kills)
                assertTrue(f.home.exists())
                assertTrue(f.diagnostics.isEmpty())
                output.releaseTail.countDown()
                f.until { f.events.any { it is CloudflareAccountLogin.Event.Failed } }
                assertEquals(listOf(
                    "stage=named-login-child-exit exit_code=1 category=unclassified" to false,
                ), f.diagnostics)
                assertNull(f.attempt.takeSession())
                assertFalse(f.home.exists())
            } finally { output.releaseTail.countDown() }
        }
    }

    @Test fun readerFailureAfterNaturalNonzeroExitSuppressesTerminalCategory() {
        val output = GatedLoginOutput(failTail = true)
        Fixture(output).use { f ->
            try {
                f.begin(); await(f.launched); await(f.browserObserved)
                assertTrue(f.deliver()); await(output.readingTail)
                f.process.finish(1); await(f.process.deadObserved)
                output.releaseTail.countDown()
                f.until { f.events.any { it is CloudflareAccountLogin.Event.Failed } }
                assertEquals(listOf(
                    "stage=named-login-process-failure failure=output_read_failed" to false,
                    "stage=named-login-child-exit exit_code=1" to false,
                ), f.diagnostics)
                assertNull(f.attempt.takeSession())
            } finally { output.releaseTail.countDown() }
        }
    }

    @Test fun queuedBrowserAfterExitIsSuppressedAndCancelDiscardsUnclaimedReady() = Fixture().use { f ->
        f.begin(); await(f.launched); await(f.browserObserved)
        f.certificate(); f.process.finish(0); await(f.exitedObserved)
        f.until { f.events.any { it is CloudflareAccountLogin.Event.Ready } }
        assertTrue(f.events.none { it is CloudflareAccountLogin.Event.OpenBrowser })
        f.attempt.cancel(); assertNull(f.attempt.takeSession())
    }

    @Test fun failedReapRetainsHomeAndBlocksReplacementUntilOldChildTerminates() = Fixture().use { f ->
        f.process.allowKill = false
        f.begin(); await(f.launched); await(f.browserObserved); f.attempt.cancel()
        f.until { f.events.any { it is CloudflareAccountLogin.Event.Cleaning } }
        assertTrue(f.home.exists()); assertTrue(f.process.isAlive)
        val rejected = CopyOnWriteArrayList<CloudflareAccountLogin.Event>()
        f.login.begin(18) { _, event -> rejected += event }
        f.until { rejected.isNotEmpty() }
        assertEquals(CloudflareAccountLogin.Failure.BUSY, (rejected.single() as CloudflareAccountLogin.Event.Failed).reason)
        f.process.allowKill = true; f.process.finish(137)
        f.until { f.events.any { it is CloudflareAccountLogin.Event.Failed } }
        assertFalse(f.home.exists()); assertNull(f.attempt.takeSession())
    }

    @Test fun reopenedLoginWaitsForAnotherFacadesChildCleanup() = Fixture().use { first ->
        first.process.allowKill = false
        first.begin(); await(first.launched); await(first.browserObserved)
        first.attempt.cancel()
        first.until { first.events.any { it is CloudflareAccountLogin.Event.Cleaning } }

        Fixture().use { reopened ->
            reopened.begin()
            reopened.until { reopened.events.isNotEmpty() }
            val refusal = reopened.events.single()
            assertTrue("reopened login must report busy", refusal is CloudflareAccountLogin.Event.Failed)
            assertEquals(CloudflareAccountLogin.Failure.BUSY, (refusal as CloudflareAccountLogin.Event.Failed).reason)
            assertNull(reopened.child)
            assertTrue(first.process.isAlive); assertTrue(first.home.exists())

            first.process.finish(137)
            first.until { first.events.any { it is CloudflareAccountLogin.Event.Failed } }
            assertFalse(first.home.exists()); assertNull(first.attempt.takeSession())

            reopened.begin(); await(reopened.launched); await(reopened.browserObserved)
            first.attempt.cancel()
            refusal.attempt.cancel()
            reopened.certificate(); reopened.process.finish(0)
            reopened.until { reopened.events.any { it is CloudflareAccountLogin.Event.Ready } }
            requireNotNull(reopened.attempt.takeSession()).close()
            assertFalse(reopened.home.exists())
        }
    }

    @Test fun mainCancelOrThrowDoesNotInvertTheChildFailedCallbackLock() {
        for (throwFromCallback in listOf(false, true)) {
            val failRead = CountDownLatch(1)
            val first = ByteArrayInputStream((url() + "\n").toByteArray())
            val input = object : InputStream() {
                override fun read(): Int = error("buffered read required")
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    val count = first.read(bytes, offset, length)
                    if (count >= 0) return count
                    check(failRead.await(5, TimeUnit.SECONDS))
                    throw IOException("synthetic reader failure")
                }
            }
            Fixture(input).use { f ->
                f.callback = { event ->
                    if (event is CloudflareAccountLogin.Event.OpenBrowser) {
                        failRead.countDown()
                        // Entered while Child.events is held, immediately before attempt.fail.
                        await(f.failedEntered)
                        if (throwFromCallback) throw IllegalStateException("synthetic UI callback failure")
                        f.attempt.cancel()
                    }
                }
                f.begin(); await(f.launched); await(f.browserObserved)
                val delivery = requireNotNull(f.posted.poll(2, TimeUnit.SECONDS))
                val returned = CountDownLatch(1)
                val main = Thread({ try { delivery() } finally { returned.countDown() } }, "controlled-main-delivery")
                    .apply { isDaemon = true; start() }
                await(returned) // Old callback-under-Attempt.lock deadlocks at this exact ordering.
                main.join(1000); assertFalse(main.isAlive)
                f.until { f.events.any { it is CloudflareAccountLogin.Event.Failed } }
                assertFalse(f.home.exists()); assertNull(f.attempt.takeSession())
            }
        }
    }

    companion object {
        private fun await(latch: CountDownLatch) = assertTrue("bounded latch completion", latch.await(3, TimeUnit.SECONDS))
        private fun url(): String {
            val key = Base64.getUrlEncoder().encodeToString(ByteArray(32) { 7 })
            return "https://dash.cloudflare.com/argotunnel?aud=&callback=https%3A%2F%2Flogin.cloudflareaccess.org%2F" + key.replace("=", "%3D")
        }
    }
}
