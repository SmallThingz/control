package dev.aicore.app.phone.browser.cdp

import android.content.Context
import android.os.Process as AndroidProcess
import android.os.SystemClock
import android.system.Os
import dev.aicore.app.phone.RootShell
import dev.aicore.app.phone.externalChildEnvironment
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.json.JSONObject

/** A single owned privileged child, using only inherited pipes and the existing CDP action whitelist. */
internal class DirectCdpTransport private constructor(private val child: Process, private val root: Boolean) : AutoCloseable {
    private val closed = AtomicBoolean()
    private var nextSequence = 0L
    @Volatile private var pendingWrite: CdpWriteGate? = null
    val alive: Boolean get() = !closed.get() && child.isAlive

    @Synchronized fun call(
        action: String, argument: String, text: String?, admitted: () -> Boolean, onDispatch: () -> Unit,
    ): JSONObject? {
        if (!alive || !admitted()) return null
        if (root && RootShell.identify(SystemClock.elapsedRealtime() + 8_000L, admitted).identity != RootShell.Identity.VERIFIED) {
            close()
            return null
        }
        if (!alive || !admitted()) return null
        val sequence = nextSequence
        val request = JSONObject().put("seq", sequence).put("action", action).put("argument", argument)
        text?.let { request.put("text", it) }
        val bytes = (request.toString() + "\n").encodeToByteArray()
        if (bytes.size > CDP_PIPE_LIMIT || !admitted()) return null
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        return runCatching {
            nextSequence++
            val gate = CdpWriteGate()
            pendingWrite = gate
            val write = CompletableFuture<Unit>()
            thread(name = "control-cdp-pipe-write", isDaemon = true) {
                try {
                    writeCdpPipeRequest(child.outputStream, bytes,
                        admitted = { alive && admitted() }, gate = gate, onDispatch = onDispatch)
                    write.complete(Unit)
                } catch (failure: Exception) { write.completeExceptionally(failure) }
            }
            while (true) {
                check(alive && admitted() && SystemClock.elapsedRealtime() < deadline)
                try {
                    write.get(25, TimeUnit.MILLISECONDS)
                    break
                } catch (_: TimeoutException) { }
            }
            val response = read(deadline, admitted) ?: error("CDP helper ended")
            check(response.getLong("seq") == sequence)
            response.optJSONObject("result")
        }.getOrElse {
            close()
            null
        }
    }

    private fun read(deadline: Long, admitted: () -> Boolean): JSONObject? {
        val input = CdpPipeInput(child.inputStream,
            checkActive = { check(!closed.get() && admitted() && SystemClock.elapsedRealtime() < deadline) },
            childAlive = { child.isAlive })
        return readCdpPipeLine(input)?.let(::JSONObject)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        pendingWrite?.cancel()
        // Never block the UI behind a pipe writer. Only this owned child and its streams are closed.
        thread(name = "control-cdp-close", isDaemon = true) {
            closeOwnedCdpChild(child)
        }
    }

    companion object {
        fun open(
            context: Context, browserPackage: String, browserUid: Int, root: Boolean, admitted: () -> Boolean,
            onUnavailable: (String) -> Unit = {},
        ): DirectCdpTransport? {
            if (!admitted()) return null
            val su = if (root) {
                if (RootShell.verifiedExecutable() == null) return null
                val verification = RootShell.identify(SystemClock.elapsedRealtime() + 8_000L, admitted)
                if (verification.identity != RootShell.Identity.VERIFIED) return null
                RootShell.verifiedExecutable() ?: return null
            } else {
                if (!isCdpProcessIdentity(AndroidProcess.myUid(), Os.getgid())) return null
                null
            }
            if (!admitted()) return null
            val classPath = context.applicationInfo.sourceDir
            val arguments = listOf("/system/bin/app_process", "/system/bin", OwnedCdpShellMain::class.java.name,
                context.packageName, browserPackage, browserUid.toString(), AndroidProcess.myPid().toString())
            val builder = if (su == null) {
                ProcessBuilder(arguments).externalChildEnvironment().apply { environment()["CLASSPATH"] = classPath }
            } else {
                val command = "CLASSPATH=" + RootShell.quote(classPath) + " exec " +
                    arguments.joinToString(" ", transform = RootShell::quote)
                ProcessBuilder(su, "-c", command).externalChildEnvironment()
            }
            val child = runCatching {
                builder.directory(File("/")).redirectError(File("/dev/null")).start()
            }.getOrElse {
                onUnavailable("helper_start_unavailable")
                return null
            }
            val transport = DirectCdpTransport(child, root)
            val ready = runCatching {
                val hello = transport.read(SystemClock.elapsedRealtime() + 8_000L, admitted)
                val identity = hello != null && isCdpProcessIdentity(hello.optInt("uid", -1), hello.optInt("gid", -1)) &&
                    (!root || hello.optInt("uid", -1) == 0)
                if (hello != null && !identity && root) RootShell.invalidateVerifiedAccess()
                if (!identity) onUnavailable(if (hello == null) "helper_start_unavailable" else "privileged_identity_unavailable")
                else if (!hello!!.optBoolean("ready")) onUnavailable(
                    hello.optString("reason").takeIf { it in setOf("platform_context_unavailable", "debug_socket_unavailable", "helper_start_unavailable") }
                        ?: "helper_start_unavailable")
                identity && hello!!.optBoolean("ready") && admitted()
            }.getOrElse {
                onUnavailable("helper_start_unavailable")
                false
            }
            if (!ready) transport.close()
            return transport.takeIf { ready }
        }
    }
}
