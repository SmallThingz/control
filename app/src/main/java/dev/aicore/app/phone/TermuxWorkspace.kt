package dev.aicore.app.phone

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

/** Receives only an explicit, one-shot result capability issued for the current check. */
class TermuxWorkspaceResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { TermuxWorkspace.receive(intent) }
}

internal fun combineTermuxOutput(stdout: String, stderr: String): String =
    if (stdout.isEmpty() || stderr.isEmpty() || stdout.endsWith('\n')) stdout + stderr else "$stdout\n$stderr"

internal fun termuxWorkerServiceStartFailure(startService: () -> Boolean): ProcessStartFailure? = try {
    ProcessStartFailure.TERMUX_SERVICE_NOT_STARTED.takeUnless { startService() }
} catch (_: SecurityException) {
    ProcessStartFailure.TERMUX_SERVICE_PERMISSION_DENIED
} catch (_: IllegalStateException) {
    ProcessStartFailure.TERMUX_SERVICE_STATE_REJECTED
} catch (_: RuntimeException) {
    ProcessStartFailure.TERMUX_SERVICE_START_FAILED
}

internal object TermuxWorkspace {
    const val permission = "com.termux.permission.RUN_COMMAND"
    const val directory = "/data/data/com.termux/files/home"
    private const val packageName = "com.termux"
    private data class Check(val owner: Context, val uri: Uri, val reply: PendingIntent, val deadline: Long,
        val finish: (String, Bundle?) -> Unit)
    private var active: Check? = null
    private val main = Handler(Looper.getMainLooper())

    private fun available(context: Context) = context.packageManager.getLaunchIntentForPackage(packageName) != null

    fun installation(context: Context): TermuxInstallation {
        if (available(context)) return TermuxInstallation.READY
        val application = try { context.packageManager.getApplicationInfo(packageName, 0) }
        catch (_: PackageManager.NameNotFoundException) { return TermuxInstallation.NOT_FOUND }
        return when {
            application.flags and ApplicationInfo.FLAG_INSTALLED == 0 -> TermuxInstallation.NOT_FOUND
            !application.enabled -> TermuxInstallation.DISABLED
            else -> TermuxInstallation.NO_LAUNCH_ACTIVITY
        }
    }

    fun permitted(context: Context) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Static admission only. Termux's private allow-external-apps setting needs a real callback probe. */
    fun accessState(context: Context): String {
        if (installation(context) != TermuxInstallation.READY) return "unavailable"
        if (!permitted(context)) return "permission_required"
        val service = try {
            context.packageManager.getServiceInfo(ComponentName(packageName, "com.termux.app.RunCommandService"), 0)
        } catch (_: PackageManager.NameNotFoundException) { return "unavailable" }
        if (!service.enabled || !service.applicationInfo.enabled || !service.exported) return "unavailable"
        val required = service.permission
        if (!required.isNullOrEmpty() && context.checkSelfPermission(required) != PackageManager.PERMISSION_GRANTED) {
            return "permission_required"
        }
        return "probe_required"
    }

    /** Confirms permission, service/config admission and a returned command result; never infers success from installation. */
    fun probe(context: Context, deadline: Long, finish: (String, String) -> Unit) = check(context, deadline, finish)

    fun check(context: Context, deadline: Long, finish: (String, String) -> Unit) {
        val command = ShellCommand("/system/bin/pwd", emptyList(), directory)
        run(context, command, deadline) { outcome, data ->
            when {
                outcome == "completed" && data != null && data.getInt("exitCode", -1) == 0 &&
                    data.getString("stdout")?.trimEnd('\r', '\n') == directory ->
                    finish("completed", "Termux verified its working directory as $directory.")
                outcome == "completed" -> finish("failed", "Termux could not verify its working directory.")
                outcome == "unknown" -> finish(outcome, "No complete result came back from Termux. The command outcome is unknown.")
                outcome == "needs_user" -> finish(outcome, "Enable Termux workspace access before starting a session.")
                outcome == "cancelled" -> finish(outcome, "The Termux check expired before starting.")
                else -> finish(outcome, "Termux could not start the workspace check.")
            }
        }
    }

