package dev.aicore.app.phone

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Serial tunnel work. Delayed work keeps its scheduler until it actually drains. */
internal class PhoneTunnelScheduler(
    private val stopped: () -> Boolean,
    private val createWorker: () -> ScheduledExecutorService = { Executors.newSingleThreadScheduledExecutor() },
) {
    private val lock = Any()
    private var worker: ScheduledExecutorService? = null
    private var pending = 0

    fun execute(work: () -> Unit) = schedule(work, 0, TimeUnit.NANOSECONDS)

    fun schedule(work: () -> Unit, delay: Long, unit: TimeUnit) {
        synchronized(lock) {
            val current = worker ?: createWorker().also { worker = it }
            pending++
            try {
                current.schedule({
                    try {
                        work()
                    } finally {
                        synchronized(lock) {
                            pending--
                            retireIfStopped(current)
                        }
                    }
                }, delay, unit)
            } catch (failure: RuntimeException) {
                pending--
                retireIfStopped(current)
                throw failure
            }
        }
    }

    private fun retireIfStopped(current: ScheduledExecutorService) {
        if (worker === current && pending == 0 && stopped()) {
            // The last owner callback has returned. Admission shares this lock,
            // so a new Start either queues here before retirement or creates a
            // fresh scheduler afterward. Never interrupt cleanup or drop timers.
            current.shutdown()
            worker = null
        }
    }
}
