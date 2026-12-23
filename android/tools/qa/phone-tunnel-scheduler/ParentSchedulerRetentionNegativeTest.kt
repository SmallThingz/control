package dev.aicore.app.phone

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Deliberate negative control: exact parent factory strategy, NOT the Android singleton. */
class ParentSchedulerRetentionNegativeTest {
    @Test fun parentFactoryDoesNotRetireAfterStoppedWorkDrains() {
        val worker = Executors.newSingleThreadScheduledExecutor()
        try {
            val done = CountDownLatch(1)
            worker.execute { done.countDown() }
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertTrue("PARENT_NEGATIVE: fixed scheduler retains idle worker", worker.awaitTermination(150, TimeUnit.MILLISECONDS))
        } finally {
            worker.shutdownNow() // This fixture owns the instance; never production static state.
            assertTrue(worker.awaitTermination(2, TimeUnit.SECONDS))
        }
    }
}
