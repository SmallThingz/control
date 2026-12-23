package dev.aicore.app.phone.browser

import dev.aicore.app.phone.ShellCommand
import dev.aicore.app.phone.TermuxWorkspace
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import kotlin.concurrent.thread

/** One foreground script group per open. EOF on the private lease ends the group even on Activity process death. */
internal class LocalBackendSession(val revision: String) : Closeable {
    private val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 10000 }
    private val proof = UUID.randomUUID().toString()
    private val acknowledgement = UUID.randomUUID().toString()
    private var peer: Socket? = null
    private var closed = false
    private var readyForRequests = false

    @Synchronized fun isReady(): Boolean = !closed && readyForRequests

    fun command(app: BrowserApp) = backendCommand(checkNotNull(app.startScript),
        BrowserAppOrigin(app.originId).entry.removeSuffix("/"), app.backendPort, listener.localPort, proof, acknowledgement)

    /** Fixed authentication exchange only. Neither side accepts command text on this socket. */
    fun observe(ready: () -> Unit, ended: (Boolean) -> Unit) {
        thread(name = "Local backend lease", isDaemon = true) {
            var completed = false
            try {
                listener.accept().use { socket ->
                    synchronized(this) {
                        if (closed) return@thread
                        peer = socket
                    }
                    socket.soTimeout = 5000
                    val input = socket.getInputStream()
                    for (byte in (proof + "\n").toByteArray()) {
                        if (input.read() != byte.toInt()) return@use
                    }
                    socket.getOutputStream().write((acknowledgement + "\n").toByteArray())
                    socket.soTimeout = 0
                    synchronized(this) {
                        if (closed) return@use
                        readyForRequests = true
                    }
                    ready()
                    completed = input.read() == 0
                }
            } catch (_: java.io.IOException) {
                // Timeout, process exit and local cancellation all revoke this lease.
            } finally {
                try {
                    close()
                } finally {
                    ended(completed)
                }
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        readyForRequests = false
        try {
            listener.close()
        } finally {
            peer?.close()
            peer = null
        }
    }
}

internal fun backendApproval(script: String, port: Int?): String = MessageDigest.getInstance("SHA-256").run {
    update((port?.toString().orEmpty() + "\u0000").toByteArray())
    digest(script.toByteArray()).joinToString("") { "%02x".format(it) }
}

internal fun backendCommand(script: String, origin: String, port: Int?, leasePort: Int,
    proof: String, acknowledgement: String): ShellCommand {
    val bin = "/data/data/com.termux/files/usr/bin"
    return ShellCommand("$bin/setsid", listOf("$bin/bash", "-c", leaseWrapper, "control-backend", origin,
        port?.toString().orEmpty(), leasePort.toString(), proof, acknowledgement, bin), TermuxWorkspace.directory, stdin = script)
}

// The executable wrapper is constant. App code is exclusively bash stdin. The app should keep
// its server in the foreground. A deliberately detached daemon controls its own lifetime.
private val leaseWrapper = $$"""
    # Keep simultaneous viewers and rapid reopens from starting overlapping foreground groups.
    exec 5>"${TMPDIR:-$6/../tmp}/control-app-${1#https://}.lock" || exit 1
    "$6/flock" -w 1 5 || exit 1
    exec 3<>/dev/tcp/127.0.0.1/$3 || exit 1
    printf '%s\n' "$4" >&3 || exit 1
    IFS= read -r -t 5 reply <&3 && [[ "$reply" == "$5" ]] || exit 1
    # setsid created a private session. Signal only our own group, including this shell.
    ( IFS= read -r <&3; kill -KILL 0 ) &
    "$6/bash" -s -- "$1" "$2" 3>&- 5>&-
    if [[ $? == 0 ]]; then printf '\0' >&3; fi
    kill -KILL 0
""".trimIndent()
