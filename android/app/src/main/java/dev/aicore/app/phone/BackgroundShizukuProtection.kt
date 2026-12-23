package dev.aicore.app.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock

/** Owns an independent Shizuku connection for one selected, acknowledged background session. */
internal class BackgroundShizukuProtection(
    private val context: Context,
    private val lease: BackgroundSessionProtection.Lease<PhoneSession>,
    private val uid: Int,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val execution = PhoneExecution.backgroundProtection(context)
    @Volatile private var closed = false

    fun matches(lease: BackgroundSessionProtection.Lease<PhoneSession>?, uid: Int?) =
        this.lease === lease && this.uid == uid

    fun start() {
        val owner = Process.myUid()
        val packages = context.packageManager.getPackagesForUid(owner)
        if (packages?.singleOrNull() != context.packageName) return
        // Android encodes the user in the high part of each application UID.
        val user = (owner / 100_000).toString()
        val status = backgroundDozeLimitCommand(owner % 100_000)
        BackgroundDozeRenewal(
            active = { !closed && lease.isActive() },
            authorization = { execution.processAuthorization("shizuku", uid) },
            readLimit = { approved, done ->
                runShell(ShellCommand("/system/bin/sh", listOf("-c", status), "/"), approved) {
                    done(it?.let(::backgroundDozeLimit))
                }
            },
            applyLease = { duration, approved, done ->
                runShell(ShellCommand("/system/bin/cmd",
                    listOf("deviceidle", "tempwhitelist", "-u", user, "-d", duration.toString(), context.packageName), "/"),
                    approved) { done(it != null) }
            },
            schedule = { delay, work -> main.postDelayed({ work() }, this, delay) },
        ).renew()
    }

    private fun runShell(command: ShellCommand, approved: () -> Boolean, done: (String?) -> Unit) {
        execution.runBackgroundShizuku(command, uid, SystemClock.elapsedRealtime() + 4_000L, approved) { result ->
            val report = result.report
            done(if (result.outcome == "completed" && report != null && report.optInt("uid", -1) == uid &&
                report.optInt("exit_code", -1) == 0 && !report.optBoolean("truncated")) report.optString("output") else null)
        }
    }

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(this)
        execution.close()
        // The platform owns the bounded expiry. Removing the entry could revoke another source's exemption.
    }
}
