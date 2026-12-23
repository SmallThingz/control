package dev.aicore.app.phone

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import dev.aicore.app.phone.crossapp.CrossAppClose
import dev.aicore.app.phone.crossapp.CrossAppStatus
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Fixed-vocabulary service and named-connector events from the application's main process. */
internal object TunnelIncidentLog {
    private const val TAG = "PhoneTunnel"
    private const val FILE_LIMIT = 16 * 1024
    private val directoryPermissions = PosixFilePermissions.fromString("rwx------")
    private val directoryMode = PosixFilePermissions.asFileAttribute(directoryPermissions)
    private val fileMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
    @Volatile private var application: Context? = null
    private val writer = ThreadPoolExecutor(
        1, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue(64),
        { task -> Thread(task, "control-tunnel-diagnostics").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    enum class ChildStage(val wire: String) {
        START("child-start"), CLOSE("child-close"), EXIT("child-exit"), LAUNCH_FAILED("launch"),
        HEALTH_TIMEOUT("health-timeout"), RETRYING("child-retrying"), RECOVERED("child-recovered"),
    }

    enum class ChildReason {
        INITIAL, LISTENER_STARTED, LISTENER_STOPPED, LISTENER_CREDENTIAL_CHANGED, SETTINGS_REFRESH,
        PROVIDER_SETTING, PROVIDER_CHANGED, QUICK_RETIRED, QUICK_SELECTED, LOCAL_SELECTED,
        UNREQUESTED_EXIT, LOCAL_READINESS, POLL_STALLED, CONTROL_PLANE_RECOVERING, CONTROL_PLANE_HEALTHY,
    }

    enum class LaunchFailure(val wire: String) {
        IO("IOException"), SECURITY("SecurityException"), ARGUMENT("IllegalArgumentException"),
        STATE("IllegalStateException"), OTHER("Other");

        companion object {
            fun classify(error: Exception) = when (error) {
                is IOException -> IO
                is SecurityException -> SECURITY
                is IllegalArgumentException -> ARGUMENT
                is IllegalStateException -> STATE
                else -> OTHER
            }
        }
    }

    sealed interface NamedLogin {
        data class ProcessFailure(val failure: CloudflareLoginProcess.Failure) : NamedLogin
        data class ChildExit(val exitCode: Int, val terminal: CloudflareLoginProcess.TerminalError? = null) : NamedLogin
        data class Certificate(val result: CertificateResult) : NamedLogin
        data class Management(val operation: ManagementOperation, val result: ManagementResult,
            val failure: CloudflareFailure.Kind? = null, val httpStatus: Int? = null) : NamedLogin
        data class Inspection(val value: CloudflareInspection) : NamedLogin

        enum class CertificateResult { MISSING, UNREADABLE, INVALID, UNSUPPORTED_REGION, CANCELLED, ACCEPTED_IN_MEMORY }
        enum class ManagementOperation { ZONE_DETAILS, TUNNEL_LIST }
        enum class ManagementResult { OK, FAILED, UNEXPECTED }

        fun message(): String = when (this) {
            is ProcessFailure -> "stage=named-login-process-failure failure=${failure.name.lowercase()}"
            is ChildExit -> buildString {
                append("stage=named-login-child-exit exit_code=$exitCode")
                terminal?.let {
                    append(" category=${it.category.name.lowercase()}")
                    it.httpStatus?.let { status -> append(" http_status=$status") }
                    it.transferCause?.let { cause -> append(" transfer_cause=${cause.name.lowercase()}") }
                }
            }
            is Certificate -> "stage=named-login-certificate result=${result.name.lowercase()}"
            is Management -> buildString {
                append("stage=named-login-management operation=${operation.name.lowercase()} result=${result.name.lowercase()}")
                failure?.let { append(" failure=${it.name.lowercase()}") }
                httpStatus?.let { append(" http_status=$it") }
            }
            is Inspection -> buildString {
                append("stage=named-setup-inspect operation=${value.operation.name.lowercase()} result=${value.result.name.lowercase()}")
                value.failure?.let { append(" failure=${it.name.lowercase()}") }
                value.httpStatus?.let { append(" http_status=$it") }
                value.configRejection?.let { rejection ->
                    append(" config_reason=${rejection.reason.name.lowercase()}")
                    if (rejection.shapes.isNotEmpty()) {
                        append(rejection.shapes.sortedBy { it.ordinal }
                            .joinToString(",", prefix = " config_shape=") { it.name.lowercase() })
                    }
                }
            }
        }
    }

    fun bind(context: Context) {
        if (application == null) application = context.applicationContext
    }

    fun service(context: Context, reason: BridgeLifecycleReason, restored: Boolean = false) {
        bind(context)
        if (restored && reason != BridgeLifecycleReason.BOOT && reason != BridgeLifecycleReason.PACKAGE_UPDATE &&
            reason != BridgeLifecycleReason.VERIFIED_UPDATE && reason != BridgeLifecycleReason.STICKY_RESTART) return
        val stage = if (restored) "service-restored" else "service-lifecycle"
        emit(Log.INFO, "stage=$stage reason=${reason.name.lowercase()}")
    }

    fun appControlClose(context: Context, status: CrossAppStatus, reason: CrossAppClose, duringStart: Boolean = false) {
        val phase = if (duringStart) "start" else "active"
        emit(Log.INFO, "stage=app-control-close phase=$phase status=${status.name.lowercase()} reason=${reason.name.lowercase()}",
            context.applicationContext)
    }

    fun child(stage: ChildStage, provider: TunnelProvider, generation: Long, reason: ChildReason,
        exit: Int? = null, failure: LaunchFailure? = null) {
        val message = buildString {
            append("stage=${stage.wire} provider=${provider.name} child_generation=$generation reason=${reason.name.lowercase()}")
            if (exit != null) append(" exit=$exit")
            if (failure != null) append(" exception=${failure.wire}")
        }
        val warn = stage == ChildStage.HEALTH_TIMEOUT || stage == ChildStage.LAUNCH_FAILED ||
            (stage == ChildStage.EXIT && reason == ChildReason.UNREQUESTED_EXIT)
        emit(if (warn) Log.WARN else Log.INFO, message)
    }

    fun quickFailure(reason: QuickCloudflareConnector.Failure) =
        emit(Log.WARN, "stage=quick-connector-failed reason=${reason.name}")

    fun namedLogin(context: Context, event: NamedLogin) = emit(Log.INFO, event.message(), context)

    /** Exercise the real queue and files in the diagnostic instrumentation's isolated context. */
    fun diagnosticProbe(context: Context) {
        emit(Log.INFO, "stage=diagnostic_probe", context.applicationContext)
    }

    private fun emit(priority: Int, message: String, context: Context? = application) {
        val row = "time_ms=${System.currentTimeMillis()} elapsed_ms=${SystemClock.elapsedRealtime()} " +
            "uid=${Process.myUid()} pid=${Process.myPid()} source=java $message\n"
        Log.println(priority, TAG, message)
        val app = context ?: return
        try {
            writer.execute {
                try {
                    directory(app)?.let { append(it, row) }
                } catch (_: Exception) {
                    // An unavailable or full diagnostic store must not affect subsequent decisions.
                }
            }
        } catch (_: RuntimeException) {
            // Logcat already received the event even if a writer thread could not be started.
        }
    }

    @WorkerThread
    fun configureLauncherEnvironment(context: Context, environment: MutableMap<String, String>) {
        val key = "RC_TUNNEL_DIAGNOSTICS_DIR"
        val path = directory(context)
        if (path == null) environment.remove(key) else environment[key] = path.path
    }

    @WorkerThread
    fun directory(context: Context): File? = try {
        val parent = deviceStorage(context).noBackupFilesDir.toPath()
        val path = parent.resolve("control-diagnostics")
        try {
            Files.createDirectory(path, directoryMode)
        } catch (_: FileAlreadyExistsException) {
            // Java and native launch preparation may request this directory concurrently.
        }
        if (Files.isDirectory(path, NOFOLLOW_LINKS) && Files.getOwner(path, NOFOLLOW_LINKS) == Files.getOwner(parent) &&
            Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) == directoryPermissions) path.toFile() else null
    } catch (_: Exception) {
        null
    }

    // Only the serial writer accesses these two files. Each completed record closes its descriptor.
    private fun append(directory: File, row: String) {
        val bytes = row.toByteArray(Charsets.US_ASCII)
        val current = directory.toPath().resolve("tunnel-current.log")
        if (Files.exists(current, NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(current, NOFOLLOW_LINKS)) return
            if (Files.size(current) + bytes.size > FILE_LIMIT) {
                Files.move(current, current.resolveSibling("tunnel-previous.log"), ATOMIC_MOVE, REPLACE_EXISTING)
            }
        }
        Files.newByteChannel(current, setOf(APPEND, CREATE, NOFOLLOW_LINKS), fileMode).use { channel ->
            val record = ByteBuffer.wrap(bytes)
            while (record.hasRemaining()) channel.write(record)
        }
    }
}
