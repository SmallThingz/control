package dev.aicore.app.phone

import dev.aicore.app.R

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
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import moe.shizuku.server.IShizukuService
import org.json.JSONObject
import rikka.shizuku.Shizuku

private const val descriptor = "dev.aicore.app.phone.Identity"
private const val identifyTransaction = IBinder.FIRST_CALL_TRANSACTION
private const val executeShell = IBinder.FIRST_CALL_TRANSACTION + 1
private const val launchWorker = IBinder.FIRST_CALL_TRANSACTION + 2
private const val processBootstrapLimit = 128 * 1024
private const val shellApprovalDescriptor = "dev.aicore.app.phone.ShellApproval"
internal const val shellObservationMillis = 30_000L
internal const val SHIZUKU_PERMISSION_TIMEOUT_MILLIS = 30_000L
private val nextShizukuPermissionRequest = AtomicInteger(10_000)

internal class ShizukuPermissionAttempt<T : Any>(val code: Int, val binder: T, startedAt: Long) {
    val expiresAt = startedAt + SHIZUKU_PERMISSION_TIMEOUT_MILLIS

    fun isPending(currentBinder: T?, now: Long) = currentBinder === binder && now < expiresAt

    fun accepts(code: Int, currentBinder: T?, now: Long) = this.code == code && isPending(currentBinder, now)
}

