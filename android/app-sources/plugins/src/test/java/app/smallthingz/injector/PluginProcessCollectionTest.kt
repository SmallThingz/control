package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

class PluginProcessCollectionTest {
    private class FaultStream(
        text: String = "before failure\n",
        val readFailure: IOException? = null,
        val availableFailure: IOException? = null,
        val closeFailure: IOException? = null
    ) : InputStream() {
        private val bytes = text.toByteArray()
        private var offset = 0
        var closed = false

        override fun available(): Int {
            if (offset == bytes.size && availableFailure != null) throw availableFailure
            return bytes.size - offset + if (readFailure != null) 1 else 0
        }
        override fun read(): Int {
            if (offset < bytes.size) return bytes[offset++].toInt() and 255
            if (readFailure != null) throw readFailure
            return -1
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (offset == bytes.size) return read()
            val size = minOf(len, bytes.size - offset)
            bytes.copyInto(b, off, offset, offset + size)
            offset += size
            return size
        }
        override fun close() {
            closed = true
            if (closeFailure != null) throw closeFailure
        }
    }

    private class Child(
        val input: InputStream,
        var alive: Boolean = false,
        val code: Int = 0,
        val acquireFailure: IOException? = null,
        val destroyFailure: RuntimeException? = null,
        val waitFailure: InterruptedException? = null
    ) : Process() {
        var destroyAttempted = false
        override fun getInputStream(): InputStream = acquireFailure?.let { throw it } ?: input
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun isAlive() = alive
        override fun exitValue(): Int {
            check(!alive)
            return code
        }
        override fun waitFor(): Int = exitValue()
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            if (waitFailure != null) throw waitFailure
            return !alive
        }
        override fun destroy() { alive = false }
        override fun destroyForcibly(): Process {
            destroyAttempted = true
            if (destroyFailure != null) throw destroyFailure
            alive = false
            return this
        }
    }

    @Test fun startFailureRemainsKnownUndispatched() {
        assertThrows(IOException::class.java) {
            PluginProcess.finish(ProcessBuilder("/nonexistent-injector-collection-test/program"))
        }
    }

    @Test fun observedExit137AndOutputRemainAnOrdinaryResult() {
        val stream = FaultStream("Killed \n")
        val result = PluginProcess.collect(Child(stream, code = 137))
        assertEquals(137, result.code)
        assertEquals("Killed \n", result.text)
        assertTrue(stream.closed)
    }

    @Test fun challengedExitWaitsForPipeEofAndRetainsOnlyBoundedOutput() {
        val chunks = ArrayDeque(listOf("terminal proof\n", "late output\n"))
        var writerClosed = false
        val result = PluginProcess.collectInventory(Child(FaultStream(), code = 75), { writerClosed = true }) { buffer, remaining ->
            assertTrue(writerClosed)
            assertTrue(remaining in 1..90_000)
            val next = chunks.removeFirstOrNull()?.toByteArray()
            next?.copyInto(buffer)
            next?.size ?: 0
        }
        assertEquals(75, result.code)
        assertEquals("terminal proof\nlate output\n", result.text)
    }

    @Test fun inheritedWriterCannotKeepAReaderAlivePastTheSingleDeadline() {
        val child = Child(FaultStream(), alive = true)
        var reads = 0
        var now = 0L
        val error = assertThrows(PluginUnknown::class.java) {
            PluginProcess.collectInventory(child, {}, { now }) { buffer, _ ->
                reads++
                buffer[0] = 'x'.code.toByte()
                now = TimeUnit.SECONDS.toNanos(91)
                1
            }
        }
        assertEquals(1, reads)
        assertEquals("x", error.partial.toString(Charsets.UTF_8))
        assertTrue(child.destroyAttempted)
    }

    @Test fun readFailureRetainsCapturedBytesAndPrimaryCause() {
        val read = IOException("read failed")
        val close = IOException("close failed")
        val stream = FaultStream(readFailure = read, closeFailure = close)
        val child = Child(stream, alive = true)
        val error = assertThrows(PluginUnknown::class.java) { PluginProcess.collect(child) }
        assertSame(read, error.cause)
        assertEquals("before failure\n", error.partial.toString(Charsets.UTF_8))
        assertArrayEquals(arrayOf(close), error.suppressed)
        assertTrue(child.destroyAttempted)
        assertTrue(stream.closed)
    }

    @Test fun availableFailureAfterOutputIsUnconfirmed() {
        val available = IOException("available failed")
        val error = assertThrows(PluginUnknown::class.java) {
            PluginProcess.collect(Child(FaultStream(availableFailure = available), alive = true))
        }
        assertSame(available, error.cause)
        assertEquals("before failure\n", error.partial.toString(Charsets.UTF_8))
    }

    @Test fun streamAcquisitionAfterStartIsUnconfirmedAndAttemptsCleanup() {
        val acquire = IOException("stream acquisition failed")
        val child = Child(FaultStream(), alive = true, acquireFailure = acquire)
        val error = assertThrows(PluginUnknown::class.java) { PluginProcess.collect(child) }
        assertSame(acquire, error.cause)
        assertTrue(child.destroyAttempted)
    }

    private fun completedExitSurvivesCloseFailure(code: Int) {
        val close = IOException("close failed")
        val diagnostics = mutableListOf<Exception>()
        val result = PluginProcess.collect(Child(FaultStream(closeFailure = close), code = code),
            cleanupDiagnostic = diagnostics::add)
        assertEquals(code, result.code)
        assertEquals("before failure\n", result.text)
        assertEquals(listOf(close), diagnostics)
    }

    @Test fun knownExitZeroRemainsKnownAfterCloseFailure() {
        completedExitSurvivesCloseFailure(0)
    }

    @Test fun knownExit137RemainsKnownAfterCloseFailure() {
        completedExitSurvivesCloseFailure(137)
    }

    @Test fun cleanupDiagnosticFailureCannotChangeKnownResult() {
        val result = PluginProcess.collect(Child(FaultStream(closeFailure = IOException("close failed"))),
            cleanupDiagnostic = { throw IllegalStateException("diagnostic sink failed") })
        assertEquals(0, result.code)
        assertEquals("before failure\n", result.text)
    }

    @Test fun exitDuringDeadlineCheckIsCollectedWithItsFinalOutputAndActualCode() {
        for (code in listOf(0, 137)) {
            var pending = ByteArrayInputStream("verified\n".toByteArray())
            val input = object : InputStream() {
                override fun available() = pending.available()
                override fun read() = pending.read()
                override fun read(b: ByteArray, off: Int, len: Int) = pending.read(b, off, len)
            }
            val child = Child(input, alive = true, code = code)
            var ticks = 0
            val result = PluginProcess.collect(child, nanoTime = {
                if (ticks++ == 0) 0L else {
                    pending = ByteArrayInputStream("final output\n".toByteArray())
                    child.alive = false
                    TimeUnit.SECONDS.toNanos(90)
                }
            })
            assertEquals(code, result.code)
            assertEquals("verified\nfinal output\n", result.text)
            assertFalse(child.destroyAttempted)
        }
    }

    @Test fun timeoutSurvivesBothCleanupFailuresWithCapturedOutput() {
        val destroy = IllegalStateException("destroy failed")
        val close = IOException("close failed")
        val stream = FaultStream(closeFailure = close)
        val child = Child(stream, alive = true, destroyFailure = destroy)
        var ticks = 0
        val error = assertThrows(PluginUnknown::class.java) {
            PluginProcess.collect(child, nanoTime = {
                if (ticks++ == 0) 0L else TimeUnit.SECONDS.toNanos(90)
            })
        }
        assertEquals("Hook timed out. Side effects may have occurred.", error.message)
        assertEquals("before failure\n", error.partial.toString(Charsets.UTF_8))
        assertArrayEquals(arrayOf(destroy, close), error.suppressed)
        assertTrue(stream.closed)
    }

    @Test fun cancellationRemainsPrimaryAndStillAttemptsBothCleanups() {
        val cancel = CancellationException("stop staging")
        val destroy = IllegalStateException("destroy failed")
        val close = IOException("close failed")
        val stream = FaultStream(closeFailure = close)
        val child = Child(stream, alive = true, destroyFailure = destroy)
        val error = assertThrows(CancellationException::class.java) {
            PluginProcess.collect(child, stopped = { throw cancel })
        }
        assertSame(cancel, error)
        assertArrayEquals(arrayOf(destroy, close), error.suppressed)
        assertTrue(stream.closed)
    }

    @Test fun stopPredicateKeepsCancellationClassification() {
        val child = Child(FaultStream(), alive = true)
        val error = assertThrows(CancellationException::class.java) {
            PluginProcess.collect(child, stopped = { true })
        }
        assertEquals("Stopped while collecting process completion", error.message)
        assertTrue(child.destroyAttempted)
    }

    @Test fun interruptedWaitIsUnconfirmedAndPreservesInterruptAndOutput() {
        val interrupted = InterruptedException("wait interrupted")
        val child = Child(FaultStream(), alive = true, waitFailure = interrupted)
        try {
            val error = assertThrows(PluginUnknown::class.java) { PluginProcess.collect(child) }
            assertSame(interrupted, error.cause)
            assertEquals("before failure\n", error.partial.toString(Charsets.UTF_8))
            assertTrue(Thread.currentThread().isInterrupted)
            assertTrue(child.destroyAttempted)
        } finally { Thread.interrupted() }
    }
}
