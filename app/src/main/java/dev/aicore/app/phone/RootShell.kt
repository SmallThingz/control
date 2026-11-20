package dev.aicore.app.phone

import java.io.File
import java.io.ByteArrayOutputStream
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Ordinary app-authorized su only; never a Shizuku or ADB transport. */
internal object RootShell {
    enum class Identity { VERIFIED, UNAVAILABLE, UNVERIFIED }

    fun executable(): String? {
        val directories = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin") +
            System.getenv("PATH").orEmpty().split(':').filter { it.startsWith('/') }
        return directories.asSequence().map { File(it, "su") }
            .firstOrNull { it.isFile && it.canExecute() }?.absolutePath
    }

    internal fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    internal fun script(command: ShellCommand, marker: String): String =
        "[ \"$(/system/bin/id -u)\" = 0 ] || exit 126\n" +
            "printf '%s\\n' ${quote(marker)}\n" +
            "cd ${quote(command.cwd)} || exit 125\n" +
            "exec " + command.arguments().joinToString(" ", transform = ::quote)

    fun identify(deadline: Long, active: () -> Boolean): Identity {
        val su = executable() ?: return Identity.UNAVAILABLE
        val result = ShellResult.observe(ShellCommand(su, listOf("-c", "cd / && /system/bin/id -u && /system/bin/pwd -P"), "/"),
            ROOT_UID, deadline, active)
        val report = result.report
        if (result.outcome in setOf("failed", "unavailable", "cancelled")) return Identity.UNAVAILABLE
        return if (result.outcome == "completed" && report != null && report.optInt("exit_code", -1) == 0 &&
            report.optString("output").trimEnd('\r', '\n') == "0\n/") Identity.VERIFIED else Identity.UNVERIFIED
    }

    fun run(command: ShellCommand, deadline: Long, active: () -> Boolean): ShellResult {
        val su = executable() ?: return ShellResult("unavailable")
        val marker = "control-root-${UUID.randomUUID()}"
        val result = observeSu(su, script(command, marker), command.stdin, command.outputBytes + 256, deadline, active)
        if (result.outcome != "completed") return result
        val report = result.report ?: return ShellResult("unknown")
        val output = report.optString("output")
        val prefix = "$marker\n"
        if (!output.startsWith(prefix)) return ShellResult("unavailable")
        return ShellResult.completed(ROOT_UID, report.getInt("exit_code"), output.removePrefix(prefix),
            report.optBoolean("truncated"), command.outputBytes)
    }

    private fun observeSu(su: String, script: String, stdin: String?, outputBytes: Int, deadline: Long, active: () -> Boolean): ShellResult {
        if (!active() || SystemClock.elapsedRealtime() >= deadline) return ShellResult("cancelled")
        val child = try {
            ProcessBuilder(su, "-c", script).directory(File("/")).redirectErrorStream(true).start()
        } catch (_: Exception) { return ShellResult("unavailable") }
        try {
            supplyStdin(child, stdin)
            // Allow space for the private UID verification marker before the public output budget.
            val captured = ByteArrayOutputStream()
            val buffer = ByteArray(2048)
            var truncated = false
            while (active()) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                val pending = child.inputStream.available()
                if (pending > 0) {
                    val read = child.inputStream.read(buffer, 0, minOf(pending, buffer.size))
                    if (read > 0) {
                        val retained = minOf(read, outputBytes - captured.size())
                        captured.write(buffer, 0, retained)
                        truncated = truncated || retained < read
                        continue
                    }
                }
                if (child.waitFor(minOf(remaining, 20), TimeUnit.MILLISECONDS) && child.inputStream.available() == 0) {
                    if (!active() || SystemClock.elapsedRealtime() >= deadline) return ShellResult("unknown")
                    return ShellResult("completed", org.json.JSONObject().put("exit_code", child.exitValue())
                        .put("output", captured.toString("UTF-8")).put("truncated", truncated))
                }
            }
            return ShellResult("unknown")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return ShellResult("unknown")
        } catch (_: Exception) {
            return ShellResult("unknown")
        } finally {
            if (child.isAlive) runCatching { child.destroyForcibly() }
            runCatching { child.inputStream.close() }
            runCatching { child.errorStream.close() }
            if (stdin == null) runCatching { child.outputStream.close() }
        }
    }
}
