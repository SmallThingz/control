package dev.aicore.app.phone.browser.cdp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class CdpPipeIoTest {
    @Test fun bufferedResponseChecksAdmissionPerChunk() {
        var checks = 0
        val payload = "x".repeat(60_000) + "\n"
        val input = CdpPipeInput(ByteArrayInputStream(payload.toByteArray()), { checks++ }, { true })
        assertEquals(payload.dropLast(1), readCdpPipeLine(input))
        assertTrue(checks in 14..16)
    }

    @Test fun revokedAdmissionStopsReadingAtNextChunk() {
        var allowed = true
        var checks = 0
        val input = CdpPipeInput(ByteArrayInputStream("x".repeat(8192).toByteArray()),
            { checks++; check(allowed) }, { true })
        repeat(4096) { assertEquals('x'.code, input.read()) }
        allowed = false
        try { input.read(); fail("Revoked route read another chunk") } catch (_: IllegalStateException) { }
        assertEquals(2, checks)
    }

    @Test fun deadlineStopsSilentLiveChildWithoutReadingOrSpinning() {
        var ticks = 0
        val input = CdpPipeInput(ByteArrayInputStream(byteArrayOf()),
            { check(ticks < 3) }, { true }, { ticks++ })
        try { input.read(); fail("Silent child ignored deadline") } catch (_: IllegalStateException) { }
        assertEquals(3, ticks)
    }

    @Test fun delayedWriterDoesNotDispatchAfterRevocation() {
        val scheduled = CountDownLatch(1)
        val released = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val allowed = java.util.concurrent.atomic.AtomicBoolean(true)
        val output = ByteArrayOutputStream()
        val denied = java.util.concurrent.atomic.AtomicBoolean()
        thread(isDaemon = true) {
            scheduled.countDown()
            released.await()
            try { writeCdpPipeRequest(output, "request".toByteArray(), allowed::get) }
            catch (_: IllegalStateException) { denied.set(true) }
            finally { finished.countDown() }
        }
        assertTrue(scheduled.await(1, TimeUnit.SECONDS))
        allowed.set(false)
        released.countDown()
        assertTrue(finished.await(1, TimeUnit.SECONDS))
        assertTrue(denied.get())
        assertEquals(0, output.size())
    }

    @Test fun revokedBeforeDispatchIsCancelledAndWritesNothing() {
        val output = ByteArrayOutputStream()
        val state = CdpDispatchState(mutates = true)
        val gate = CdpWriteGate()
        gate.cancel()
        try {
            writeCdpPipeRequest(output, "request".toByteArray(), { true }, gate, state::markDispatched)
            fail("Cancelled gate wrote")
        } catch (_: IllegalStateException) { }
        assertEquals(0, output.size())
        assertEquals("cancelled", state.failure(cancelled = true))
    }

    @Test fun revokedAfterMutationDispatchIsUnknownAndNeverRetried() {
        val state = CdpDispatchState(mutates = true)
        var allowed = true
        var writes = 0
        val output = object : OutputStream() {
            override fun write(value: Int) {
                writes++
                allowed = false
                throw java.io.IOException("reply unavailable after dispatch")
            }
        }
        try {
            writeCdpPipeRequest(output, byteArrayOf(1), { allowed }, onDispatch = state::markDispatched)
            fail("Lost response accepted")
        } catch (_: java.io.IOException) { }
        assertEquals("unknown", state.failure(cancelled = true))
        assertEquals("unknown", state.failure(cancelled = false))
        assertEquals(1, writes)
    }

    @Test fun cleanupDestroysChildBeforeClosingBlockedWriter() {
        val writerEntered = CountDownLatch(1)
        val destroyed = CountDownLatch(1)
        val writerExited = CountDownLatch(1)
        val cleaned = CountDownLatch(1)
        val stream = object : OutputStream() {
            @Synchronized override fun write(value: Int) {
                writerEntered.countDown()
                check(destroyed.await(2, TimeUnit.SECONDS))
            }
            @Synchronized override fun close() { check(destroyed.count == 0L) }
        }
        val child = object : Process() {
            override fun getOutputStream(): OutputStream = stream
            override fun getInputStream(): InputStream = ByteArrayInputStream(byteArrayOf())
            override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
            override fun isAlive(): Boolean = destroyed.count != 0L
            override fun destroy() { destroyed.countDown() }
            override fun destroyForcibly(): Process { destroy(); return this }
            override fun waitFor(): Int = 0
            override fun exitValue(): Int = 0
        }
        thread(isDaemon = true) { try { stream.write(1) } finally { writerExited.countDown() } }
        assertTrue(writerEntered.await(1, TimeUnit.SECONDS))
        thread(isDaemon = true) { closeOwnedCdpChild(child); cleaned.countDown() }
        assertTrue("Cleanup blocked on stream before destroying child", cleaned.await(1, TimeUnit.SECONDS))
        assertTrue(writerExited.await(1, TimeUnit.SECONDS))
        assertFalse(child.isAlive)
    }
}
