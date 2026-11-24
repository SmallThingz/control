package dev.aicore.app.phone.mcp

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests the production remote query loop, not Android binding or PackageManager behavior. */
class AndroidMcpPluginQueryBudgetTest {
    @Test fun activeQueryReturnsWithoutStartingBlockedThirtyThirdProvider() {
        val registry = Registry()
        val providers = (1..33).map(::provider)
        val authorized = providers.associate { it.id to registry.authorize(it) }
        val blocked = BlockingAccess()
        val queried = mutableListOf<String>()

        withQuery({
            queryRemoteAndroidMcpProviders(providers, { true }) { provider ->
                queried.add(provider.id)
                if (provider == providers.last()) blocked.await()
                authorized.getValue(provider.id).takeIf { registry.state.isCurrent(it.route) }
            }
        }) { result ->
            assertEquals(providers.take(32).map { it.id }, result.get(5, TimeUnit.SECONDS).map { it.id })
            assertEquals(providers.take(32).map { it.id }, queried)
            assertFalse(blocked.entered())
        }
    }

    @Test fun activeQueryCountsAuthorizedResultsRatherThanDeniedInstallations() {
        val registry = Registry()
        val denied = (1..3).map(::provider)
        val granted = (4..35).map(::provider)
        val tail = provider(36)
        // All are locally opted in; only the granted rows represent successful provider access checks.
        denied.forEach(registry::authorize)
        val authorized = granted.associate { it.id to registry.authorize(it) }
        val blocked = BlockingAccess()
        val queried = mutableListOf<String>()

        withQuery({
            queryRemoteAndroidMcpProviders(denied + granted + tail, { true }) { provider ->
                queried.add(provider.id)
                if (provider == tail) blocked.await()
                authorized[provider.id]?.takeIf { registry.state.isCurrent(it.route) }
            }
        }) { result ->
            assertEquals(granted.map { it.id }, result.get(5, TimeUnit.SECONDS).map { it.id })
            assertEquals((denied + granted).map { it.id }, queried)
            assertFalse(blocked.entered())
        }
    }

    @Test fun inactiveQueryReturnsWithoutStartingBlockedThirtyThirdProvider() {
        val registry = Registry()
        val providers = (1..33).map(::provider)
        // Local opt-in with denied access must still count as an inactive result.
        providers.forEach(registry::authorize)
        val blocked = BlockingAccess()

        withQuery({
            queryRemoteAndroidMcpProviders(providers, { true }) { provider ->
                if (provider == providers.last()) blocked.await()
                inactiveAndroidMcpProviders(listOf(provider), emptyList(), registry.state::isCurrent, { true })
                    .singleOrNull()
            }
        }) { result ->
            assertEquals(providers.take(32), result.get(5, TimeUnit.SECONDS))
            assertFalse(blocked.entered())
        }
    }

    @Test fun inactiveQueryDoesNotMistakeUnqueriedAuthorizedProvidersForInactive() {
        val registry = Registry()
        val granted = (1..33).map(::provider)
        val denied = (34..65).map(::provider)
        val tail = provider(66)
        val authorized = granted.associate { it.id to registry.authorize(it) }
        denied.forEach(registry::authorize)
        val queried = mutableListOf<String>()
        val blocked = BlockingAccess()

        withQuery({
            queryRemoteAndroidMcpProviders(granted + denied + tail, { true }) { provider ->
                queried.add(provider.id)
                if (provider == tail) blocked.await()
                inactiveAndroidMcpProviders(listOf(provider), listOfNotNull(authorized[provider.id]),
                    registry.state::isCurrent, { true }).singleOrNull()
            }
        }) { result ->
            assertEquals(denied, result.get(5, TimeUnit.SECONDS))
            assertEquals((granted + denied).map { it.id }, queried)
            assertFalse(blocked.entered())
        }
    }

    @Test fun inactiveQueryMustWaitForAccessClassificationBeforeCountingItsLastResult() {
        val registry = Registry()
        val inactive = (1..31).map { provider(it).copy(enabled = false) }
        val pending = provider(32)
        registry.authorize(pending)
        val blocked = BlockingAccess()

        withQuery({
            queryRemoteAndroidMcpProviders(inactive + pending, { true }) { provider ->
                if (provider == pending) blocked.await()
                // A denied access response is available only after the pending provider is released.
                inactiveAndroidMcpProviders(listOf(provider), emptyList(), registry.state::isCurrent, { true })
                    .singleOrNull()
            }
        }) { result ->
            assertTrue("The access check must run before the provider can be classified", blocked.awaitEntry())
            assertFalse("No inactive result may be invented while access is pending", result.isDone)
            blocked.release()
            assertEquals(inactive + pending, result.get(5, TimeUnit.SECONDS))
        }
    }

    @Test fun providersExcludedByClassificationDoNotConsumeOutputSlots() {
        val unavailable = (1..40).map(::provider)
        val eligible = (41..72).map(::provider)
        val queried = mutableListOf<String>()

        val result = queryRemoteAndroidMcpProviders(unavailable + eligible, { true }) { provider ->
            queried.add(provider.id)
            provider.takeIf { it in eligible }
        }

        assertEquals(eligible, result)
        assertEquals((unavailable + eligible).map { it.id }, queried)
    }

