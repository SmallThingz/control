package dev.aicore.app.phone

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import androidx.annotation.Keep
import dev.aicore.app.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import rikka.shizuku.Shizuku

private const val descriptor = "dev.aicore.app.phone.Identity"
private const val identify = IBinder.FIRST_CALL_TRANSACTION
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
        if (code != identify) return super.onTransact(code, data, reply, flags)
        check(Binder.getCallingUid() == owner)
        data.enforceInterface(descriptor)
        require(data.dataAvail() == 0)
        val result = shellIdentity(File("/"), "filesystem_root")
        reply?.writeNoException()
        reply?.writeString(result.toString())
        return true
    }
}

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
    init {
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
    }
    fun shizukuState(): String {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            return try { context.packageManager.getApplicationInfo("moe.shizuku.privileged.api", 0); "stopped" }
            catch (_: PackageManager.NameNotFoundException) { "unavailable" }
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
    fun requestPermission() {
        check(shizukuState() in setOf("permission_required", "denied")) { "Start Shizuku and check its authorization settings." }
        check(!Shizuku.shouldShowRequestPermissionRationale()) { "Allow Phone in Shizuku's authorized apps." }
        Shizuku.requestPermission(permissionRequest)
    }
    fun status(): JSONObject {
        val dirs = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin") + System.getenv("PATH").orEmpty().split(':').filter { it.startsWith('/') }
        return JSONObject().put("app_uid", Process.myUid()).put("su_visible", dirs.any { File(it, "su").let { f -> f.isFile && f.canExecute() } })
            .put("shizuku_state", shizukuState()).put("termux_installed", TermuxWorkspace.available(context))
            .put("termux_permitted", TermuxWorkspace.permitted(context))
    }
    fun identify(target: String, done: (JSONObject?) -> Unit) {
        if (target == "android") {
            worker.execute {
                val result = runCatching { shellIdentity(context.filesDir, "app_files") }.getOrNull()
                main.post { if (!closed) done(result) }
            }
            return
        }
        if (target != "shizuku" || shizukuState() != "granted" || active != null) { done(null); return }
        val connection = object : ServiceConnection {
            fun finish(result: JSONObject?) {
                if (active !== this) return
                cancel(); done(result)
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
    fun cancel() {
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
