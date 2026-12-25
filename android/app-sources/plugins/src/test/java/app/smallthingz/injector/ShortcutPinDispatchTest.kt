package app.smallthingz.injector

import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.junit.Assert.*
import org.junit.Test

class ShortcutPinDispatchTest {
    private class Queues {
        val worker = ArrayDeque<Runnable>()
        val main = ArrayDeque<() -> Unit>()
        var onWorker = false
        var current = true
        var failures = 0
        var prepared = 0
        var requested = 0
        var rejectWorker = false
        val dispatch = ShortcutPinDispatch(Executor { task ->
            if (rejectWorker) throw RejectedExecutionException()
            worker.addLast(task)
        }) { task -> main.addLast(task) }

        fun enqueue(prepareValue: String? = "ready", accept: Boolean = true) {
            dispatch.enqueue(
                current = { assertFalse(onWorker); current },
                failed = { assertFalse(onWorker); failures++ },
                prepare = ShortcutPinDispatch.Prepare {
                    assertTrue(onWorker)
                    prepared++
                    prepareValue
                },
                request = ShortcutPinDispatch.Request {
                    assertTrue(onWorker)
                    assertEquals("ready", it)
                    requested++
                    accept
                },
            )
        }

        fun runWorker() {
            onWorker = true
            try { worker.removeFirst().run() } finally { onWorker = false }
        }
        fun runMain() {
            assertFalse(onWorker)
            main.removeFirst()()
        }
    }

    @Test fun pageLossBeforeMainAdmissionNeverDispatchesLauncherRequest() {
        val q = Queues()
        q.enqueue()
        q.runWorker()
        q.current = false
        q.runMain()
        assertEquals(1, q.prepared)
        assertEquals(0, q.requested)
        assertEquals(0, q.failures)
        assertTrue(q.worker.isEmpty())
    }

    @Test fun admittedRequestRunsOnlyOnWorkerAndLateFailureNeverTouchesStaleUi() {
        val q = Queues()
        q.enqueue(accept = false)
        q.runWorker()
        q.runMain()
        q.runWorker()
        q.current = false
        q.runMain()
        assertEquals(1, q.requested)
        assertEquals(0, q.failures)
        val live = Queues()
        live.enqueue(accept = false)
        live.runWorker()
        live.runMain()
        live.runWorker()
        live.runMain()
        assertEquals(1, live.requested)
        assertEquals(1, live.failures)
    }

    @Test fun initialAndSecondEnqueueRejectionAndFailedPreparationAreNotRetried() {
        val initial = Queues()
        initial.rejectWorker = true
        initial.enqueue()
        assertEquals(1, initial.failures)
        assertEquals(0, initial.prepared)
        val after = Queues()
        after.enqueue()
        after.runWorker()
        after.rejectWorker = true
        after.runMain()
        assertEquals(1, after.failures)
        assertEquals(0, after.requested)
        val failed = Queues()
        failed.enqueue(prepareValue = null)
        failed.runWorker()
        failed.runMain()
        assertEquals(1, failed.failures)
        assertEquals(0, failed.requested)
        assertTrue(failed.worker.isEmpty())
    }

    @Test fun successfulRequestAndInactiveInitialOwnerHaveNoFailure() {
        val q = Queues()
        q.enqueue()
        q.runWorker()
        q.runMain()
        q.runWorker()
        q.runMain()
        assertEquals(1, q.requested)
        assertEquals(0, q.failures)
        q.current = false
        q.enqueue()
        assertTrue(q.worker.isEmpty())
        assertEquals(1, q.prepared)
    }
}
