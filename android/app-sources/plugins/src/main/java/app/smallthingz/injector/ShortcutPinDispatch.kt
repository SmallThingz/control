package app.smallthingz.injector

import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Only preparation and the launcher binder run on the worker. All admission and feedback
 * stays on the owning main thread. The admitted binder action is irrevocable once enqueued. */
class ShortcutPinDispatch(
    private val worker: Executor,
    private val onMain: ((() -> Unit) -> Unit),
) {
    fun interface Prepare<T> {
        @WorkerThread fun prepare(): T?
    }

    fun interface Request<T> {
        @WorkerThread fun request(value: T): Boolean
    }

    @MainThread
    fun <T : Any> enqueue(current: () -> Boolean, failed: () -> Unit,
        prepare: Prepare<T>, request: Request<T>) {
        if (!current()) return
        fun submit(work: () -> Unit): Boolean = try {
            worker.execute(work)
            true
        } catch (_: RejectedExecutionException) { false }
        if (!submit {
            val prepared = runCatching { prepare.prepare() }.getOrNull()
            onMain admit@ {
                if (!current()) return@admit
                if (prepared == null) {
                    failed()
                    return@admit
                }
                if (!submit {
                    val accepted = runCatching { request.request(prepared) }.getOrDefault(false)
                    onMain { if (!accepted && current()) failed() }
                }) failed()
            }
        }) failed()
    }
}

private val shortcutPinWorker by lazy {
    ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(2)).apply {
        allowCoreThreadTimeOut(true)
    }
}

/** Create a host-owned admission adapter. The shared bounded worker expires while idle. */
@MainThread
fun shortcutPinDispatch(): ShortcutPinDispatch {
    val main = Handler(Looper.getMainLooper())
    return ShortcutPinDispatch(shortcutPinWorker) { action -> main.post(action) }
}