private fun shellIdentity(directory: File, workspace: String, appOrigin: Boolean = true): JSONObject {
    val child = ProcessBuilder("/system/bin/sh", "-c", "/system/bin/id -u && pwd -P")
        .externalChildEnvironment(appOrigin).directory(directory).redirectErrorStream(true).start()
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

private fun processHelper(context: Context) = File(context.applicationInfo.nativeLibraryDir, "librc_run.so")
    .takeIf { it.isFile && it.canExecute() }

private fun launchWorkerProcess(
    arguments: List<String>, configuration: ByteArray, appOrigin: Boolean = true, active: () -> Boolean,
): Boolean {
    if (configuration.size !in 1..processBootstrapLimit || !active()) return false
    val child = try {
        ProcessBuilder(arguments).externalChildEnvironment(appOrigin).directory(File("/"))
            .redirectOutput(File("/dev/null")).redirectError(File("/dev/null")).start()
    } catch (_: Exception) {
        return false
    }
    val payload = configuration.copyOf()
    val written = CompletableFuture<Boolean>()
    thread(name = "phone-worker-bootstrap", isDaemon = true) {
        val sent = try { runCatching { child.outputStream.use { it.write(payload) } }.isSuccess }
            finally { payload.fill(0) }
        written.complete(sent)
    }
    val deadline = SystemClock.elapsedRealtime() + 3500L
    var success = false
    try {
        while (SystemClock.elapsedRealtime() < deadline && active()) {
            try {
                success = written.get(50, TimeUnit.MILLISECONDS)
                break
            } catch (_: TimeoutException) { continue }
        }
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    } finally {
        // Without complete stdin and a separate start ACK, the worker cannot have run the command.
        if (!success) thread(name = "phone-worker-bootstrap-cancel", isDaemon = true) {
            runCatching { child.destroyForcibly() }
        }
    }
    return success
}

@Keep
class PhoneIdentityService @Keep constructor(private val context: Context) : Binder() {
    private val owner = context.applicationInfo.uid
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.INTERFACE_TRANSACTION) { reply?.writeString(descriptor); return true }
        if (code == 16777115) {
            val caller = Binder.getCallingUid()
            check(caller == owner || isShizukuBrokerUid(caller))
            kotlin.system.exitProcess(0)
        }
        if (code !in setOf(identifyTransaction, executeShell, launchWorker)) return super.onTransact(code, data, reply, flags)
        check(Binder.getCallingUid() == owner)
        data.enforceInterface(descriptor)
        require(data.dataAvail() >= Int.SIZE_BYTES)
        val uid = Process.myUid()
        check(uid == data.readInt() && isShizukuBrokerUid(uid))
        if (code == launchWorker) {
            val configuration = requireNotNull(data.createByteArray())
            try {
                val approval = requireNotNull(data.readStrongBinder())
                require(data.dataAvail() == 0)
                val helper = processHelper(context)
                val started = helper != null && launchWorkerProcess(listOf(helper.absolutePath), configuration, appOrigin = false) {
                    checkShellApproval(approval)
                }
                reply?.writeNoException()
                reply?.writeInt(if (started) 1 else 0)
            } finally { configuration.fill(0) }
            return true
        }
        if (code == executeShell) {
            val command = ShellCommand.parse(JSONObject(requireNotNull(data.readString())))
                .copy(stdin = data.readString(), binaryTransfer = data.readInt() != 0)
            val deadline = command.observationDeadline(data.readLong())
            val approval = requireNotNull(data.readStrongBinder())
            require(data.dataAvail() == 0)
            var nextCheck = 0L
            val result = ShellResult.observe(command, uid, deadline, appOrigin = false) {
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
        val result = shellIdentity(File("/"), "filesystem_root", appOrigin = false)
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

internal class PhoneExecution private constructor(
    private val context: Context,
    private val changed: () -> Unit,
    identityTag: String,
) : AutoCloseable {
    constructor(context: Context, changed: () -> Unit) : this(context, changed, "identity")

    data class ShizukuAccess(val state: String, val uid: Int? = null, val needsPermissionSettings: Boolean = false) {
        val commandUid: Int? get() = shizukuCommandUid(state, uid)

        fun matchesCommandUid(expectedUid: Int?): Boolean = expectedUid != null && commandUid == expectedUid
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = newIdleSerialWorker()
    @Volatile private var closed = false
    @Volatile private var deniedBinder: IBinder? = null
    private var permissionAttempt: ShizukuPermissionAttempt<IBinder>? = null
    private val received = Shizuku.OnBinderReceivedListener { if (!closed) changed() }
    private val dead = Shizuku.OnBinderDeadListener {
        deniedBinder = null
        clearShizukuPermissionAttempt()
        if (!closed) {
            if (shellRun?.target == "shizuku") cancelShell()
            changed()
        }
    }
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        val attempt = permissionAttempt
        if (!closed && attempt != null && attempt.accepts(code, Shizuku.getBinder(), SystemClock.elapsedRealtime())) {
            clearShizukuPermissionAttempt()
            deniedBinder = attempt.binder.takeIf { result != PackageManager.PERMISSION_GRANTED }
            changed()
        }
    }
    private val args = Shizuku.UserServiceArgs(ComponentName(context, PhoneIdentityService::class.java))
        .tag("${context.packageName}.$identityTag-${Process.myUid()}").processNameSuffix("phone_$identityTag")
        .version(BuildConfig.VERSION_CODE).daemon(false)
    private var active: ServiceConnection? = null
    private var shellRun: ShellRun? = null
    private var rootIdentity: AtomicBoolean? = null
    @Volatile private var rootVerified = false

    fun rootState(): String = when {
        RootShell.executable() == null -> "unavailable"
        rootVerified -> "verified"
        else -> "unverified"
    }
    init {
        Shizuku.addBinderReceivedListenerSticky(received, main)
        Shizuku.addBinderDeadListener(dead, main)
        Shizuku.addRequestPermissionResultListener(permission, main)
    }
    fun shizukuAccess(): ShizukuAccess {
        val binder = Shizuku.getBinder()
        if (binder == null || !binder.pingBinder()) {
            val application = try { context.packageManager.getApplicationInfo("moe.shizuku.privileged.api", 0) }
            catch (_: PackageManager.NameNotFoundException) { return ShizukuAccess("unavailable") }
            return ShizukuAccess(when {
                application.flags and ApplicationInfo.FLAG_INSTALLED == 0 -> "unavailable"
                !application.enabled -> "disabled"
                else -> "stopped"
            })
        }
        return runCatching {
            if (Shizuku.isPreV11()) return ShizukuAccess("unsupported")
            val version = Shizuku.getVersion()
            if (version < 0) return ShizukuAccess("stopped")
            if (version < 13) return ShizukuAccess("unsupported")
            val uid = Shizuku.getUid().takeIf { it >= 0 }
            // The SDK caches grants and rationale. Settings can change either while this binder stays alive.
            val service = IShizukuService.Stub.asInterface(binder)
            val granted = service.checkSelfPermission()
            val needsSettings = !granted && service.shouldShowRequestPermissionRationale()
            if (Shizuku.getBinder() !== binder) return ShizukuAccess("stopped")
            if (granted && deniedBinder === binder) deniedBinder = null
            val state = when {
                granted -> "granted"
                deniedBinder === binder || needsSettings -> "denied"
                else -> "permission_required"
            }
            ShizukuAccess(state, uid, needsSettings)
        }.getOrDefault(ShizukuAccess("stopped"))
    }

    fun shizukuState(): String = shizukuAccess().state
    fun shizukuNeedsPermissionSettings(): Boolean = shizukuAccess().needsPermissionSettings

    fun isShizukuPermissionPending(): Boolean =
        permissionAttempt?.isPending(Shizuku.getBinder(), SystemClock.elapsedRealtime()) == true

    fun clearShizukuPermissionAttempt() {
        val attempt = permissionAttempt ?: return
        permissionAttempt = null
        main.removeCallbacksAndMessages(attempt)
    }

    fun requestPermission(expectedUid: Int) {
        val binder = Shizuku.getBinder()
        val access = shizukuAccess()
        check(binder != null && Shizuku.getBinder() === binder && isShizukuBrokerUid(expectedUid) && access.uid == expectedUid) {
            context.getString(R.string.rc_diag_shizuku_identity)
        }
        if (access.commandUid != null) return
        check(access.state in setOf("permission_required", "denied")) { context.getString(R.string.rc_diag_shizuku_permission_unavailable) }
        check(!access.needsPermissionSettings) { context.getString(R.string.rc_diag_shizuku_allow) }
        if (isShizukuPermissionPending()) return
        clearShizukuPermissionAttempt()
        val attempt = ShizukuPermissionAttempt(nextShizukuPermissionRequest.getAndIncrement(), binder, SystemClock.elapsedRealtime())
        permissionAttempt = attempt
        main.postDelayed({
            if (permissionAttempt === attempt) {
                clearShizukuPermissionAttempt()
                changed()
            }
        }, attempt, SHIZUKU_PERMISSION_TIMEOUT_MILLIS)
        try {
            IShizukuService.Stub.asInterface(binder).requestPermission(attempt.code)
        } catch (failure: Exception) {
            clearShizukuPermissionAttempt()
            throw failure
        }
    }
    fun status(): JSONObject {
        val dirs = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin") + System.getenv("PATH").orEmpty().split(':').filter { it.startsWith('/') }
        // External bridges understand the existing execution-status enum.
        val state = shizukuState().let { if (it == "disabled") "unavailable" else it }
        return JSONObject().put("app_uid", Process.myUid()).put("su_visible", dirs.any { File(it, "su").let { f -> f.isFile && f.canExecute() } })
            .put("shizuku_state", state).put("termux_installed", TermuxWorkspace.installation(context).installed)
            .put("termux_permitted", TermuxWorkspace.permitted(context))
    }

    fun identifyRoot(done: (RootShell.Identity) -> Unit) {
        verifyRoot { done(it.identity) }
    }

    fun verifyRoot(done: (RootShell.Verification) -> Unit) {
        if (closed || rootIdentity != null || shellRun != null || active != null) {
            done(RootShell.Verification(RootShell.Identity.UNAVAILABLE, RootShell.Failure.CANCELLED)); return
        }
        val admission = AtomicBoolean(true)
        rootIdentity = admission
        rootVerified = false
        val deadline = SystemClock.elapsedRealtime() + 8_000
        worker.execute {
            val observed = RootShell.identify(deadline, admission::get)
            main.post {
                if (rootIdentity !== admission || !admission.get() || closed) return@post
                rootIdentity = null
                admission.set(false)
                rootVerified = observed.identity == RootShell.Identity.VERIFIED
                done(observed)
            }
        }
    }

    /** Retire only this pending root proof, not unrelated shell or Shizuku operations. */
    fun cancelRootVerification() {
        rootIdentity?.set(false)
        rootIdentity = null
        rootVerified = false
    }

    fun inheritRootVerification(probe: PhoneExecution) {
        check(probe.rootVerified)
        rootVerified = true
    }

    fun identify(target: String, expectedShizukuUid: Int? = null, done: (JSONObject?) -> Unit) {
        if (target == "root") {
            identifyRoot { observed ->
                done(if (observed == RootShell.Identity.VERIFIED) JSONObject().put("uid", ROOT_UID)
                    .put("workspace", "filesystem_root").put("workspace_verified", true) else null)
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
        val broker = Shizuku.getBinder()
        if (target != "shizuku" || expectedShizukuUid == null || broker == null || active != null ||
            !shizukuCommandStillGranted(broker, expectedShizukuUid)) { done(null); return }
        val connection = object : ServiceConnection {
            fun finish(result: JSONObject?) {
                if (active !== this) return
                cancelIdentity(); done(result)
            }
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (active !== this || closed) return
                worker.execute {
                    val result = runCatching {
                        check(shizukuCommandStillGranted(broker, expectedShizukuUid))
                        val input = Parcel.obtain(); val reply = Parcel.obtain()
                        try {
                            input.writeInterfaceToken(descriptor)
                            input.writeInt(expectedShizukuUid)
                            check(binder?.transact(identifyTransaction, input, reply, 0) == true)
                            reply.readException(); JSONObject(requireNotNull(reply.readString()))
                        } finally { input.recycle(); reply.recycle() }
                    }.getOrNull()
                    main.post {
                        finish(result?.takeIf {
                            it.opt("uid") == expectedShizukuUid && shizukuCommandStillGranted(broker, expectedShizukuUid)
                        })
                    }
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) = finish(null)
        }
        active = connection
        try { Shizuku.bindUserService(args, connection); main.postDelayed({ connection.finish(null) }, 8000) }
        catch (_: Exception) { connection.finish(null) }
    }

    private fun shizukuCommandStillGranted(broker: IBinder, expectedUid: Int): Boolean =
        Shizuku.getBinder() === broker && shizukuAccess().matchesCommandUid(expectedUid) && Shizuku.getBinder() === broker

    fun processModes(targets: Set<String>): Set<String> =
        if (processHelper(context) != null) targets.intersect(setOf("android", "root", "shizuku", "termux")) else emptySet()

    /** Captures the approved identity, including the current Shizuku broker instance. */
    fun processAuthorization(target: String, uid: Int): (() -> Boolean)? {
        val execution = WeakReference(this)
        val approved: () -> Boolean = when (target) {
            "android" -> { { execution.get()?.closed == false && uid == Process.myUid() } }
            "root" -> { { execution.get()?.let { !it.closed && uid == ROOT_UID && it.rootState() == "verified" } == true } }
            "termux" -> { { execution.get()?.let {
                !it.closed && TermuxWorkspace.accessState(it.context) == "probe_required" &&
                    TermuxWorkspace.shellIdentity(it.context) == uid
            } == true } }
            "shizuku" -> {
                val broker = Shizuku.getBinder() ?: return null
                ({ execution.get()?.let { !it.closed && it.shizukuCommandStillGranted(broker, uid) } == true })
            }
            else -> return null
        }
        return approved.takeIf { it() }
    }

    fun launchProcess(target: String, uid: Int, configuration: ByteArray, active: () -> Boolean): ProcessStartFailure? {
        if (!active()) return ProcessStartFailure.EXECUTION_AUTHORIZATION_UNAVAILABLE
        val helper = processHelper(context) ?: return ProcessStartFailure.LOCAL_WORKER_SETUP
        if (target == "termux") return TermuxWorkspace.launchProcess(context, helper.absolutePath, uid, configuration)
        val launched = when (target) {
            "android" -> launchWorkerProcess(listOf(helper.absolutePath), configuration, active = active)
            "root" -> {
                val su = RootShell.executable() ?: return ProcessStartFailure.WORKER_LAUNCH_REJECTED
                launchWorkerProcess(listOf(su, "-c", "exec " + RootShell.quote(helper.absolutePath)), configuration, active = active)
            }
            "shizuku" -> launchShizukuProcess(uid, configuration, active)
            else -> false
        }
        return ProcessStartFailure.WORKER_LAUNCH_REJECTED.takeUnless { launched }
    }

    private fun launchShizukuProcess(uid: Int, configuration: ByteArray, active: () -> Boolean): Boolean {
        val broker = Shizuku.getBinder() ?: return false
        // An unbind with remove=true destroys the service for this tag.
        val launchTag = UUID.randomUUID().toString().replace("-", "")
        val processArgs = Shizuku.UserServiceArgs(ComponentName(context, PhoneIdentityService::class.java))
            .tag("${context.packageName}.process-${Process.myUid()}-$launchTag")
            .processNameSuffix("phone_process_$launchTag")
            .version(BuildConfig.VERSION_CODE).daemon(false)
        val admitted = AtomicBoolean(true)
        val completed = CompletableFuture<Boolean>()
        val payload = configuration.copyOf()
        val allowed = { admitted.get() && active() && shizukuCommandStillGranted(broker, uid) }
        var bound = false // Main thread only.
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder == null || !allowed()) { completed.complete(false); return }
                runCatching {
                    worker.execute {
                        val started = runCatching {
                            check(allowed())
                            val input = Parcel.obtain()
                            val reply = Parcel.obtain()
                            try {
                                input.writeInterfaceToken(descriptor)
                                input.writeInt(uid)
                                synchronized(payload) {
                                    check(admitted.get())
                                    input.writeByteArray(payload)
                                }
                                input.writeStrongBinder(shizukuApproval(uid, allowed))
                                check(binder.transact(launchWorker, input, reply, 0))
                                reply.readException()
                                reply.readInt() == 1
                            } finally { input.recycle(); reply.recycle() }
                        }.getOrDefault(false)
                        completed.complete(started)
                    }
                }.onFailure { completed.complete(false) }
            }

            override fun onServiceDisconnected(name: ComponentName?) { completed.complete(false) }
            override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName?) = onServiceDisconnected(name)
        }
        return try {
            check(main.post {
                if (!allowed()) { completed.complete(false); return@post }
                runCatching {
                    Shizuku.bindUserService(processArgs, connection)
                    bound = true
                }.onFailure { completed.complete(false) }
            })
            completed.get(4, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Exception) {
            false
        } finally {
            admitted.set(false)
            synchronized(payload) { payload.fill(0) }
            main.post { if (bound) runCatching { Shizuku.unbindUserService(processArgs, connection, true) } }
        }
    }

    fun reviewShellUid(target: String, sessionShizukuUid: Int?): Int? = when (target) {
        "root" -> ROOT_UID.takeIf { rootVerified && RootShell.executable() != null }
        "android" -> Process.myUid().takeIf { it >= 10000 }
        "termux" -> TermuxWorkspace.shellIdentity(context)?.takeIf { it >= 10000 }
        "shizuku" -> shizukuAccess().commandUid?.takeIf { it == sessionShizukuUid }
        else -> null
    }

    fun runBackgroundShizuku(command: ShellCommand, uid: Int, deadline: Long, approved: () -> Boolean,
        done: (ShellResult) -> Unit) = runShell("shizuku", command, uid, deadline, approved, done)

    fun runShell(target: String, command: ShellCommand, uid: Int, deadline: Long, approved: () -> Boolean,
        done: (ShellResult) -> Unit) {
        if (closed || shellRun != null || active != null || rootIdentity != null || !approved() ||
            reviewShellUid(target, uid) != uid) {
            done(ShellResult("unavailable")); return
        }
        val now = SystemClock.elapsedRealtime()
        if (now >= deadline) { done(ShellResult("cancelled")); return }
        val stopAt = command.observationDeadline(deadline, now)
        val run = ShellRun(target, uid, approved, done)
        shellRun = run
        when (target) {
            "root" -> worker.execute {
                if (!claimShell(run)) return@execute
                val result = RootShell.run(command, stopAt, run::isActive)
                main.post {
                    if (result.outcome == "unavailable") rootVerified = false
                    finishShell(run, result)
                }
            }
            "termux" -> {
                if (!claimShell(run)) return
                TermuxWorkspace.runShell(context, command, uid, stopAt) { finishShell(run, it) }
            }
            "android" -> worker.execute {
                if (!claimShell(run)) return@execute
                val result = ShellResult.observe(command, uid, stopAt, active = run::isActive)
                main.post { finishShell(run, result) }
            }
            "shizuku" -> runShizukuShell(run, command, stopAt)
        }
        if (shellRun === run) main.postDelayed({ if (shellRun === run) cancelShell() }, run, stopAt - now)
    }

    private fun claimShell(run: ShellRun): Boolean {
        if (run.claim()) return true
        main.post { finishShell(run, ShellResult("cancelled")) }
        return false
    }

    private fun runShizukuShell(run: ShellRun, command: ShellCommand, deadline: Long) {
        val broker = Shizuku.getBinder()
        if (broker == null || !shizukuCommandStillGranted(broker, run.uid)) {
            finishShell(run, ShellResult("unavailable"))
            return
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (shellRun !== run || closed) return
                if (binder == null) { finishShell(run, ShellResult("unavailable")); return }
                worker.execute {
                    if (!claimShell(run)) return@execute
                    val result = runCatching {
                        if (!shizukuCommandStillGranted(broker, run.uid) || !run.isActive() || SystemClock.elapsedRealtime() >= deadline) {
                            ShellResult("unavailable")
                        } else {
                            val input = Parcel.obtain(); val reply = Parcel.obtain()
                            try {
                                input.writeInterfaceToken(descriptor)
                                input.writeInt(run.uid)
                                input.writeString(command.json().toString())
                                input.writeString(command.stdin)
                                input.writeInt(if (command.binaryTransfer) 1 else 0)
                                input.writeLong(deadline)
                                input.writeStrongBinder(shizukuShellApproval(run, broker))
                                check(binder.transact(executeShell, input, reply, 0))
                                reply.readException()
                                val outcome = requireNotNull(reply.readString())
                                val report = reply.readString()?.let(::JSONObject)
                                ShellResult(outcome, report)
                            } finally { input.recycle(); reply.recycle() }
                        }
                    }.getOrElse { ShellResult("unknown") }
                    main.post {
                        if (shellRun !== run) return@post
                        val verified = result.outcome != "completed" ||
                            result.report?.opt("uid") == run.uid && shizukuCommandStillGranted(broker, run.uid)
                        finishShell(run, if (verified) result else ShellResult("unknown"))
                    }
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

    private fun shizukuShellApproval(run: ShellRun, broker: IBinder): IBinder =
        shizukuApproval(run.uid) { run.isActive() && shizukuCommandStillGranted(broker, run.uid) }

    private fun shizukuApproval(uid: Int, allowed: () -> Boolean): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            check(Binder.getCallingUid() == uid)
            data.enforceInterface(shellApprovalDescriptor)
            require(data.dataAvail() == 0)
            val identity = Binder.clearCallingIdentity()
            val approved = try { allowed() }
                finally { Binder.restoreCallingIdentity(identity) }
            reply?.writeNoException()
            reply?.writeInt(if (approved) 1 else 0)
            return true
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

    private class ShellRun(val target: String, val uid: Int, val approved: () -> Boolean, val done: (ShellResult) -> Unit) {
        private val state = AtomicInteger(waiting)
        var connection: ServiceConnection? = null
        fun claim() = approved() && state.compareAndSet(waiting, dispatched)
        fun isActive() = state.get() == dispatched && approved()
        fun stop() = state.getAndSet(stopped) == dispatched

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
        clearShizukuPermissionAttempt()
        closed = true; cancel(); worker.shutdownNow()
        Shizuku.removeBinderReceivedListener(received)
        Shizuku.removeBinderDeadListener(dead)
        Shizuku.removeRequestPermissionResultListener(permission)
    }

    companion object {
        /** The background lease and interactive shell must not share a Shizuku user-service tag. */
        fun backgroundProtection(context: Context) = PhoneExecution(context, {}, "background_idle")
    }
}
