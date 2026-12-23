package dev.aicore.app.phone

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Exact executable, arguments and working directory approved for one command. */
internal data class ShellCommand(val executable: String, val argv: List<String>, val cwd: String,
    val stdin: String? = null, val binaryTransfer: Boolean = false) {
    val outputBytes: Int get() = if (stdin == null) 2048 else PhoneFiles.outputBytes
    fun observationDeadline(deadline: Long, now: Long = SystemClock.elapsedRealtime()): Long =
        if (binaryTransfer) deadline else minOf(deadline, now + shellObservationMillis)

    init {
        require(!binaryTransfer || stdin != null)
        require(stdin == null || stdin.toByteArray(Charsets.UTF_8).size <= PhoneFiles.inputBytes)
        require(executable.startsWith('/') && cwd.startsWith('/') && argv.size <= 64)
        require(arguments().all(::validText) && validText(cwd))
        require(arguments().sumOf { it.toByteArray().size } + cwd.toByteArray().size <= 12_288)
    }

    fun arguments(): List<String> = listOf(executable) + argv

    fun json() = JSONObject().put("executable", executable).put("argv", JSONArray(argv)).put("cwd", cwd)

    fun review(uid: Int, useTermux: Boolean = false): String = buildString {
        when {
            uid == ROOT_UID -> append("Run once with full root privileges (UID 0) and share the observed output.")
            useTermux -> append("Send one command to Termux as UID ").append(uid).append(" and share the observed output.")
            else -> append("Run once as UID ").append(uid).append(" and share the observed output.")
        }
        append("\n\nExecutable ").append(display(executable))
        append("\nWorking directory ").append(display(cwd)).append("\nArguments [")
        argv.forEachIndexed { index, argument ->
            if (index != 0) append(',')
            append("\n  ").append(display(argument))
        }
        if (argv.isNotEmpty()) append('\n')
        append(']')
        if (useTermux) append("\n\nTermux resolves paths and can prepare a permitted working directory.")
    }

    companion object {
        private fun validText(value: String) = value.codePoints().noneMatch { it == 0 || it in 0xd800..0xdfff }

        fun parse(json: JSONObject): ShellCommand {
            require(json.keys().asSequence().toSet() == setOf("executable", "argv", "cwd"))
            require(json.opt("executable") is String && json.opt("cwd") is String)
            val args = json.getJSONArray("argv")
            require(args.length() <= 64)
            return ShellCommand(json.getString("executable"), List(args.length()) { index ->
                (args.get(index) as? String) ?: throw IllegalArgumentException("Expected an argument string")
            }, json.getString("cwd"))
        }

        private fun display(value: String) = buildString {
            append('"')
            for (character in value) {
                when (character) {
                    '"', '\\' -> append('\\').append(character)
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (character.isISOControl() || character == '\u2028' || character == '\u2029' ||
                        Character.getType(character) == Character.FORMAT.toInt()) {
                        append("\\u").append(character.code.toString(16).padStart(4, '0'))
                    } else append(character)
                }
            }
            append('"')
        }
    }
}

internal enum class ShellObservationFailure { LAUNCH, CANCELLED, TIMED_OUT, OBSERVATION }

internal class ShellResult(val outcome: String, val report: JSONObject? = null,
    val observationFailure: ShellObservationFailure? = null) {
    companion object {
        fun completed(uid: Int, exit: Int, observed: String, truncated: Boolean,
            outputBytes: Int = 2048): ShellResult {
            val bytes = observed.toByteArray(Charsets.UTF_8)
            var size = minOf(bytes.size, outputBytes)
            // Retain complete UTF-8 characters within the response byte budget.
            while (size < bytes.size && (bytes[size].toInt() and 0xc0) == 0x80) size--
            val report = JSONObject().put("uid", uid).put("exit_code", exit)
                .put("output", String(bytes, 0, size, Charsets.UTF_8))
                .put("truncated", truncated || size < bytes.size)
            return ShellResult("completed", report)
        }

        fun observe(
            command: ShellCommand, uid: Int, deadline: Long, appOrigin: Boolean = true, active: () -> Boolean,
        ): ShellResult {
            if (!active()) return ShellResult("cancelled", observationFailure = ShellObservationFailure.CANCELLED)
            if (SystemClock.elapsedRealtime() >= deadline) return ShellResult("cancelled", observationFailure = ShellObservationFailure.TIMED_OUT)
            val child = try {
                ProcessBuilder(command.arguments()).externalChildEnvironment(appOrigin)
                    .directory(File(command.cwd)).redirectErrorStream(true).start()
            } catch (_: IOException) {
                return ShellResult("failed", observationFailure = ShellObservationFailure.LAUNCH)
            } catch (_: SecurityException) {
                return ShellResult("unavailable", observationFailure = ShellObservationFailure.LAUNCH)
            }
            try {
                supplyStdin(child, command.stdin)
                val outputBytes = command.outputBytes
                val stdout = child.inputStream
                val captured = ByteArrayOutputStream(outputBytes)
                val buffer = ByteArray(outputBytes)
                var truncated = false
                while (active()) {
                    val timeLeft = deadline - SystemClock.elapsedRealtime()
                    if (timeLeft <= 0) break
                    val pending = stdout.available()
                    if (pending > 0) {
                        val read = stdout.read(buffer, 0, minOf(pending, buffer.size))
                        if (read > 0) {
                            val retained = minOf(read, outputBytes - captured.size())
                            captured.write(buffer, 0, retained)
                            truncated = truncated || retained < read
                            continue
                        }
                    }
                    if (child.waitFor(minOf(timeLeft, 20), TimeUnit.MILLISECONDS) && stdout.available() == 0) {
                        if (!active()) return ShellResult("unknown", observationFailure = ShellObservationFailure.CANCELLED)
                        if (SystemClock.elapsedRealtime() >= deadline) return ShellResult("unknown", observationFailure = ShellObservationFailure.TIMED_OUT)
                        return completed(uid, child.exitValue(), captured.toString("UTF-8"), truncated, outputBytes)
                    }
                }
                return ShellResult("unknown", observationFailure = if (active()) ShellObservationFailure.TIMED_OUT else ShellObservationFailure.CANCELLED)
            } catch (_: IOException) {
                return ShellResult("unknown", observationFailure = ShellObservationFailure.OBSERVATION)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return ShellResult("unknown", observationFailure = ShellObservationFailure.CANCELLED)
            } finally {
                if (child.isAlive) runCatching { child.destroyForcibly() }
                runCatching { child.inputStream.close() }
                runCatching { child.errorStream.close() }
                if (command.stdin == null) runCatching { child.outputStream.close() }
            }
        }
    }
}

/** Write on a separate thread so a full pipe cannot block deadline and permission checks. */
internal fun supplyStdin(process: java.lang.Process, input: String?) {
    if (input == null) {
        process.outputStream.close()
        return
    }
    Thread({
        runCatching { process.outputStream.use { it.write(input.toByteArray(Charsets.UTF_8)) } }
    }, "rc-file-stdin").apply { isDaemon = true }.start()
}
