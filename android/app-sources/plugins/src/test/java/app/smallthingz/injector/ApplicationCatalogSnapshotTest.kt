package app.smallthingz.injector

import java.io.IOException
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class ApplicationCatalogSnapshotTest {
    private class QueuedDispatcher : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun runNext() = tasks.removeFirst().run()
    }

    private class Inventory : AutoCloseable {
        val dispatcher = QueuedDispatcher()
        private val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val state = MutableStateFlow(ApplicationCatalogState())
        var job: Job? = null
        var loads = 0
        var load: suspend (suspend (ApplicationCatalog) -> Unit) -> ApplicationCatalog = {
            throw IOException("Inventory unavailable")
        }

        fun observe() {
            job = startApplicationCatalogLoad(job, state, scope) { publish ->
                loads++
                load(publish)
            }
        }

        fun read(refresh: Boolean = false) =
            readApplicationCatalogSnapshot(state, job != null, refresh, ::observe)

        override fun close() = scope.cancel()
    }

    @Test fun firstReadStartsOnceAndFailedInitialLoadStaysVisibleAcrossPolls() {
        Inventory().use { inventory ->
            assertTrue(inventory.read().loading)
            val firstJob = inventory.job
            repeat(3) {
                assertTrue(inventory.read().loading)
                assertSame(firstJob, inventory.job)
            }
            assertEquals(1, inventory.dispatcher.tasks.size)
            inventory.dispatcher.runNext()
            val failed = inventory.state.value
            assertNull(failed.catalog)
            assertFalse(failed.loading)
            assertEquals("Apps could not be read.", failed.error)
            repeat(3) { assertSame(failed, inventory.read()) }
            assertSame(firstJob, inventory.job)
            assertEquals(1, inventory.loads)
            assertTrue(inventory.dispatcher.tasks.isEmpty())
        }
    }

    @Test fun explicitRefreshRetriesFailureAndSuccessfulEmptyInventoryDoesNotReload() {
        Inventory().use { inventory ->
            inventory.read()
            inventory.dispatcher.runNext()
            val failedJob = inventory.job
            val empty = ApplicationCatalog(emptyList(), null)
            inventory.load = { empty }
            val refreshing = inventory.read(refresh = true)
            assertTrue(refreshing.loading)
            assertNull(refreshing.error)
            assertNotSame(failedJob, inventory.job)
            // An explicit refresh while the retry is active still uses the existing worker.
            val retry = inventory.job
            inventory.read(refresh = true)
            assertSame(retry, inventory.job)
            assertEquals(1, inventory.dispatcher.tasks.size)
            inventory.dispatcher.runNext()
            repeat(3) {
                val loaded = inventory.read()
                assertSame(empty, loaded.catalog)
                assertFalse(loaded.loading)
                assertNull(loaded.error)
            }
            assertEquals(2, inventory.loads)
            assertTrue(inventory.dispatcher.tasks.isEmpty())
        }
    }

    @Test fun partialFailureRemainsVisibleAndExplicitUiObserveCanStillRetry() {
        Inventory().use { inventory ->
            val app = SelectableApplication("example.app", "Example", 10001, false,
                SensorEvidence.CODE, setOf("example.app"))
            val partial = ApplicationCatalog(listOf(app), "Cached results")
            inventory.load = { publish ->
                publish(partial)
                throw IOException("Remaining apps unavailable")
            }
            inventory.read()
            inventory.dispatcher.runNext()
            val failed = inventory.state.value
            repeat(3) {
                assertSame(failed, inventory.read())
                assertSame(partial, inventory.read().catalog)
            }
            assertFalse(failed.loading)
            assertNotNull(failed.error)
            assertTrue(inventory.dispatcher.tasks.isEmpty())
            inventory.load = { partial }
            inventory.observe()
            assertTrue(inventory.state.value.loading)
            assertNull(inventory.state.value.error)
            assertSame(partial, inventory.state.value.catalog)
            inventory.dispatcher.runNext()
            assertEquals(2, inventory.loads)
            assertEquals(ApplicationCatalogState(partial, loading = false), inventory.read())
        }
    }
}
