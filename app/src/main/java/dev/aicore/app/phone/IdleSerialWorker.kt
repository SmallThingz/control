package dev.aicore.app.phone

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Each owner gets an independent FIFO worker; only an empty, idle worker can time out. */
internal fun newIdleSerialWorker(): ThreadPoolExecutor =
    ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()).apply {
        // Release the thread between infrequent tasks without interrupting work or closing the pool.
        // Owners retain their existing graceful shutdown or shutdownNow policy.
        allowCoreThreadTimeOut(true)
    }
