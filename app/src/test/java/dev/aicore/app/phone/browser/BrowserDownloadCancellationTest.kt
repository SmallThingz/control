package dev.aicore.app.phone.browser

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDownloadCancellationTest {
    @Test
    fun cancellingWhileHeadersAreStalledClosesSocketAndUnblocksNextTransfer() {
        cancelStalledTransfer(sendBodyPrefix = false)
    }

    @Test
    fun cancellingWhileBodyIsStalledDiscardsPartialFileBeforeNextTransferRuns() {
        cancelStalledTransfer(sendBodyPrefix = true)
    }

    private fun cancelStalledTransfer(sendBodyPrefix: Boolean) {
        StallServer(sendBodyPrefix).use { server ->
            val worker = Executors.newSingleThreadExecutor()
            val cancellation = BrowserDownloadCancellation()
            val transfer = BrowserDownloadTransfer(
                cleartextAllowed = { it == "127.0.0.1" },
                cookiesEnabled = { false },
                cookieFor = { error("fixture must remain unauthenticated") },
            )
            val partial = Destination()
            val following = Destination()
            val bodyStarted = CountDownLatch(1)
            try {
                val stalled = worker.submit<Throwable?> {
                    runCatching {
                        transfer.copy(server.request("stall"), cancellation, {
                            partial.created = true
                            partial
                        }) { copied, _ -> if (copied > 0) bodyStarted.countDown() }
                    }.exceptionOrNull()
                }
                assertTrue(server.requestReceived.await(10, SECONDS))
                if (sendBodyPrefix) assertTrue(bodyStarted.await(10, SECONDS))
                assertFalse(stalled.isDone)
                val queued = worker.submit {
                    assertEquals(sendBodyPrefix, partial.discarded)
                    assertFalse(partial.published)
                    transfer.copy(server.request("next"), BrowserDownloadCancellation(), { following }) { _, _ -> }
                }
                // The peer sends no further bytes and waits for us to close the first connection.
                assertTrue(cancellation.cancel())
                assertTrue(stalled.get(5, SECONDS) is BrowserDownloadCancelled)
                queued.get(5, SECONDS)
                server.completed.get(5, SECONDS)
                assertEquals(sendBodyPrefix, partial.created)
                assertEquals(if (sendBodyPrefix) "abc" else "", partial.bytes.toString("UTF-8"))
                assertTrue(following.published)
                assertEquals("done", following.bytes.toString("UTF-8"))
            } finally {
                cancellation.cancel()
                worker.shutdownNow()
            }
        }
    }

    private class Destination : BrowserDownloadDestination {
        val bytes = ByteArrayOutputStream()
        var created = false
        var discarded = false
        var published = false

        override fun open(): OutputStream = bytes
        override fun publish() { published = true }
        override fun discard(): Boolean {
            discarded = true
            return true
        }
    }

    private class StallServer(sendBodyPrefix: Boolean) : Closeable {
        private val listener = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
            .apply { soTimeout = 10_000 }
        private val active = AtomicReference<Socket?>(null)
        private val executor = Executors.newSingleThreadExecutor()
        val requestReceived = CountDownLatch(1)
        val completed = executor.submit {
            serve("/stall") { socket, input ->
                if (sendBodyPrefix) writeResponse(socket, 32, "abc")
                requestReceived.countDown()
                try {
                    assertEquals(-1, input.read())
                } catch (_: SocketException) {
                    // A TCP reset also proves the client closed its stalled connection.
                }
            }
            serve("/next") { socket, _ -> writeResponse(socket, 4, "done") }
        }

        fun request(path: String): BrowserDownloadRequest {
            val origin = "http://127.0.0.1:" + listener.localPort
            return requireNotNull(BrowserDownloadRequest.from(
                "$origin/$path", null, null, "application/octet-stream", origin,
            ))
        }

        private fun serve(path: String, handle: (Socket, BufferedReader) -> Unit) {
            listener.accept().use { socket ->
                active.set(socket)
                socket.soTimeout = 10_000
                val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                assertEquals("GET $path HTTP/1.1", input.readLine())
                do {
                    val header = requireNotNull(input.readLine())
                    assertFalse(header.startsWith("Cookie:", ignoreCase = true))
                } while (header.isNotEmpty())
                handle(socket, input)
            }
        }

        private fun writeResponse(socket: Socket, length: Int, data: String) {
            val response = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                "Content-Length: $length\r\nConnection: close\r\n\r\n$data"
            socket.getOutputStream().apply {
                write(response.toByteArray(Charsets.US_ASCII))
                flush()
            }
        }

        override fun close() {
            listener.close()
            active.get()?.close()
            executor.shutdownNow()
        }
    }
}
