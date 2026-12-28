package dev.aicore.app.phone

import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit.MILLISECONDS

/** Deadline claims stay independent of storage/permission maintenance. */
internal class PhoneTransferSchedulers {
    val deadlines = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    val maintenance = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
}

/** Pending transfers expire even if all I/O workers are busy. */
internal class PhoneTransferQueue(
    private val workers: ScheduledThreadPoolExecutor,
    private val timer: ScheduledThreadPoolExecutor,
) {
    fun enqueue(remainingMillis: Long, discard: () -> Unit, work: () -> Unit): () -> Unit {
        val lock = Any()
        var pending = true
        lateinit var queued: Future<*>
        lateinit var expiry: Future<*>

        fun claim(): Boolean = synchronized(lock) {
            if (!pending) return false
            pending = false
            expiry.cancel(false)
            true
        }

        fun cancel() {
            if (claim()) {
                queued.cancel(false)
                discard()
            }
        }

        synchronized(lock) {
            queued = workers.submit { if (claim()) work() }
            expiry = timer.schedule(::cancel, remainingMillis, MILLISECONDS)
        }
        return ::cancel
    }
}
