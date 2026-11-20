package dev.aicore.app.phone

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import androidx.annotation.Keep
import dev.aicore.app.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import rikka.shizuku.Shizuku

private const val descriptor = "dev.aicore.app.phone.Identity"
private const val identify = IBinder.FIRST_CALL_TRANSACTION
private const val executeShell = IBinder.FIRST_CALL_TRANSACTION + 1
private const val shellApprovalDescriptor = "dev.aicore.app.phone.ShellApproval"
private const val shellObservationMillis = 30_000L
private const val permissionRequest = 7315

private fun shellIdentity(directory: File, workspace: String): JSONObject {
    val child = ProcessBuilder("/system/bin/sh", "-c", "/system/bin/id -u && pwd -P")
        .directory(directory).redirectErrorStream(true).start()
    try {
        check(child.waitFor(3, TimeUnit.SECONDS) && child.exitValue() == 0)
        val lines = child.inputStream.bufferedReader().use { it.readLines() }
        check(lines.size == 2)
        val uid = lines.first().toInt()
        check(uid == Process.myUid())
        return JSONObject().put("uid", uid).put("workspace", workspace)
            .put("workspace_verified", lines.last() == directory.canonicalPath)
    } finally {
        if (child.isAlive) child.destroyForcibly()
        child.inputStream.close()
    }
}

@Keep
class PhoneIdentityService @Keep constructor(context: Context) : Binder() {
    private val owner = context.applicationInfo.uid
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.INTERFACE_TRANSACTION) { reply?.writeString(descriptor); return true }
        if (code == 16777115) {
            check(Binder.getCallingUid() in setOf(owner, 0, 2000))
            kotlin.system.exitProcess(0)
        }
        if (code != identify && code != executeShell) return super.onTransact(code, data, reply, flags)
        check(Binder.getCallingUid() == owner)
        data.enforceInterface(descriptor)
        if (code == executeShell) {
            val uid = Process.myUid()
            check(uid == data.readInt() && uid == ANDROID_SHELL_UID)
            val command = ShellCommand.parse(JSONObject(requireNotNull(data.readString())))
            val deadline = minOf(data.readLong(), SystemClock.elapsedRealtime() + shellObservationMillis)
            val approval = requireNotNull(data.readStrongBinder())
            require(data.dataAvail() == 0)
            var nextCheck = 0L
            val result = ShellResult.observe(command, uid, deadline) {
                val now = SystemClock.elapsedRealtime()
                if (now < nextCheck) true else {
                    nextCheck = now + 80
                    checkShellApproval(approval)
                }
            }
            reply?.writeNoException()
            reply?.writeString(result.outcome)
            reply?.writeString(result.report?.toString())
            return true
        }
        require(data.dataAvail() == 0)
        check(Process.myUid() == ANDROID_SHELL_UID)
        val result = shellIdentity(File("/"), "filesystem_root")
        reply?.writeNoException()
        reply?.writeString(result.toString())
        return true
    }
}

private fun checkShellApproval(approval: IBinder): Boolean = runCatching {
    val input = Parcel.obtain(); val reply = Parcel.obtain()
    try {
        input.writeInterfaceToken(shellApprovalDescriptor)
        check(approval.transact(IBinder.FIRST_CALL_TRANSACTION, input, reply, 0))
        reply.readException()
        reply.readInt() == 1
    } finally { input.recycle(); reply.recycle() }
}.getOrDefault(false)