    @Test fun admissionRejectionDoesNotInspectEvenTheFirstInstallation() {
        var inspected = false
        val installed = Iterable<AndroidMcpProvider> {
            inspected = true
            listOf(provider(1)).iterator()
        }

        val failure = assertThrows(AndroidMcpException::class.java) {
            queryRemoteAndroidMcpProviders(installed, { false }) { it }
        }

        assertEquals("provider_forbidden", failure.code)
        assertFalse(inspected)
    }

    @Test fun admissionLossDuringThirtySecondClassificationRejectsTheEntireResult() {
        val providers = (1..33).map(::provider)
        val allowed = AtomicBoolean(true)
        val queried = mutableListOf<String>()

        val failure = assertThrows(AndroidMcpException::class.java) {
            queryRemoteAndroidMcpProviders(providers, allowed::get) { provider ->
                queried.add(provider.id)
                if (provider == providers[31]) allowed.set(false)
                provider
            }
        }

        assertEquals("provider_forbidden", failure.code)
        assertEquals(providers.take(32).map { it.id }, queried)
    }

    @Test fun classificationFailureIsNotSilentlySkippedToFillTheBudget() {
        val denied = AndroidMcpException("provider_forbidden")
        val failure = assertThrows(AndroidMcpException::class.java) {
            queryRemoteAndroidMcpProviders(listOf(provider(1)), { true }) { throw denied }
        }
        assertSame(denied, failure)
    }

    @Test fun freshSnapshotDropsProviderRemovedDuringALaterProvidersAccessCheck() {
        val registry = Registry()
        val first = provider(1)
        val later = provider(2)
        val authorized = listOf(first, later).associate { it.id to registry.authorize(it) }
        val installed = authorized.mapValues { it.value.route.identity }.toMutableMap()

        val selected = queryRemoteAndroidMcpProviders(listOf(first, later), { true }) { provider ->
            if (provider == later) installed.remove(first.id)
            authorized.getValue(provider.id)
        }
        // Package removal has not changed the local opt-in/route registry.
        assertTrue(registry.state.isCurrent(authorized.getValue(first.id).route))
        val published = currentAndroidMcpAuthorizedProviders(
            selected, installed.toMap(), registry.state::isCurrent, { true },
        )

        assertEquals(listOf(authorized.getValue(later.id)), published)
    }

    @Test fun freshSnapshotRejectsReplacementIdentityWithoutIntroducingNewInstallations() {
        val registry = Registry()
        val replaced = registry.authorize(provider(1))
        val retained = registry.authorize(provider(2))
        val newlyInstalled = provider(3)
        val installed = mapOf(
            replaced.id to replaced.route.identity + ":replacement",
            retained.id to retained.route.identity,
            newlyInstalled.id to "not-checked",
        )
        assertTrue(registry.state.isCurrent(replaced.route))

        val published = currentAndroidMcpAuthorizedProviders(
            listOf(replaced, retained), installed, registry.state::isCurrent, { true },
        )

        assertEquals(listOf(retained), published)
        assertSame(retained.route, published.single().route)
    }

    @Test fun freshSnapshotCannotReadmitARouteRevokedAfterTheSnapshot() {
        val registry = Registry()
        val revoked = registry.authorize(provider(1))
        val retained = registry.authorize(provider(2))
        val installed = listOf(revoked, retained).associate { it.id to it.route.identity }
        assertTrue(registry.state.disable(revoked.id))
        val newGeneration = registry.authorize(provider(1))

        val published = currentAndroidMcpAuthorizedProviders(
            listOf(revoked, retained), installed, registry.state::isCurrent, { true },
        )

        assertEquals(listOf(retained), published)
        assertTrue(registry.state.isCurrent(newGeneration.route))
        assertFalse(registry.state.isCurrent(revoked.route))
    }

    @Test fun admissionLossDuringSnapshotRouteChecksRejectsPublication() {
        val registry = Registry()
        val authorized = registry.authorize(provider(1))
        val allowed = AtomicBoolean(true)

        val failure = assertThrows(AndroidMcpException::class.java) {
            currentAndroidMcpAuthorizedProviders(
                listOf(authorized), mapOf(authorized.id to authorized.route.identity),
                isCurrent = { route -> allowed.set(false); registry.state.isCurrent(route) },
                isAllowed = allowed::get,
            )
        }

        assertEquals("provider_forbidden", failure.code)
    }

    private fun provider(index: Int) = AndroidMcpProvider(
        id = "example.p$index/example.p$index.McpService",
        packageName = "example.p$index",
        label = "Provider $index",
        enabled = true,
        description = "Provider metadata $index",
    )

    private class Registry {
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

        fun authorize(provider: AndroidMcpProvider): AndroidMcpAuthorizedProvider {
            val identity = "installed:${provider.id}"
            check(state.completeEnable(state.beginEnable(provider.id, identity)))
            return AndroidMcpAuthorizedProvider(provider.id, provider.label,
                requireNotNull(state.capture(provider.id)), provider.description)
        }
    }

    private class BlockingAccess {
        private val entered = CountDownLatch(1)
        private val release = CountDownLatch(1)
        fun await() {
            entered.countDown()
            release.await()
        }
        fun entered(): Boolean = entered.count == 0L
        fun awaitEntry(): Boolean = entered.await(5, TimeUnit.SECONDS)
        fun release() = release.countDown()
    }

    private fun <T> withQuery(query: () -> T, check: (Future<T>) -> Unit) {
        val executor = Executors.newSingleThreadExecutor { task -> Thread(task).apply { isDaemon = true } }
        try {
            check(executor.submit(Callable(query)))
        } finally {
            executor.shutdownNow()
            assertTrue("Query worker must exit", executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}
