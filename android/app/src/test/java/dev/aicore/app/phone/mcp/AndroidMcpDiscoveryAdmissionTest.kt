package dev.aicore.app.phone.mcp

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The production completion boundary and real route registry, with controlled package/tool responses. */
class AndroidMcpDiscoveryAdmissionTest {
    @Test fun emptyCatalogSucceedsWithoutAnUnlockedPackageSnapshotOrToolsRequests() {
        val routes = emptyList<AndroidMcpRoute>()
        var collections = 0
        var toolRequests = 0
        val result = completeAndroidMcpDiscovery(
            routes, { true },
            installedIdentities = { throw AndroidMcpException("provider_unavailable") },
            isCurrent = { error("An empty catalog has no route to validate") },
        ) {
            collections++
            routes.map { toolRequests++; "tools:${it.providerId}" }
        }

        assertTrue(result.isEmpty())
        assertEquals(1, collections)
        assertEquals(0, toolRequests)
    }

    @Test fun emptyCatalogStillRejectsAdmissionLossBeforeOrDuringCollection() {
        for (withdrawBeforeCollection in listOf(true, false)) {
            var allowed = !withdrawBeforeCollection
            var collections = 0
            val failure = assertThrows(AndroidMcpException::class.java) {
                completeAndroidMcpDiscovery(
                    emptyList(), { allowed },
                    installedIdentities = { error("An empty catalog must not scan packages") },
                    isCurrent = { error("An empty catalog must not inspect routes") },
                ) {
                    collections++
                    allowed = false
                    emptyList<String>()
                }
            }
            assertEquals("provider_forbidden", failure.code)
            assertEquals(if (withdrawBeforeCollection) 0 else 1, collections)
        }
    }

