package app.smallthingz.injector

import java.io.IOException
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import org.junit.Assert.*
import org.junit.Test

class InstalledApplicationCatalogTest {
    private class QueuedDispatcher : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }
        fun runNext() = tasks.removeFirst().run()
    }

    @Test fun retryDuringFailureEmissionStartsOneReplacementAndRetainsPartialCatalog() {
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val state = MutableStateFlow(ApplicationCatalogState())
        fun app(name: String) = SelectableApplication(name, name, 10123, false,
            SensorEvidence.CODE, setOf(name))
        val partial = ApplicationCatalog(listOf(app("test.cached")), null)
        val complete = ApplicationCatalog(partial.apps + app("test.new"), null)
        var current: Job? = null
        var firstWorker: Job? = null
        var replacement: Job? = null
        var loads = 0
        var retried = false
        var failureWhileCurrentWorkerActive = false
        var replacementCoalesced = false
        var failureCatalog: ApplicationCatalog? = null

        fun observe() {
            current = startApplicationCatalogLoad(current, state, scope) { publish ->
                loads++
                if (loads == 1) {
                    firstWorker = currentCoroutineContext().job
                    publish(partial)
                    throw IOException("Inventory failed after publishing cached apps")
                }
                complete
            }
        }

        try {
            // This collector runs inside the worker's failure publication, before it can return.
            // The queued worker dispatcher makes that interleaving deterministic without sleeps.
            scope.launch(Dispatchers.Unconfined) {
                state.collect { snapshot ->
                    if (snapshot.error != null && !retried) {
                        retried = true
                        failureWhileCurrentWorkerActive = current === firstWorker && firstWorker?.isActive == true
                        failureCatalog = snapshot.catalog
                        observe()
                        replacement = current
                        observe()
                        replacementCoalesced = current === replacement
                    }
                }
            }
            observe()
            assertEquals(1, dispatcher.tasks.size)
            dispatcher.runNext()

            assertTrue("Retry must occur before the failing current worker completes", failureWhileCurrentWorkerActive)
            assertSame(partial, failureCatalog)
            // The original active-job-only guard queues zero replacements at this exact point.
            assertEquals("Immediate retry must enqueue exactly one replacement", 1, dispatcher.tasks.size)
            assertNotSame(firstWorker, replacement)
            assertTrue(replacementCoalesced)
            assertTrue(replacement?.isActive == true)
            assertSame(partial, state.value.catalog)
            assertTrue(state.value.loading)
            assertNull(state.value.error)
            assertEquals(1, loads)

            dispatcher.runNext()
            assertEquals(2, loads)
            assertEquals(ApplicationCatalogState(complete, loading = false), state.value)
            assertTrue(dispatcher.tasks.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
