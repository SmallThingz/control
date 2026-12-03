package app.smallthingz.injector

import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** One shell session, including one su invocation on the root path. */
internal class SetupCommandSession(private val root: Boolean) : Closeable {
    private val cancelled = AtomicBoolean()
    private val lines = LinkedBlockingQueue<String>(4096)
    private val ended = AtomicBoolean()
    private val marker = "INJECTOR_SETUP_" + UUID.randomUUID().toString().replace("-", "")
    @Volatile private var process: Process? = null
    private var input: BufferedWriter? = null

    fun start(): Boolean {
        if (cancelled.get()) return false
        val args = if (root) {
            val su = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
                .map(::File).filter { it.isAbsolute }.map { File(it, "su") }
                .firstOrNull { it.isFile && it.canExecute() } ?: return false
            listOf(su.path, "-c", "/system/bin/sh")
        } else listOf("/system/bin/sh")
        val child = ProcessBuilder(args).redirectErrorStream(true).start()
        process = child
        if (cancelled.get()) {
            child.destroyForcibly()
            return false
        }
        input = child.outputStream.bufferedWriter()
        thread(name = "injector-setup-output", isDaemon = true) {
            try {
                child.inputStream.bufferedReader().use { reader ->
                    while (!cancelled.get()) {
                        val line = reader.readLine() ?: break
                        if (line.length > MAX_OUTPUT || !lines.offer(line)) {
                            close()
                            break
                        }
                    }
                }
            } catch (_: Exception) {
                // EOF or cancellation leaves the command's result unconfirmed.
            } finally {
                ended.set(true)
            }
        }
        val identity = execute(listOf("/system/bin/id", "-u"))
        val allowedUids = if (root) setOf("0") else setOf("0", "2000")
        return identity.exitCode == 0 && identity.output.trim() in allowedUids
    }

    fun execute(command: List<String>): SetupGrantPlan.CommandResult {
        require(command.isNotEmpty() && command.all { it.matches(Regex("[A-Za-z0-9_./+:-]+")) })
        val writer = input ?: return SetupGrantPlan.CommandResult(null, "")
        if (cancelled.get()) return SetupGrantPlan.CommandResult(null, "")
        writer.write(command.joinToString(" "))
        writer.write("\nsetup_result=\$?\nprintf '\\n%s %s\\n' '$marker' \"\$setup_result\"\n")
        writer.flush()
        val output = StringBuilder()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!cancelled.get()) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) break
            val line = lines.poll(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS)
            if (line == null) {
                if (ended.get()) break
                continue
            }
            val code = SetupGrantPlan.completionCode(line, marker)
            if (code != null) return SetupGrantPlan.CommandResult(code, output.toString())
            if (output.length + line.length > MAX_OUTPUT) break
            output.append(line).append('\n')
        }
        close()
        return SetupGrantPlan.CommandResult(null, output.toString())
    }

    fun isCancelled(): Boolean = cancelled.get()

    override fun close() {
        cancelled.set(true)
        process?.destroyForcibly()
    }

    private companion object {
        const val MAX_OUTPUT = 262_144
    }
}
