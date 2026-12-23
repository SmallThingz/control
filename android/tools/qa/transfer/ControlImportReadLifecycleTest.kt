package dev.aicore.app.phone

import android.app.Application
import android.os.CancellationSignal
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.channels.Pipe
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.RunWith
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** HOST_READ_OWNERSHIP only: actual production helper and host NIO pipe, not an
 * Activity, DocumentsProvider or Android descriptor-close/unblock qualification.
 * Parent selects the exact unchanged9155 readControlImportFile implementation and
 * has no read ownership/cancellation, as in9155. Candidate adds ControlImportRead.
 * Bind the actual class/source origins in the retained harness before execution.
 * Reuse existing native runtime assets; one selected method per isolated JVM.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ControlImportReadLifecycleTest {
    @Test fun heldPipeCancellationAllowsNextReadBeforeProducerRelease() {
        bindingEvidence()
        val arm = requireNotNull(System.getProperty("control.importRead.arm"))
        require(arm == "parent" || arm == "candidate")
        val transfer = newIdleSerialWorker()
        val cancellation = newIdleSerialWorker()
        val closing = newIdleSerialWorker()
        val signal = CancellationSignal()
        val owner = if (arm == "candidate") ControlImportRead(signal::cancel, cancellation, closing) else null
        val pipe = Pipe.open()
        val raw = CountingInput(Channels.newInputStream(pipe.source()))
        val reader = AtomicReference<Thread>()
        val entered = CountDownLatch(1)
        try {
            val first = transfer.submit {
                readControlImportFile(
                    open = { owner?.open { raw } ?: raw },
                    discard = { _: Int -> fail("No completed draft before the held read") },
                ) { input ->
                    reader.set(Thread.currentThread())
                    entered.countDown()
                    input.read()
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val firstThread = requireNotNull(reader.get())
            awaitHostPipeRead(firstThread)
            assertFalse(first.isDone)
            val next = transfer.submit<Pair<Int, Thread>> {
                readControlImportFile(
                    open = { ByteArrayInputStream(byteArrayOf(42)) },
                    discard = { _: Int -> fail("B must read normally") },
                ) { it.read() } to Thread.currentThread()
            }
            assertFalse("B is queued behind the actual held read", next.isDone)
            owner?.cancel()
            var nextResult: Pair<Int, Thread>? = null
            try { nextResult = next.get(3, TimeUnit.SECONDS) }
            catch (_: TimeoutException) { /* Preserve the meaningful parent progress failure. */ }
            assertTrue("Producer A is still held, no bytes/EOF supplied", pipe.sink().isOpen)
            println("HOST_READ_OWNERSHIP arm=$arm producerHeld=true bProgress=${nextResult != null} closeCalls=${raw.closes.get()}")
            assertNotNull("HELD_IMPORT_FIFO: B must progress before producer A releases", nextResult)
            assertEquals(42, nextResult!!.first)
            assertSame("B runs on the SAME transfer FIFO worker", firstThread, nextResult.second)
            assertTrue(first.isDone)
            assertEquals("cancel and use-finally share one close", 1, raw.closes.get())
        } finally {
            // Even the deliberate parent failure releases its producer and reaps every worker.
            pipe.sink().close()
            owner?.cancel()
            pipe.source().close()
            stop(transfer, cancellation, closing)
        }
    }

    @Test fun registrationCloseAndCleanupRaces() {
        bindingEvidence()
        cancelledBeforeOpenSkipsAcquisition()
        cancellationAndUseCloseExactlyOnce()
        normalCloseFailureStillDiscardsCompletedDraft()
        concurrentNormalCloseIsClaimedOnce()
        lateAcquisitionClosesAndBProgressesWhileSignalAIsBlocked()
        println("HOST_READ_OWNERSHIP races=5 passed; Android provider unblock NOT qualified")
    }

    private fun cancelledBeforeOpenSkipsAcquisition() {
        val cancels = ManualExecutor()
        val closes = ManualExecutor()
        val owner = ControlImportRead({ fail("Opening never began") }, cancels, closes)
        owner.cancel()
        owner.cancel()
        assertThrows(CancellationException::class.java) { owner.open { fail("Cancelled before acquisition"); ByteArrayInputStream(byteArrayOf()) } }
        assertEquals(0, cancels.size)
        assertEquals(0, closes.size)
    }

    private fun cancellationAndUseCloseExactlyOnce() {
        for (cancelFirst in listOf(false, true)) {
            val cancels = ManualExecutor()
            val closes = ManualExecutor()
            val owner = ControlImportRead({ fail("Opening already completed") }, cancels, closes)
            val raw = CountingInput(ByteArrayInputStream(byteArrayOf(1)))
            val input = owner.open { raw }
            if (cancelFirst) {
                owner.cancel()
                assertEquals("cancel dispatches rather than closing on its caller", 0, raw.closes.get())
                assertEquals(1, closes.size)
                closes.runNext()
            }
            input.close()
            owner.cancel()
            input.close()
            assertEquals(1, raw.closes.get())
            assertEquals(0, closes.size)
            assertEquals(0, cancels.size)
        }
    }

    private fun normalCloseFailureStillDiscardsCompletedDraft() {
        val cancels = ManualExecutor()
        val closes = ManualExecutor()
        val owner = ControlImportRead({ fail("Already acquired") }, cancels, closes)
        val failure = IOException("normal close failure")
        val raw = CountingInput(ByteArrayInputStream(byteArrayOf(7))) { throw failure }
        val draft = Any()
        var discarded = 0
        val observed = assertThrows(IOException::class.java) {
            readControlImportFile<Any>(
                open = { owner.open { raw } },
                discard = { value: Any -> assertSame(draft, value); discarded++ },
            ) { draft }
        }
        assertSame(failure, observed)
        assertEquals(1, discarded)
        assertEquals(1, raw.closes.get())
        owner.cancel()
        assertEquals(0, closes.size)
        assertEquals(0, cancels.size)
    }

    private fun concurrentNormalCloseIsClaimedOnce() {
        val firstCloser = newIdleSerialWorker()
        val secondCloser = newIdleSerialWorker()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val cancels = ManualExecutor()
        val closes = ManualExecutor()
        val owner = ControlImportRead({ fail("Already acquired") }, cancels, closes)
        val raw = CountingInput(ByteArrayInputStream(byteArrayOf())) {
            entered.countDown()
            release.await()
        }
        val input = owner.open { raw }
        try {
            val first = firstCloser.submit { input.close() }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            owner.cancel()
            secondCloser.submit { input.close() }.get(5, TimeUnit.SECONDS)
            assertEquals(1, raw.closes.get())
            assertEquals(0, closes.size)
            assertEquals(0, cancels.size)
            release.countDown()
            first.get(5, TimeUnit.SECONDS)
        } finally {
            release.countDown()
            stop(firstCloser, secondCloser)
        }
    }

    private fun lateAcquisitionClosesAndBProgressesWhileSignalAIsBlocked() {
        val transfer = newIdleSerialWorker()
        val cancellation = newIdleSerialWorker()
        val closing = newIdleSerialWorker()
        val opening = CountDownLatch(1)
        val returnInput = CountDownLatch(1)
        val signalEntered = CountDownLatch(1)
        val releaseSignal = CountDownLatch(1)
        val closedA = CountDownLatch(1)
        val closedB = CountDownLatch(1)
        val signalA = CancellationSignal().apply {
            setOnCancelListener { signalEntered.countDown(); releaseSignal.await() }
        }
        val ownerA = ControlImportRead(signalA::cancel, cancellation, closing)
        val ownerB = ControlImportRead({ fail("B already acquired; no opening cancellation") }, cancellation, closing)
        val rawA = CountingInput(ByteArrayInputStream(byteArrayOf())) { closedA.countDown() }
        val rawB = CountingInput(ByteArrayInputStream(byteArrayOf(9))) { closedB.countDown() }
        val firstThread = AtomicReference<Thread>()
        try {
            val a = transfer.submit<Boolean> {
                firstThread.set(Thread.currentThread())
                try {
                    ownerA.open { opening.countDown(); returnInput.await(); rawA }
                    false
                } catch (_: CancellationException) { true }
            }
            assertTrue(opening.await(5, TimeUnit.SECONDS))
            ownerA.cancel()
            assertTrue(signalEntered.await(5, TimeUnit.SECONDS))
            val b = transfer.submit<Pair<InputStream, Thread>> { ownerB.open { rawB } to Thread.currentThread() }
            // Explicit late return: this case does NOT claim the signal forced open() to unwind.
            returnInput.countDown()
            assertTrue(a.get(5, TimeUnit.SECONDS))
            assertTrue("Late A close does not queue behind blocked signal A", closedA.await(5, TimeUnit.SECONDS))
            val (inputB, threadB) = b.get(5, TimeUnit.SECONDS)
            assertSame(firstThread.get(), threadB)
            assertEquals(9, inputB.read())
            ownerB.cancel()
            assertTrue("Accepted B closes while A's signal remains blocked", closedB.await(5, TimeUnit.SECONDS))
            inputB.close()
            assertEquals(1L, releaseSignal.count)
            assertEquals(1, rawA.closes.get())
            assertEquals(1, rawB.closes.get())
        } finally {
            returnInput.countDown()
            releaseSignal.countDown()
            ownerA.cancel()
            ownerB.cancel()
            stop(transfer, cancellation, closing)
        }
    }

    private fun bindingEvidence() {
        val root = requireNotNull(System.getProperty("control.importRead.fixtureRoot"))
        val arm = requireNotNull(System.getProperty("control.importRead.arm"))
        for ((name, directory) in listOf(
            "ControlExportArchiveKt" to "$arm-classes",
            "IdleSerialWorkerKt" to "$arm-classes",
            "ControlImportRead" to "candidate-classes",
            "ControlImportReadLifecycleTest" to "tests-v2-classes",
        )) {
            val type = Class.forName("dev.aicore.app.phone.$name")
            val origin = requireNotNull(type.getResource("$name.class"))
            check(origin.toExternalForm() == "file:$root/$directory/dev/aicore/app/phone/$name.class") { "Unexpected loaded resource $name: $origin" }
            val bytes = origin.openStream().use { it.readBytes() }
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            println("LOADED_RESOURCE $name $hash $origin")
        }
    }

    private fun awaitHostPipeRead(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (thread.stackTrace.any { it.className == "sun.nio.ch.SourceChannelImpl" && it.methodName == "read" }) return
            Thread.sleep(10)
        }
        fail("Actual blocking host pipe read was not observed")
    }

    private fun stop(vararg workers: ExecutorService) {
        workers.forEach { it.shutdownNow() }
        workers.forEach { assertTrue("Isolated fixture worker reaped", it.awaitTermination(5, TimeUnit.SECONDS)) }
    }

    private class CountingInput(input: InputStream, private val afterClose: () -> Unit = {}) : FilterInputStream(input) {
        val closes = AtomicInteger()
        override fun close() {
            closes.incrementAndGet()
            super.close()
            afterClose()
        }
    }

    private class ManualExecutor : Executor {
        private val pending = ArrayDeque<Runnable>()
        val size get() = pending.size
        override fun execute(command: Runnable) { pending.add(command) }
        fun runNext() { pending.removeFirst().run() }
    }

    companion object {
        @JvmStatic fun main(args: Array<String>) {
            require(args.size == 1 && args[0] in setOf("heldPipeCancellationAllowsNextReadBeforeProducerRelease", "registrationCloseAndCleanupRaces"))
            var assumptions = 0
            val core = JUnitCore().apply {
                addListener(object : RunListener() {
                    override fun testAssumptionFailure(failure: Failure) { assumptions++ }
                })
            }
            val result = core.run(Request.method(ControlImportReadLifecycleTest::class.java, args[0]))
            result.failures.forEach { System.err.println(it.trace) }
            println("RESULT run=${result.runCount} failures=${result.failureCount} ignored=${result.ignoreCount} assumptions=$assumptions")
            kotlin.system.exitProcess(if (result.wasSuccessful() && result.runCount == 1 && result.ignoreCount == 0 && assumptions == 0) 0 else 1)
        }
    }
}
