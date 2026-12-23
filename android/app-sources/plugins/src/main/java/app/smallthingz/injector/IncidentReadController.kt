package app.smallthingz.injector

/**
 * UI-owned read recovery, shared by history and the Home alert. All methods and scheduled /
 * dispatched callbacks run on the owner thread; only [read] runs on [execute]. A new refresh
 * invalidates older completions immediately, including during the debounce before its read.
 * Like Reverb's IncidentHistoryController, a failed revision retries until success, with
 * 500ms exponential backoff capped at 30s. Stopping cancels retries, not accepted mutations.
 */
internal class IncidentReadController<T>(
    private val read: () -> T,
    private val execute: (() -> Unit) -> Unit,
    private val dispatch: (() -> Unit) -> Unit,
    private val schedule: (Long, () -> Unit) -> AutoCloseable,
    private val onResult: (Result<T>) -> Unit,
) {
    private var active = false
    private var destroyed = false
    private var generation = 0L
    private var pending: AutoCloseable? = null

    fun start() {
        if (destroyed || active) return
        active = true
        refresh()
    }

    fun refresh() {
        if (!active || destroyed) return
        val request = ++generation
        pending?.close()
        enqueue(request, 0L, INITIAL_RETRY_MILLIS)
    }

    fun stop() {
        active = false
        ++generation
        pending?.close()
        pending = null
    }

    fun destroy() {
        stop()
        destroyed = true
    }

    private fun admits(request: Long) = active && !destroyed && generation == request

    private fun enqueue(request: Long, delay: Long, retryDelay: Long) {
        pending = schedule(delay) {
            if (admits(request)) {
                pending = null
                execute {
                    val result = runCatching(read)
                    dispatch {
                        if (admits(request)) {
                            onResult(result)
                            // Publishing can stop or refresh the owner reentrantly.
                            if (result.isFailure && admits(request)) {
                                enqueue(request, retryDelay, (retryDelay * 2).coerceAtMost(MAX_RETRY_MILLIS))
                            }
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val INITIAL_RETRY_MILLIS = 500L
        const val MAX_RETRY_MILLIS = 30_000L
    }
}
