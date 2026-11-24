package dev.aicore.app.phone

import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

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
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>())
    private var publish: ((Result<T>) -> Unit)? = onResult
    private var generation = 0L
    private var pending: FutureTask<Unit>? = null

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
