package dev.aicore.app.phone

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTransferQueueTest {
    @Test fun blockedMaintenanceCannotDelayPendingOrActiveDeadlines() {
        val workers = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
        val schedulers = PhoneTransferSchedulers()
        val maintenanceStarted = CountDownLatch(1)
        val workerStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            schedulers.maintenance.execute { maintenanceStarted.countDown(); release.await() }
            workers.execute { workerStarted.countDown(); release.await() }
            assertTrue(maintenanceStarted.await(2, SECONDS))
            assertTrue(workerStarted.await(2, SECONDS))
            val queue = PhoneTransferQueue(workers, schedulers.deadlines)
            val pendingExpired = CountDownLatch(1)
            val activeExpired = CountDownLatch(1)
            val cleanupDone = CountDownLatch(1)
            val chargedRelease = AtomicLong()
            val reservation = PhoneSnapshotReservation(4096) { chargedRelease.addAndGet(it) }
            queue.enqueue(25, pendingExpired::countDown) { error("Expired pending transfer ran") }
            schedulers.deadlines.schedule({
                check(reservation.beginRetirement())
                schedulers.maintenance.execute {
                    check(reservation.retire {})
                    cleanupDone.countDown()
                }
                activeExpired.countDown()
            }, 25, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(pendingExpired.await(2, SECONDS))
            assertTrue(activeExpired.await(2, SECONDS))
            assertTrue(reservation.retired)
            assertEquals(0L, chargedRelease.get())
            assertEquals(1L, release.count)
            assertEquals(0, workers.queue.size)
            release.countDown()
            assertTrue(cleanupDone.await(2, SECONDS))
            assertEquals(4096L, chargedRelease.get())
        } finally {
            release.countDown()
            workers.shutdownNow()
            schedulers.deadlines.shutdownNow()
            schedulers.maintenance.shutdownNow()
        }
    }

    @Test fun queuedTransfersAreAcceptedAndRemovedOnCancelOrExpiry() {
        val workers = ScheduledThreadPoolExecutor(2).apply { removeOnCancelPolicy = true }
        val timer = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        try {
            repeat(2) {
                workers.execute {
                    started.countDown()
                    release.await()
                }
            }
            assertTrue(started.await(2, SECONDS))

            val queue = PhoneTransferQueue(workers, timer)
            val completed = CountDownLatch(5)
            val discarded = AtomicInteger()
            val submissions = List(6) {
                queue.enqueue(30_000, { discarded.incrementAndGet() }, completed::countDown)
            }
            assertEquals(6, workers.queue.size)
            submissions.first()()
            submissions.first()()
            assertEquals(1, discarded.get())
            assertEquals(5, workers.queue.size)

            val expired = CountDownLatch(1)
            queue.enqueue(25, {
                discarded.incrementAndGet()
                expired.countDown()
            }) { error("Expired transfer ran") }
            assertTrue(expired.await(2, SECONDS))
            assertEquals(2, discarded.get())
            assertEquals(5, workers.queue.size)

            release.countDown()
            assertTrue(completed.await(2, SECONDS))
            assertEquals(0, workers.queue.size)
            assertEquals(0, timer.queue.size)
        } finally {
            release.countDown()
            workers.shutdownNow()
            timer.shutdownNow()
        }
    }
}
