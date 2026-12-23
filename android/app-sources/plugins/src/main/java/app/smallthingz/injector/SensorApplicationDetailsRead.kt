package app.smallthingz.injector

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PackageInfo
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface SensorApplicationDetailsResult {
    data class Ready(val declarations: SensorApplicationDeclarations) : SensorApplicationDetailsResult
    enum class Failure(val message: String) : SensorApplicationDetailsResult {
        BUSY("App details are still loading. Close and try again shortly."),
        TIMEOUT("App declarations took too long to read. Close and try again shortly."),
        IDENTITY_CHANGED("App identity changed. Reopen the apps page."),
        NOT_FOUND("This app is no longer available. Reopen the apps page."),
        UNAVAILABLE("App declarations could not be read. Close and try again."),
    }
}

/** One admitted read, no queue. Presentation never owns or cancels this worker's lifetime. */
internal class SensorApplicationDetailsLookup<T>(
    private val scope: CoroutineScope,
    private val read: (T) -> SensorApplicationDetailsResult,
) {
    private val occupied = AtomicBoolean(false)

    @OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
    fun submit(input: T): Deferred<SensorApplicationDetailsResult> {
        if (!occupied.compareAndSet(false, true))
            return CompletableDeferred(SensorApplicationDetailsResult.Failure.BUSY)
        val result = CompletableDeferred<SensorApplicationDetailsResult>() // No presentation parent.
        // Application scope is permanent. ATOMIC also enters finally if shutdown races dispatch.
        scope.launch(start = CoroutineStart.ATOMIC) {
            val outcome = try {
                read(input)
            } catch (_: Exception) {
                SensorApplicationDetailsResult.Failure.UNAVAILABLE
            } finally {
                // A timeout/cancelled waiter must never release this admission early.
                occupied.set(false)
            }
            result.complete(outcome)
        }
        return result
    }
}

/** One exact-package lookup. Only application context and identifiers cross into the worker. */
internal object SensorApplicationDetailsReader {
    private data class Input(val application: Context, val packageName: String, val expectedUid: Int)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lookup = SensorApplicationDetailsLookup(scope, ::readPackage)
    private const val MAX_DECLARATIONS = 256
    private const val MAX_NAME_LENGTH = 200

    fun read(context: Context, packageName: String, expectedUid: Int): Deferred<SensorApplicationDetailsResult> =
        lookup.submit(Input(context.applicationContext, packageName, expectedUid))

    private fun readPackage(input: Input): SensorApplicationDetailsResult {
        @Suppress("DEPRECATION")
        val pkg = try {
            input.application.packageManager.getPackageInfo(input.packageName,
                PackageManager.GET_PERMISSIONS or PackageManager.GET_CONFIGURATIONS)
        } catch (_: PackageManager.NameNotFoundException) {
            return SensorApplicationDetailsResult.Failure.NOT_FOUND
        }
        if (pkg.applicationInfo?.uid != input.expectedUid)
            return SensorApplicationDetailsResult.Failure.IDENTITY_CHANGED
        val permissions = pkg.requestedPermissions.orEmpty()
        val features = pkg.reqFeatures.orEmpty()
        var truncated = permissions.size > MAX_DECLARATIONS || features.size > MAX_DECLARATIONS
        val sensorPermissions = permissions.take(MAX_DECLARATIONS).mapIndexedNotNull { index, name ->
            if (name !in sensorApplicationPermissionLabels) return@mapIndexedNotNull null
            SensorDeclaredPermission(name, pkg.requestedPermissionsFlags?.getOrNull(index)?.let {
                it and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
            })
        }
        val sensorFeatures = features.take(MAX_DECLARATIONS).mapNotNull { feature ->
            val name = feature.name ?: return@mapNotNull null
            if (!name.startsWith("android.hardware.sensor.")) return@mapNotNull null
            if (name.length > MAX_NAME_LENGTH) { truncated = true; return@mapNotNull null }
            SensorDeclaredFeature(name, feature.flags and android.content.pm.FeatureInfo.FLAG_REQUIRED != 0)
        }
        return SensorApplicationDetailsResult.Ready(SensorApplicationDeclarations(sensorPermissions, sensorFeatures, truncated))
    }
}

/** Await an external read, independently of a stalled Binder call. Never retain a terminal publisher. */
internal class SensorApplicationDetailsRequest(
    scope: CoroutineScope,
    lookup: Deferred<SensorApplicationDetailsResult>,
    publish: (SensorApplicationDeclarations?, String?) -> Unit,
    private val timeoutMillis: Long = 3_000,
) : AutoCloseable {
    private var closed = false
    private var publisher: ((SensorApplicationDeclarations?, String?) -> Unit)? = publish
    private var pending: Deferred<SensorApplicationDetailsResult>? = lookup
    private val job: Job = scope.launch(start = CoroutineStart.LAZY) {
        try {
            val result = withTimeoutOrNull(timeoutMillis) { pending?.await() }
                ?: SensorApplicationDetailsResult.Failure.TIMEOUT
            deliver(result)
        } finally {
            publisher = null
            pending = null
        }
    }

    private fun deliver(result: SensorApplicationDetailsResult) {
        if (closed) return
        closed = true
        val callback = publisher
        publisher = null
        pending = null
        when (result) {
            is SensorApplicationDetailsResult.Ready -> callback?.invoke(result.declarations, null)
            is SensorApplicationDetailsResult.Failure -> callback?.invoke(null, result.message)
        }
    }

    fun start() { if (!closed) job.start() }
    override fun close() {
        closed = true
        publisher = null
        pending = null
        job.cancel() // Only the waiter; the external read retains admission until actual completion.
    }
}
