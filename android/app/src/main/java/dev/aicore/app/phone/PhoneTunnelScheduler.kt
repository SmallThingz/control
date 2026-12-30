package dev.aicore.app.phone

import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Serial tunnel work. Only an explicitly retired, not-yet-claimed timer may
 * be cancelled; cleanup and claimed execution keep their original owner. */
internal class PhoneTunnelScheduler(
    private val stopped: () -> Boolean,
    private val createWorker: () -> ScheduledExecutorService = { ScheduledThreadPoolExecutor(1) },
) {
    interface Timer { fun cancel(): Boolean }
    private enum class Phase { QUEUED, RUNNING, FINISHED }
    private val lock = Any()
    private var worker: ScheduledExecutorService? = null
    private var pending = 0

    private inner class Work(val owner: ScheduledExecutorService, val work: () -> Unit) : Timer {
        private var phase = Phase.QUEUED
        var future: ScheduledFuture<*>? = null // scheduler lock only

        fun run() {
            synchronized(lock) {
                if (phase != Phase.QUEUED) return
                phase = Phase.RUNNING
            }
            try { work() } finally {
                synchronized(lock) {
                    check(phase == Phase.RUNNING)
                    phase = Phase.FINISHED
                    pending--
                    retireIfStopped(owner)
                }
            }
        }

        override fun cancel(): Boolean = synchronized(lock) {
            if (phase != Phase.QUEUED) return false
            phase = Phase.FINISHED
            future?.cancel(false)
            pending--
            retireIfStopped(owner)
            true
        }
    }

    fun execute(work: () -> Unit) { schedule(work, 0, TimeUnit.NANOSECONDS) }

    fun schedule(work: () -> Unit, delay: Long, unit: TimeUnit): Timer = synchronized(lock) {
        val current = worker ?: createWorker().also {
            (it as? ScheduledThreadPoolExecutor)?.removeOnCancelPolicy = true
            worker = it
        }
        val ticket = Work(current, work)
        pending++
        try {
            ticket.future = current.schedule(Runnable { ticket.run() }, delay, unit)
            ticket
        } catch (failure: RuntimeException) {
            ticket.cancel()
            throw failure
        }
    }

    private fun retireIfStopped(current: ScheduledExecutorService) {
        if (worker === current && pending == 0 && stopped()) {
            // Exact owner callback has returned or its obsolete timer was
            // cancelled before claim. New admission shares this same lock.
            current.shutdown()
            worker = null
        }
    }
}

/** One timer owned by the serial tunnel worker. A replacement can cancel
 * only its exact old queued callback, never another owner's work. */
internal class PhoneTunnelTimerSlot {
    private var current: PhoneTunnelScheduler.Timer? = null

    fun retire() {
        val previous = current
        current = null
        previous?.cancel()
    }

    fun replace(scheduler: PhoneTunnelScheduler, delay: Long, unit: TimeUnit, work: () -> Unit) {
        retire()
        lateinit var original: PhoneTunnelScheduler.Timer
        original = scheduler.schedule({
            if (current === original) {
                current = null
                work()
            }
        }, delay, unit)
        current = original
    }
}