    @Test fun removalWhileLaterToolsAreBlockedRejectsTheWholeCatalog() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            fixture.installed.remove(fixture.first.providerId)
            // Package removal alone has not revoked the local opt-in or route.
            assertTrue(fixture.state.isCurrent(fixture.first))
            fixture.release.countDown()
            assertFailure("provider_changed", result)
            assertTrue(fixture.state.isCurrent(fixture.first))
        }
    }

    @Test fun replacementWhileLaterToolsAreBlockedCannotPublishTheOldIdentity() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            fixture.installed[fixture.first.providerId] = "new-installation:new-signer"
            assertTrue(fixture.state.isCurrent(fixture.first))
            fixture.release.countDown()
            assertFailure("provider_changed", result)
            assertEquals(fixture.first.identity, fixture.state.capture(fixture.first.providerId)?.identity)
        }
    }

    @Test fun localRevocationAndReenableCannotReviveTheCapturedRoute() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            assertTrue(fixture.state.disable(fixture.first.providerId))
            assertTrue(fixture.state.completeEnable(fixture.state.beginEnable(
                fixture.first.providerId, fixture.first.identity,
            )))
            val replacement = requireNotNull(fixture.state.capture(fixture.first.providerId))
            fixture.release.countDown()
            assertFailure("provider_disabled", result)
            assertNull(fixture.state.lookup(fixture.first.providerId, fixture.first.reference))
            assertTrue(fixture.state.isCurrent(replacement))
        }
    }

    @Test fun admissionWithdrawalWhileToolsAreBlockedDoesNotPublishOrScanPackages() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            fixture.allowed.set(false)
            fixture.release.countDown()
            assertFailure("provider_forbidden", result)
            assertEquals(0, fixture.snapshots)
        }
    }

    @Test fun unchangedInstallationsPublishTheCollectedResultWithoutRepeatingTools() {
        val fixture = Fixture()
        fixture.whileLaterToolsBlocked { result ->
            fixture.release.countDown()
            assertSame(fixture.catalog, result.get(5, TimeUnit.SECONDS))
            assertEquals(listOf(fixture.first, fixture.second), fixture.toolRequests)
            assertEquals(1, fixture.snapshots)
        }
    }

    @Test fun collectionFailureIsPreservedWithoutARecoveryScanOrRetry() {
        val fixture = Fixture()
        val tooLarge = AndroidMcpException("provider_result_too_large")
        val failure = assertThrows(AndroidMcpException::class.java) {
            completeAndroidMcpDiscovery(
                fixture.routes, { true }, { error("No scan after failed collection") },
                fixture.state::isCurrent,
            ) { throw tooLarge }
        }
        assertSame(tooLarge, failure)
    }

    @Test fun snapshotFailureDoesNotPublishSuccessfullyCollectedTools() {
        val fixture = Fixture()
        val unavailable = AndroidMcpException("provider_unavailable")
        var collected = false
        val failure = assertThrows(AndroidMcpException::class.java) {
            completeAndroidMcpDiscovery(
                fixture.routes, { true }, { throw unavailable }, fixture.state::isCurrent,
            ) { collected = true; fixture.catalog }
        }
        assertTrue(collected)
        assertSame(unavailable, failure)
    }

    @Test fun admissionLostDuringFinalRouteChecksStillRejectsPublication() {
        val fixture = Fixture()
        val failure = assertThrows(AndroidMcpException::class.java) {
            completeAndroidMcpDiscovery(
                listOf(fixture.first), fixture.allowed::get, { fixture.installed.toMap() },
                isCurrent = { fixture.allowed.set(false); fixture.state.isCurrent(it) },
            ) { fixture.catalog }
        }
        assertEquals("provider_forbidden", failure.code)
    }

    private fun assertFailure(code: String, result: Future<*>) {
        val failure = assertThrows(ExecutionException::class.java) { result.get(5, TimeUnit.SECONDS) }
        assertEquals(code, (failure.cause as AndroidMcpException).code)
    }

    private class Fixture {
        private val saved = mutableMapOf<String, String>()
        private var reference = 0
        val state = AndroidMcpState(
            load = saved::get,
            save = { id, identity ->
                if (identity == null) saved.remove(id) else saved[id] = identity
                true
            },
            newReference = { (++reference).toString(16).padStart(32, '0') },
        )
        val first = authorize("a")
        val second = authorize("b")
        val routes = listOf(first, second)
        val installed = routes.associate { it.providerId to it.identity }.toMutableMap()
        val allowed = AtomicBoolean(true)
        val release = CountDownLatch(1)
        private val laterToolsEntered = CountDownLatch(1)
        val catalog = Any()
        val toolRequests = mutableListOf<AndroidMcpRoute>()
        var snapshots = 0

        private fun authorize(name: String): AndroidMcpRoute {
            val id = "example.$name/example.$name.Provider"
            check(state.completeEnable(state.beginEnable(id, "installed:$id")))
            return requireNotNull(state.capture(id))
        }

        fun whileLaterToolsBlocked(verify: (Future<Any>) -> Unit) {
            val worker = Executors.newSingleThreadExecutor { task -> Thread(task).apply { isDaemon = true } }
            try {
                val result = worker.submit<Any> {
                    completeAndroidMcpDiscovery(
                        routes, allowed::get,
                        installedIdentities = { snapshots++; installed.toMap() },
                        isCurrent = state::isCurrent,
                    ) {
                        routes.forEach { route ->
                            toolRequests += route
                            if (route == second) {
                                laterToolsEntered.countDown()
                                check(release.await(5, TimeUnit.SECONDS)) { "Tools response was never released" }
                            }
                        }
                        catalog
                    }
                }
                assertTrue("B must be waiting for its tools response", laterToolsEntered.await(5, TimeUnit.SECONDS))
                assertFalse("No catalog may publish while B is blocked", result.isDone)
                assertEquals(listOf(first, second), toolRequests)
                verify(result)
            } finally {
                release.countDown()
                worker.shutdownNow()
                assertTrue("Discovery worker must exit", worker.awaitTermination(5, TimeUnit.SECONDS))
            }
        }
    }
}
