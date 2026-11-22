package dev.aicore.app.phone

import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTransferHttpTest {
    @Test fun cancellingBlockedReadsFreesBothTransferWorkers() {
        val workers = Executors.newFixedThreadPool(2)
        val cleanup = Executors.newFixedThreadPool(4)
        try {
            val exchanges = List(2) { PhoneTransferHttp { cleanup.execute(it) } }
            val streams = List(2) { BlockedInput() }
            val connections = streams.map { stream -> TestConnection { stream.awaitClose() } }
            val jobs = exchanges.indices.map { index ->
                workers.submit<Boolean> {
                    try {
                        exchanges[index].withConnection(connections[index]) {
                            exchanges[index].withInput(streams[index]) { it.read() }
                        }
                        false
                    } catch (_: IOException) {
                        true
                    }
                }
            }
            streams.forEach { assertTrue(it.reading.await(2, SECONDS)) }

            // A new task can only run when a worker blocked on a response has been released.
            val next = workers.submit<Boolean> { true }
            exchanges.forEach(PhoneTransferHttp::cancel)
            exchanges.forEach(PhoneTransferHttp::cancel)
            jobs.forEach { assertTrue(it.get(2, SECONDS)) }
            assertTrue(next.get(2, SECONDS))
            streams.forEach { assertEquals(1, it.closed.get()) }
            connections.forEach { assertTrue(it.disconnected.await(2, SECONDS)) }
        } finally {
            workers.shutdownNow()
            cleanup.shutdownNow()
        }
    }

    @Test fun aStreamPublishedAfterCancellationIsClosedWithoutReading() {
        val exchange = PhoneTransferHttp { it() }
        val stream = BlockedInput()
        val connection = TestConnection()

        val failure = runCatching {
            exchange.withConnection(connection) {
                exchange.cancel()
                exchange.withInput(stream) { it.read() }
            }
        }

        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(1L, stream.reading.count)
        assertEquals(1, stream.closed.get())
        assertEquals(0L, connection.disconnected.count)

        val lateConnection = TestConnection()
        val lateFailure = runCatching {
            exchange.withConnection(lateConnection) { error("Request started after cancellation") }
        }
        assertTrue(lateFailure.exceptionOrNull() is IOException)
        assertEquals(0L, lateConnection.disconnected.count)
    }

    private class BlockedInput : InputStream() {
        val reading = CountDownLatch(1)
        val closed = AtomicInteger()
        private val release = CountDownLatch(1)

        override fun read(): Int {
            reading.countDown()
            release.await()
            throw IOException("Response closed")
        }

        fun awaitClose() = release.await()

        override fun close() {
            closed.incrementAndGet()
            release.countDown()
        }
    }

    private class TestConnection(private val finishDisconnect: () -> Unit = {}) :
        HttpsURLConnection(URI("https://example.invalid").toURL()) {
        val disconnected = CountDownLatch(1)

        override fun disconnect() {
            finishDisconnect()
            disconnected.countDown()
        }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
    }
}
