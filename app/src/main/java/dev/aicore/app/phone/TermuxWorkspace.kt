package dev.aicore.app.phone

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

/** Receives only an explicit, one-shot result capability issued for the current check. */
class TermuxWorkspaceResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { TermuxWorkspace.receive(intent) }
}

internal object TermuxWorkspace {
    const val permission = "com.termux.permission.RUN_COMMAND"
    const val directory = "/data/data/com.termux/files/home"
    private data class Check(val owner: Context, val uri: Uri, val reply: PendingIntent, val finish: (String, String) -> Unit)
    private var active: Check? = null
    private val main = Handler(Looper.getMainLooper())

    fun available(context: Context) = context.packageManager.getLaunchIntentForPackage("com.termux") != null
    fun permitted(context: Context) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun check(context: Context, deadline: Long, finish: (String, String) -> Unit) {
        if (active != null) { finish("unavailable", "Another Termux check is in progress."); return }
        if (!available(context)) { finish("unavailable", "Termux is unavailable."); return }
        if (!permitted(context)) { finish("needs_user", "Enable Termux workspace access before starting a session."); return }
        val uri = Uri.parse("rc://workspace/${UUID.randomUUID()}")
        val reply = PendingIntent.getBroadcast(context, 0, Intent(context, TermuxWorkspaceResult::class.java).setData(uri),
            PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        val check = Check(context, uri, reply, finish)
        active = check
        val command = Intent("com.termux.RUN_COMMAND").setClassName("com.termux", "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "/system/bin/pwd")
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", directory)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", reply)
        if (SystemClock.elapsedRealtime() >= deadline) { end(check, "cancelled", "The Termux check expired before starting."); return }
        try {
            if (context.startService(command) == null) { end(check, "unavailable", "Termux command service unavailable."); return }
        } catch (_: RuntimeException) { end(check, "failed", "Termux could not start the workspace check."); return }
        main.postDelayed({
            if (active === check) end(check, "unknown", "No result came back from Termux. The command outcome is unknown.")
        }, check, (deadline - SystemClock.elapsedRealtime()).coerceIn(0L, 30000L))
    }

    fun receive(intent: Intent) {
        val check = active ?: return
        if (intent.data != check.uri) return
        val data = intent.getBundleExtra("result")
        if (data == null || !data.containsKey("err") ||
            (data.getInt("err") == android.app.Activity.RESULT_OK && !data.containsKey("exitCode"))) {
            end(check, "unknown", "Termux returned an incomplete result. The command outcome is unknown.")
        } else if (data.getInt("err") == android.app.Activity.RESULT_OK && data.getInt("exitCode", -1) == 0 &&
            data.getString("stdout")?.trimEnd('\r', '\n') == directory) {
            end(check, "completed", "Termux verified its working directory as $directory.")
        } else end(check, "failed", "Termux could not verify the directory. Check that allow-external-apps is enabled in Termux.")
    }

    private fun end(check: Check, outcome: String, message: String) {
        if (active !== check) return
        cancel(check.owner); check.finish(outcome, message)
    }
    fun cancel(owner: Context) {
        val check = active ?: return
        if (check.owner !== owner) return
        main.removeCallbacksAndMessages(check)
        check.reply.cancel()
        active = null
    }
}
