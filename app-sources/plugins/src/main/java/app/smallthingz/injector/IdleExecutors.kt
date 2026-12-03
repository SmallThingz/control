package app.smallthingz.injector

import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Fixed UI-work parallelism and FIFO queuing, with threads released between bursts of work. */
internal fun idleUiExecutor(
    parallelism: Int = 1,
    keepAlive: Long = 30,
    timeUnit: TimeUnit = TimeUnit.SECONDS,
    threadFactory: ThreadFactory = Executors.defaultThreadFactory(),
): ThreadPoolExecutor = ThreadPoolExecutor(
    parallelism,
    parallelism,
    keepAlive,
    timeUnit,
    LinkedBlockingQueue<Runnable>(),
    threadFactory,
).apply { allowCoreThreadTimeOut(true) }
