package dev.aicore.app.phone

import android.content.Context
import dev.aicore.app.R
import java.io.File
import java.io.ByteArrayOutputStream
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Ordinary app-authorized su only; never a Shizuku or ADB transport. */
internal object RootShell {
    @Volatile private var verifiedSu: String? = null

    /** Process-local proof from an observed UID-0 check, never an installed-su or preference guess. */
    internal fun verifiedExecutable(): String? = verifiedSu
    internal fun invalidateVerifiedAccess() { verifiedSu = null }

    enum class Identity { VERIFIED, UNAVAILABLE, UNVERIFIED }

    enum class Failure(val message: String, val messageResource: Int) {
        MISSING_EXECUTABLE("Root command is unavailable. Check your existing root setup.", R.string.rc_diag_root_missing),
        LAUNCH_FAILED("Root check could not start. Check your root setup and try again.", R.string.rc_diag_root_launch),
        TIMED_OUT("Root check timed out. Check this app's access in your root manager, then retry.", R.string.rc_diag_root_timeout),
        CANCELLED("Root check was interrupted. Return to control and try again.", R.string.rc_diag_root_interrupted),
        NONZERO_EXIT("Root command did not complete successfully. Check your root setup.", R.string.rc_diag_root_failed),
        UNEXPECTED_IDENTITY("Root command did not confirm UID 0. Check your root setup.", R.string.rc_diag_root_identity),
        OBSERVATION_FAILED("Root check result could not be read. Try again.", R.string.rc_diag_root_unreadable)
    }

    data class Verification(val identity: Identity, val failure: Failure? = null) {
        init { require((identity == Identity.VERIFIED) == (failure == null)) }
        val message: String get() = failure?.message ?: "Root access verified"
        fun displayMessage(context: Context): String = context.getString(failure?.messageResource ?: R.string.rc_diag_root_verified)
    }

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

    fun identify(deadline: Long, active: () -> Boolean): Verification {
        val su = executable() ?: run {
            invalidateVerifiedAccess()
            return Verification(Identity.UNAVAILABLE, Failure.MISSING_EXECUTABLE)
        }
        val result = ShellResult.observe(ShellCommand(su, listOf("-c", "cd / && /system/bin/id -u && /system/bin/pwd -P"), "/"),
            ROOT_UID, deadline, active = active)
        return verification(result).also {
            verifiedSu = su.takeIf { _ -> it.identity == Identity.VERIFIED && active() }
        }
    }

    internal fun verification(result: ShellResult): Verification {
        val report = result.report
        val identity = if (result.outcome in setOf("failed", "unavailable", "cancelled")) Identity.UNAVAILABLE else Identity.UNVERIFIED
        val failure = when (result.observationFailure) {
            ShellObservationFailure.LAUNCH -> Failure.LAUNCH_FAILED
            ShellObservationFailure.CANCELLED -> Failure.CANCELLED
            ShellObservationFailure.TIMED_OUT -> Failure.TIMED_OUT
            ShellObservationFailure.OBSERVATION -> Failure.OBSERVATION_FAILED
            null -> when {
                result.outcome != "completed" || report == null -> Failure.OBSERVATION_FAILED
                report.optInt("exit_code", -1) != 0 -> Failure.NONZERO_EXIT
                report.optString("output").trimEnd('\r', '\n') != "0\n/" -> Failure.UNEXPECTED_IDENTITY
                else -> return Verification(Identity.VERIFIED)
            }
        }
        return Verification(identity, failure)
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
            ProcessBuilder(su, "-c", script).externalChildEnvironment()
                .directory(File("/")).redirectErrorStream(true).start()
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
