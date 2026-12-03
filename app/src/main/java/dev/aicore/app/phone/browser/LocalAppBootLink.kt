package dev.aicore.app.phone.browser

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import java.io.Closeable
import java.io.DataInputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Same-UID, read-only readiness and liveness for the exact boot-owned revision. */
internal class LocalAppBootLink(context: Context, private val snapshot: BrowserAppSnapshot) : Closeable {
    private val server = LocalServerSocket(address(context, snapshot))
    private val peers = mutableSetOf<LocalSocket>()
    private var ready = false
    private var closed = false

    fun observe() {
        thread(name = "Local App boot viewer", isDaemon = true) {
            while (true) {
                val peer = runCatching { server.accept() }.getOrNull() ?: return@thread
                val accepted = runCatching {
                    if (peer.peerCredentials.uid != Process.myUid()) return@runCatching false
                    peer.soTimeout = 1_000
                    val revision = ByteArray(64)
                    DataInputStream(peer.inputStream).readFully(revision)
                    if (revision.decodeToString() != snapshot.revision) return@runCatching false
                    synchronized(this) {
                        if (closed || peers.size >= 8) return@synchronized false
                        if (ready) peer.outputStream.write(READY)
                        peers.add(peer)
                    }
                }.getOrDefault(false)
                if (accepted) {
                    thread(name = "Local App boot viewer lease", isDaemon = true) {
                        try {
                            peer.soTimeout = 0
                            peer.inputStream.read()
                        } catch (_: java.io.IOException) {
                            // Viewer disconnect does not affect the backend.
                        } finally {
                            synchronized(this) { peers.remove(peer) }
                            runCatching { peer.close() }
                        }
                    }
                } else runCatching { peer.close() }
            }
        }
    }

    @Synchronized fun markReady() {
        if (closed || ready) return
        ready = true
        peers.removeAll { peer ->
            runCatching { peer.outputStream.write(READY) }.isFailure.also { failed ->
                if (failed) runCatching { peer.close() }
            }
        }
    }

    @Synchronized fun finish(completed: Boolean) {
        if (closed) return
        if (completed) peers.forEach { runCatching { it.outputStream.write(COMPLETE) } }
        close()
    }

    @Synchronized override fun close() {
        closed = true
        runCatching { server.close() }
        peers.forEach { runCatching { it.close() } }
        peers.clear()
    }

    class Attachment(private val socket: LocalSocket) : Closeable {
        private val state = AtomicInteger(0)
        fun isReady() = state.get() == READY

        fun observe(ready: () -> Unit, ended: (completed: Boolean) -> Unit) {
            thread(name = "Local App boot attachment", isDaemon = true) {
                var completed = false
                try {
                    socket.soTimeout = 15_000
                    val first = socket.inputStream.read()
                    if (first == READY && state.compareAndSet(0, READY)) {
                        ready()
                        socket.soTimeout = 0
                        completed = socket.inputStream.read() == COMPLETE
                    } else completed = first == COMPLETE
                } catch (_: java.io.IOException) {
                    // EOF, timeout and owner shutdown remove viewer network admission.
                } finally {
                    close()
                    ended(completed)
                }
            }
        }

        override fun close() {
            state.set(-1)
            runCatching { socket.close() }
        }
    }

    companion object {
        private const val READY = 1
        private const val COMPLETE = 2
        private fun address(context: Context, snapshot: BrowserAppSnapshot) =
            context.packageName + ".local-app-boot." + snapshot.app.originId

        fun connect(context: Context, snapshot: BrowserAppSnapshot): Attachment? {
            val socket = LocalSocket()
            return try {
                socket.connect(LocalSocketAddress(address(context, snapshot)))
                check(socket.peerCredentials.uid == Process.myUid())
                socket.outputStream.write(snapshot.revision.toByteArray())
                Attachment(socket)
            } catch (_: Exception) {
                runCatching { socket.close() }
                null
            }
        }
    }
}