    fun shellIdentity(context: Context): Int? = runCatching {
        context.packageManager.getApplicationInfo(packageName, 0).uid
    }.getOrNull()

    fun runShell(context: Context, command: ShellCommand, uid: Int, deadline: Long, finish: (ShellResult) -> Unit) {
        if (shellIdentity(context) != uid) { finish(ShellResult("unavailable")); return }
        run(context, command, deadline) { outcome, data ->
            if (outcome != "completed" || data == null) {
                finish(ShellResult(outcome))
                return@run
            }
            val stdout = data.getString("stdout").orEmpty()
            val stderr = data.getString("stderr").orEmpty()
            val output = combineTermuxOutput(stdout, stderr)
            val truncated = (data.getString("stdout_original_length")?.toIntOrNull() ?: 0) > stdout.length ||
                (data.getString("stderr_original_length")?.toIntOrNull() ?: 0) > stderr.length
            finish(ShellResult.completed(uid, data.getInt("exitCode"), output, truncated, command.outputBytes))
        }
    }

    private fun run(context: Context, command: ShellCommand, deadline: Long, finish: (String, Bundle?) -> Unit) {
        if (active != null || !available(context)) { finish("unavailable", null); return }
        when (accessState(context)) {
            "permission_required" -> { finish("needs_user", null); return }
            "unavailable" -> { finish("unavailable", null); return }
        }
        val uri = Uri.parse("rc://workspace/${UUID.randomUUID()}")
        val reply = PendingIntent.getBroadcast(context, 0, Intent(context, TermuxWorkspaceResult::class.java).setData(uri),
            PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        val check = Check(context, uri, reply, command.observationDeadline(deadline), finish)
        active = check
        val intent = backgroundCommand(command).putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", reply)
        if (SystemClock.elapsedRealtime() >= check.deadline) { end(check, "cancelled"); return }
        try {
            if (context.startService(intent) == null) { end(check, "unavailable"); return }
        } catch (_: SecurityException) {
            end(check, "unavailable"); return
        } catch (_: IllegalStateException) {
            end(check, "unavailable"); return
        } catch (_: RuntimeException) {
            end(check, "unknown"); return
        }
        main.postDelayed({
            if (active === check) end(check, "unknown")
        }, check, (check.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    /** Persistent worker results arrive on the authenticated phone-local socket. */
    fun launchProcess(context: Context, helper: String, uid: Int, configuration: ByteArray): ProcessStartFailure? {
        if (accessState(context) != "probe_required" || shellIdentity(context) != uid) {
            return ProcessStartFailure.EXECUTION_AUTHORIZATION_UNAVAILABLE
        }
        val command = ShellCommand(helper, emptyList(), directory, stdin = configuration.toString(Charsets.UTF_8))
        return termuxWorkerServiceStartFailure { context.startService(backgroundCommand(command)) != null }
    }

    private fun backgroundCommand(command: ShellCommand): Intent =
        Intent("com.termux.RUN_COMMAND").setClassName(packageName, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", command.executable)
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", command.argv.toTypedArray())
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", command.cwd)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .apply {
                command.stdin?.let {
                    putExtra("com.termux.RUN_COMMAND_STDIN", it)
                    // Termux owns its service-wide diagnostics.
                    putExtra("com.termux.RUN_COMMAND_BACKGROUND_CUSTOM_LOG_LEVEL", "0")
                }
            }

    fun receive(intent: Intent) {
        val check = active ?: return
        if (intent.data != check.uri) return
        if (SystemClock.elapsedRealtime() >= check.deadline) { end(check, "unknown"); return }
        val data = intent.getBundleExtra("result")
        if (data != null && data.getInt("err", Int.MIN_VALUE) == android.app.Activity.RESULT_OK && data.getInt("exitCode", -1) >= 0) {
            end(check, "completed", data)
        } else end(check, "unknown")
    }

    private fun end(check: Check, outcome: String, data: Bundle? = null) {
        if (active !== check) return
        cancel(check.owner); check.finish(outcome, data)
    }
    fun cancel(owner: Context) {
        val check = active ?: return
        if (check.owner !== owner) return
        main.removeCallbacksAndMessages(check)
        check.reply.cancel()
        active = null
    }
}
