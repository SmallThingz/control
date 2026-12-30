package dev.aicore.app.phone

import dev.aicore.app.R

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
import android.util.Log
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

internal fun <T> dispatchTermuxRunCommandService(
    sdkInt: Int,
    startForegroundService: () -> T,
    startService: () -> T,
): T = if (sdkInt >= Build.VERSION_CODES.O) startForegroundService() else startService()

private fun Context.startTermuxRunCommandService(intent: Intent): ComponentName? =
    dispatchTermuxRunCommandService(
        Build.VERSION.SDK_INT,
        startForegroundService = { startForegroundService(intent) },
        startService = { startService(intent) },
    )

internal enum class TermuxReadinessPhase {
    BUSY,
    ACCESS_UNAVAILABLE,
    PERMISSION_REQUIRED,
    EXPIRED_BEFORE_LAUNCH,
    SERVICE_NOT_STARTED,
    SERVICE_PERMISSION_DENIED,
    SERVICE_STATE_REJECTED,
    SERVICE_START_FAILED,
    CALLBACK_TIMEOUT,
    CALLBACK_LATE,
    CALLBACK_MALFORMED,
    TERMUX_INTERNAL_ERROR,
    CALLBACK_RECEIVED,
    PWD_EXIT_NONZERO,
    CWD_OWNER_ALIAS,
    CWD_OTHER,
    VERIFIED,
}

internal fun termuxReadinessCallbackPhase(error: Int?, exitCode: Int?) = when {
    error == null -> TermuxReadinessPhase.CALLBACK_MALFORMED
    error != android.app.Activity.RESULT_OK -> TermuxReadinessPhase.TERMUX_INTERNAL_ERROR
    exitCode == null || exitCode < 0 -> TermuxReadinessPhase.CALLBACK_MALFORMED
    else -> TermuxReadinessPhase.CALLBACK_RECEIVED
}

internal fun termuxHomeForUser(user: Int): String =
    if (user == 0) TermuxWorkspace.directory else "/data/user/$user/com.termux/files/home"

internal fun termuxReadinessCwdPhase(exitCode: Int?, output: String?, user: Int = 0): TermuxReadinessPhase {
    if (exitCode == null || exitCode < 0) return TermuxReadinessPhase.CALLBACK_MALFORMED
    if (exitCode != 0) return TermuxReadinessPhase.PWD_EXIT_NONZERO
    if (output == null) return TermuxReadinessPhase.CALLBACK_MALFORMED
    return when (output.trimEnd('\r', '\n')) {
        termuxHomeForUser(user) -> TermuxReadinessPhase.VERIFIED
        "/data/user/0/com.termux/files/home" -> if (user == 0) TermuxReadinessPhase.CWD_OWNER_ALIAS else TermuxReadinessPhase.CWD_OTHER
        else -> TermuxReadinessPhase.CWD_OTHER
    }
}

internal object TermuxWorkspace {
    const val permission = "com.termux.permission.RUN_COMMAND"
    const val directory = "/data/data/com.termux/files/home"
    private const val packageName = "com.termux"
    private data class Check(val owner: Context, val uri: Uri, val reply: PendingIntent, val deadline: Long,
        val finish: (String, Bundle?, TermuxReadinessPhase) -> Unit)
    private var active: Check? = null
    private val main = Handler(Looper.getMainLooper())

    private fun available(context: Context) = context.packageManager.getLaunchIntentForPackage(packageName) != null

