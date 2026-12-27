package dev.aicore.app.phone

import java.util.concurrent.Executor
import java.util.concurrent.FutureTask

internal enum class PhoneMcpDiscoveryPhase { INITIAL, READY, UNAVAILABLE }

internal sealed interface PhoneMcpDiscoveryPresentation {
    data object None : PhoneMcpDiscoveryPresentation
    data class Busy(val operationId: Long) : PhoneMcpDiscoveryPresentation
    data object Empty : PhoneMcpDiscoveryPresentation
    data object Unavailable : PhoneMcpDiscoveryPresentation
}

/** An Initial phase alone is not proof of active work. Preserve empty/error
 * guidance; only an admitted, visible discovery can own a progress indicator. */
internal fun phoneMcpDiscoveryPresentation(
    phase: PhoneMcpDiscoveryPhase, operationId: Long?, presentationActive: Boolean, rowsEmpty: Boolean,
): PhoneMcpDiscoveryPresentation = when (phase) {
    PhoneMcpDiscoveryPhase.INITIAL ->
        if (presentationActive && operationId != null) PhoneMcpDiscoveryPresentation.Busy(operationId)
        else PhoneMcpDiscoveryPresentation.None
    PhoneMcpDiscoveryPhase.READY ->
        if (rowsEmpty) PhoneMcpDiscoveryPresentation.Empty else PhoneMcpDiscoveryPresentation.None
    PhoneMcpDiscoveryPhase.UNAVAILABLE -> PhoneMcpDiscoveryPresentation.Unavailable
}

/**
 * Read-only provider discovery must not occupy the credential/consent worker.
 * Refresh, invalidate, close and delivery are confined to the owning UI thread.
 * The read closure must retain only application-scoped dependencies.
 */
internal class PhoneMcpProviderDiscovery<T>(
    private val delivery: Executor,
    private val read: () -> T,
    onResult: (Result<T>) -> Unit,
) : AutoCloseable {
    private val worker = newIdleSerialWorker()
    private var publish: ((Result<T>) -> Unit)? = onResult
    private var generation = 0L
    private var pending: FutureTask<Unit>? = null
    // Main-thread owner identity, retained until exact delivery or retirement.
    val activeOperationId: Long? get() = generation.takeIf { pending != null && publish != null }

    fun refresh(force: Boolean = false) {
        if (publish == null || (pending != null && !force)) return
        invalidate()
        val admitted = generation
        val task = FutureTask<Unit> {
            val result = runCatching(read)
            delivery.execute {
                if (admitted == generation) {
                    pending = null
                    publish?.invoke(result)
                }
            }
        }
        pending = task
        worker.execute(task)
    }

    /** Retire queued/running results without interrupting another provider operation. */
    fun invalidate() {
        ++generation
        pending?.let { it.cancel(false); worker.remove(it) }
        pending = null
    }

    override fun close() {
        publish = null
        invalidate()
        worker.shutdownNow()
    }
}
