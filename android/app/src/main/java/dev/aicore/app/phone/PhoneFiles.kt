package dev.aicore.app.phone

import android.content.Context
import java.io.File
import org.json.JSONObject
import org.json.JSONTokener

/** Private stdin/result framing for the immutable APK helper. */
internal object PhoneFiles {
    const val inputBytes = 256 * 1024
    const val outputBytes = 32 * 1024

    fun command(context: Context, target: String, uid: Int, file: JSONObject, deadline: Long,
        binaryTransfer: Boolean, route: PhoneFileRoute? = null, scratch: ControlFileScratch? = null): ShellCommand? {
        val helper = File(context.applicationInfo.nativeLibraryDir, "librc_files.so")
        if (!helper.isFile || !helper.canExecute()) return null
        val workingDirectory = if (target == "termux")
            route?.root ?: termuxHomeForUser(uid / 100000) else "/"
        val input = JSONObject().put("uid", uid).put("deadline", deadline).put("file", file)
            .apply { if (route != null) put("file_route", route.helperJson().apply { if (scratch != null) put("scratch", scratch.frame()) }) }.toString()
        if (input.toByteArray(Charsets.UTF_8).size > inputBytes) return null
        return ShellCommand(helper.absolutePath, emptyList(), workingDirectory, stdin = input, binaryTransfer = binaryTransfer)
    }

    fun receipt(result: ShellResult, uid: Int): ShellResult {
        if (result.outcome != "completed") return result
        val observed = result.report ?: return ShellResult("unknown")
        if (observed.optBoolean("truncated")) return ShellResult("unknown")
        if (observed.optInt("exit_code", -1) != 0) return ShellResult("unknown")
        val parsed = runCatching {
            val stream = JSONTokener(observed.getString("output"))
            val value = stream.nextValue() as? JSONObject
            value.takeIf { stream.nextClean() == '\u0000' }
        }.getOrNull()
        if (parsed == null || parsed.opt("uid") != uid) return ShellResult("unknown")
        return ShellResult("completed", parsed)
    }
}