    fun installation(context: Context): TermuxInstallation {
        val application = try {
            if (available(context)) return TermuxInstallation.READY
            context.packageManager.getApplicationInfo(packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return TermuxInstallation.NOT_FOUND
        } catch (_: RuntimeException) {
            // A failed PackageManager observation is not an uninstall.
            return TermuxInstallation.UNKNOWN
        }
        return when {
            application.flags and ApplicationInfo.FLAG_INSTALLED == 0 -> TermuxInstallation.NOT_FOUND
            !application.enabled -> TermuxInstallation.DISABLED
            else -> TermuxInstallation.NO_LAUNCH_ACTIVITY
        }
    }

    fun permitted(context: Context) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Static admission only. Termux's private allow-external-apps setting needs a real callback probe. */
    fun accessState(context: Context): String {
        when (installation(context)) {
            TermuxInstallation.UNKNOWN -> return "unknown"
            TermuxInstallation.READY -> Unit
            else -> return "unavailable"
        }
        if (!permitted(context)) return "permission_required"
        val service = try {
            context.packageManager.getServiceInfo(ComponentName(packageName, "com.termux.app.RunCommandService"), 0)
        } catch (_: PackageManager.NameNotFoundException) { return "unavailable" }
        catch (_: RuntimeException) { return "unknown" }
        if (!service.enabled || !service.applicationInfo.enabled || !service.exported) return "unavailable"
        val required = service.permission
        if (!required.isNullOrEmpty() && context.checkSelfPermission(required) != PackageManager.PERMISSION_GRANTED) {
            return "permission_required"
        }
        return "probe_required"
    }

    /** Confirms permission, service/config admission and a returned command result. */
    fun probe(context: Context, deadline: Long, finish: (String, String) -> Unit) =
        checkWithPhase(context, deadline, localized = true) { outcome, message, phase ->
            Log.i("ControlTermuxProbe", phase.name.lowercase())
            finish(outcome, message)
        }

    fun check(context: Context, deadline: Long, finish: (String, String) -> Unit) =
        checkWithPhase(context, deadline) { outcome, message, _ -> finish(outcome, message) }

    private fun checkWithPhase(context: Context, deadline: Long, localized: Boolean = false,
        finish: (String, String, TermuxReadinessPhase) -> Unit) {
        fun message(resource: Int, diagnostic: String, vararg args: Any): String =
            if (localized) context.getString(resource, *args) else diagnostic
        val user = android.os.Process.myUid() / 100000
        val directory = termuxHomeForUser(user)
        val command = ShellCommand("/system/bin/pwd", emptyList(), directory)
        run(context, command, deadline) { outcome, data, observed ->
            val phase = if (outcome == "completed")
                termuxReadinessCwdPhase(data?.getInt("exitCode", -1), data?.getString("stdout"), user) else observed
            when {
                phase == TermuxReadinessPhase.VERIFIED ->
                    finish("completed", message(R.string.rc_diag_termux_verified, "Termux verified its working directory as $directory.", directory), phase)
                outcome == "completed" -> finish("failed", message(R.string.rc_diag_termux_unverified, "Termux could not verify its working directory."), phase)
                outcome == "unknown" -> finish(outcome, message(R.string.rc_diag_termux_unknown, "No complete result came back from Termux. The command outcome is unknown."), phase)
                outcome == "needs_user" -> finish(outcome, message(R.string.rc_diag_termux_enable, "Enable Termux workspace access before starting a session."), phase)
                outcome == "cancelled" -> finish(outcome, message(R.string.rc_diag_termux_expired, "The Termux check expired before starting."), phase)
                else -> finish(outcome, message(R.string.rc_diag_termux_failed, "Termux could not start the workspace check."), phase)
            }
        }
    }

    fun shellIdentity(context: Context): Int? = runCatching {
        context.packageManager.getApplicationInfo(packageName, 0).uid
    }.getOrNull()

    /** Distinguish a definite package removal from an unavailable identity observation. */
    fun observeShellIdentity(context: Context): Int? = try {
        context.packageManager.getApplicationInfo(packageName, 0).uid
    } catch (_: PackageManager.NameNotFoundException) { null }

    fun runShell(context: Context, command: ShellCommand, uid: Int, deadline: Long, finish: (ShellResult) -> Unit) {
        if (shellIdentity(context) != uid) { finish(ShellResult("unavailable")); return }
        run(context, command, deadline) { outcome, data, _ ->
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

    private fun run(context: Context, command: ShellCommand, deadline: Long,
        finish: (String, Bundle?, TermuxReadinessPhase) -> Unit) {
        if (active != null) {
            finish("unavailable", null, TermuxReadinessPhase.BUSY)
            return
        }
        // Every dispatch must have a positive, current observation; unknown is not permission.
        when (accessState(context)) {
            "probe_required" -> Unit
            "permission_required" -> {
                finish("needs_user", null, TermuxReadinessPhase.PERMISSION_REQUIRED)
                return
            }
            else -> {
                finish("unavailable", null, TermuxReadinessPhase.ACCESS_UNAVAILABLE)
                return
            }
        }
        val uri = Uri.parse("rc://workspace/${UUID.randomUUID()}")
        val reply = PendingIntent.getBroadcast(context, 0, Intent(context, TermuxWorkspaceResult::class.java).setData(uri),
            PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        val check = Check(context, uri, reply, command.observationDeadline(deadline), finish)
        active = check
        val intent = backgroundCommand(command).putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", reply)
        if (SystemClock.elapsedRealtime() >= check.deadline) {
            end(check, "cancelled", TermuxReadinessPhase.EXPIRED_BEFORE_LAUNCH)
            return
        }
        try {
            if (context.startTermuxRunCommandService(intent) == null) {
                end(check, "unavailable", TermuxReadinessPhase.SERVICE_NOT_STARTED)
                return
            }
        } catch (_: SecurityException) {
            end(check, "unavailable", TermuxReadinessPhase.SERVICE_PERMISSION_DENIED)
            return
        } catch (_: IllegalStateException) {
            end(check, "unavailable", TermuxReadinessPhase.SERVICE_STATE_REJECTED)
            return
        } catch (_: RuntimeException) {
            end(check, "unknown", TermuxReadinessPhase.SERVICE_START_FAILED)
            return
        }
        main.postDelayed({
            if (active === check) end(check, "unknown", TermuxReadinessPhase.CALLBACK_TIMEOUT)
        }, check, (check.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    /** Persistent worker results arrive on the authenticated phone-local socket. */
    fun launchProcess(context: Context, helper: String, uid: Int, configuration: ByteArray): ProcessStartFailure? {
        if (accessState(context) != "probe_required" || shellIdentity(context) != uid) {
            return ProcessStartFailure.EXECUTION_AUTHORIZATION_UNAVAILABLE
        }
        val command = ShellCommand(helper, emptyList(), directory, stdin = configuration.toString(Charsets.UTF_8))
        return termuxWorkerServiceStartFailure { context.startTermuxRunCommandService(backgroundCommand(command)) != null }
    }

    /** Dispatch only. Browser Apps runs in its own process and does not await a workspace reply. */
    fun startBrowserBackend(context: Context, command: ShellCommand): Boolean = try {
        accessState(context) == "probe_required" &&
            context.startTermuxRunCommandService(backgroundCommand(command)) != null
    } catch (_: RuntimeException) {
        false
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
        if (SystemClock.elapsedRealtime() >= check.deadline) {
            end(check, "unknown", TermuxReadinessPhase.CALLBACK_LATE)
            return
        }
        val data = intent.getBundleExtra("result")
        val phase = termuxReadinessCallbackPhase(data?.getInt("err", Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE },
            data?.getInt("exitCode", -1))
        if (phase == TermuxReadinessPhase.CALLBACK_RECEIVED) end(check, "completed", phase, data)
        else end(check, "unknown", phase)
    }

    private fun end(check: Check, outcome: String, phase: TermuxReadinessPhase, data: Bundle? = null) {
        if (active !== check) return
        cancel(check.owner)
        check.finish(outcome, data, phase)
    }
    fun cancel(owner: Context) {
        val check = active ?: return
        if (check.owner !== owner) return
        main.removeCallbacksAndMessages(check)
        check.reply.cancel()
        active = null
    }
}