internal class PhoneExecution(private val context: Context, private val changed: () -> Unit) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var closed = false
    private var denied = false
    private val received = Shizuku.OnBinderReceivedListener { denied = false; main.post { if (!closed) changed() } }
    private val dead = Shizuku.OnBinderDeadListener { denied = false; changed() }
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == permissionRequest) { denied = result != PackageManager.PERMISSION_GRANTED; changed() }
    }
    private val args = Shizuku.UserServiceArgs(ComponentName(context, PhoneIdentityService::class.java))
        .tag("${context.packageName}.identity-${Process.myUid()}").processNameSuffix("phone_identity")
        .version(BuildConfig.VERSION_CODE).daemon(false)
    private var active: ServiceConnection? = null
    private var shellRun: ShellRun? = null
    private var rootIdentity: AtomicBoolean? = null
    private var rootVerified = false

    fun rootState(): String = when {
        RootShell.executable() == null -> "unavailable"
        rootVerified -> "verified"
        else -> "unverified"
    }
    init {
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
    }
    fun shizukuState(): String {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            val application = try { context.packageManager.getApplicationInfo("moe.shizuku.privileged.api", 0) }
            catch (_: PackageManager.NameNotFoundException) { return "unavailable" }
            return when {
                application.flags and ApplicationInfo.FLAG_INSTALLED == 0 -> "unavailable"
                !application.enabled -> "disabled"
                else -> "stopped"
            }
        }
        return runCatching {
            when {
                Shizuku.isPreV11() || Shizuku.getVersion() < 13 -> "unsupported"
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "granted"
                denied || Shizuku.shouldShowRequestPermissionRationale() -> "denied"
                else -> "permission_required"
            }
        }.getOrDefault("stopped")
    }
    fun shizukuNeedsPermissionSettings(): Boolean = runCatching {
        Shizuku.shouldShowRequestPermissionRationale()
    }.getOrDefault(false)

    fun requestPermission() {
        check(shizukuState() in setOf("permission_required", "denied")) { "Start Shizuku and check its authorization settings." }
        check(!Shizuku.shouldShowRequestPermissionRationale()) { "Allow control in Shizuku's authorized apps." }
        Shizuku.requestPermission(permissionRequest)
    }
    fun status(): JSONObject {
        val dirs = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin") + System.getenv("PATH").orEmpty().split(':').filter { it.startsWith('/') }
        // External bridges understand the existing execution-status enum.
        val state = shizukuState().let { if (it == "disabled") "unavailable" else it }
        return JSONObject().put("app_uid", Process.myUid()).put("su_visible", dirs.any { File(it, "su").let { f -> f.isFile && f.canExecute() } })
            .put("shizuku_state", state).put("termux_installed", TermuxWorkspace.installation(context).installed)
            .put("termux_permitted", TermuxWorkspace.permitted(context))
    }
    fun identify(target: String, done: (JSONObject?) -> Unit) {
        if (target == "root") {
            if (closed || rootIdentity != null || shellRun != null || active != null) { done(null); return }
            val admission = AtomicBoolean(true)
            rootIdentity = admission
            rootVerified = false
            val deadline = SystemClock.elapsedRealtime() + 8_000
            worker.execute {
                val verified = RootShell.identify(deadline, admission::get)
                main.post {
                    if (rootIdentity !== admission || !admission.get() || closed) return@post
                    rootIdentity = null
                    admission.set(false)
                    rootVerified = verified
                    done(if (verified) JSONObject().put("uid", ROOT_UID).put("workspace", "filesystem_root")
                        .put("workspace_verified", true) else null)
                }
            }
            return
        }
        if (target == "android") {
            worker.execute {
                val result = runCatching { shellIdentity(context.filesDir, "app_files") }.getOrNull()
                main.post { if (!closed) done(result) }
            }
            return
        }
        if (target != "shizuku" || shizukuState() != "granted" || active != null ||
            runCatching { Shizuku.getUid() }.getOrNull() != ANDROID_SHELL_UID) { done(null); return }
        val connection = object : ServiceConnection {
            fun finish(result: JSONObject?) {
                if (active !== this) return
                cancelIdentity(); done(result)
            }
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (active !== this || closed) return
                worker.execute {
                    val result = runCatching {
                        val input = Parcel.obtain(); val reply = Parcel.obtain()
                        try {
                            input.writeInterfaceToken(descriptor)
                            check(binder?.transact(IBinder.FIRST_CALL_TRANSACTION, input, reply, 0) == true)
                            reply.readException(); JSONObject(requireNotNull(reply.readString()))
                        } finally { input.recycle(); reply.recycle() }
                    }.getOrNull()
                    main.post { finish(result) }
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) = finish(null)
        }
        active = connection
        try { Shizuku.bindUserService(args, connection); main.postDelayed({ connection.finish(null) }, 8000) }
        catch (_: Exception) { connection.finish(null) }
    }

    fun reviewShellUid(target: String, sessionShizukuUid: Int?): Int? = when (target) {
        "root" -> ROOT_UID.takeIf { rootVerified && RootShell.executable() != null }
        "android" -> Process.myUid().takeIf { it >= 10000 }
        "termux" -> TermuxWorkspace.shellIdentity(context)?.takeIf { it >= 10000 }
        "shizuku" -> runCatching {
            if (shizukuState() == "granted") Shizuku.getUid().takeIf {
                it == sessionShizukuUid && it == ANDROID_SHELL_UID
            } else null
        }.getOrNull()
        else -> null
    }

    fun runShell(target: String, command: ShellCommand, uid: Int, deadline: Long, done: (ShellResult) -> Unit) {
        if (closed || shellRun != null || active != null || rootIdentity != null || reviewShellUid(target, uid) != uid) {
            done(ShellResult("unavailable")); return
        }
        val now = SystemClock.elapsedRealtime()
        if (now >= deadline) { done(ShellResult("cancelled")); return }
        val stopAt = minOf(deadline, now + shellObservationMillis)
        val run = ShellRun(target, uid, done)
        shellRun = run
        when (target) {
            "root" -> worker.execute {
                if (!run.claim()) return@execute
                val result = RootShell.run(command, stopAt, run::isActive)
                main.post {
                    if (result.outcome == "unavailable") rootVerified = false
                    finishShell(run, result)
                }
            }
            "termux" -> {
                if (!run.claim()) return
                TermuxWorkspace.runShell(context, command, uid, stopAt) { finishShell(run, it) }
            }
            "android" -> worker.execute {
                if (!run.claim()) return@execute
                val result = ShellResult.observe(command, uid, stopAt, run::isActive)
                main.post { finishShell(run, result) }
            }
            "shizuku" -> runShizukuShell(run, command, stopAt)
        }
        if (shellRun === run) main.postDelayed({ if (shellRun === run) cancelShell() }, run, stopAt - now)
    }

    private fun runShizukuShell(run: ShellRun, command: ShellCommand, deadline: Long) {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (shellRun !== run || closed) return
                if (binder == null) { finishShell(run, ShellResult("unavailable")); return }
                worker.execute {
                    if (!run.claim()) return@execute
                    val result = runCatching {
                        if (reviewShellUid("shizuku", run.uid) != run.uid || !run.isActive() || SystemClock.elapsedRealtime() >= deadline) {
                            ShellResult("unavailable")
                        } else {
                            val input = Parcel.obtain(); val reply = Parcel.obtain()
                            try {
                                input.writeInterfaceToken(descriptor)
                                input.writeInt(run.uid)
                                input.writeString(command.json().toString())
                                input.writeLong(deadline)
                                input.writeStrongBinder(run.approval)
                                check(binder.transact(executeShell, input, reply, 0))
                                reply.readException()
                                val outcome = requireNotNull(reply.readString())
                                val report = reply.readString()?.let(::JSONObject)
                                ShellResult(outcome, report)
                            } finally { input.recycle(); reply.recycle() }
                        }
                    }.getOrElse { ShellResult("unknown") }
                    main.post { finishShell(run, result) }
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                if (shellRun === run) cancelShell()
            }
            override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName?) = onServiceDisconnected(name)
        }
        run.connection = connection
        runCatching { Shizuku.bindUserService(args, connection) }.onFailure {
            finishShell(run, ShellResult("unavailable"))
        }
    }

    /** Stop observation immediately. A dispatched backend may still have descendants. */
    fun cancelShell() {
        val run = shellRun ?: return
        val dispatched = run.stop()
        if (run.target == "termux") TermuxWorkspace.cancel(context)
        finishShell(run, ShellResult(if (dispatched) "unknown" else "cancelled"))
    }

    private fun finishShell(run: ShellRun, result: ShellResult) {
        if (shellRun !== run) return
        shellRun = null
        run.stop()
        main.removeCallbacksAndMessages(run)
        run.connection?.let { connection -> runCatching { Shizuku.unbindUserService(args, connection, true) } }
        run.done(result)
    }

    private class ShellRun(val target: String, val uid: Int, val done: (ShellResult) -> Unit) {
        private val state = AtomicInteger(waiting)
        var connection: ServiceConnection? = null
        fun claim() = state.compareAndSet(waiting, dispatched)
        fun isActive() = state.get() == dispatched
        fun stop() = state.getAndSet(stopped) == dispatched

        val approval: IBinder by lazy {
            object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
                    check(Binder.getCallingUid() == uid)
                    data.enforceInterface(shellApprovalDescriptor)
                    require(data.dataAvail() == 0)
                    reply?.writeNoException()
                    reply?.writeInt(if (isActive()) 1 else 0)
                    return true
                }
            }
        }

        private companion object {
            const val waiting = 0
            const val dispatched = 1
            const val stopped = 2
        }
    }

    fun cancel() {
        cancelShell()
        cancelIdentity()
        rootIdentity?.set(false)
        rootIdentity = null
    }

    private fun cancelIdentity() {
        val connection = active ?: return
        active = null
        runCatching { Shizuku.unbindUserService(args, connection, true) }
    }
    override fun close() {
        closed = true; cancel(); worker.shutdownNow()
        Shizuku.removeBinderReceivedListener(received)
        Shizuku.removeBinderDeadListener(dead)
        Shizuku.removeRequestPermissionResultListener(permission)
    }
}
