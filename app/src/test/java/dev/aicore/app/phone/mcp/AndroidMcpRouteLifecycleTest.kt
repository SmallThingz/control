package dev.aicore.app.phone.mcp

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMcpRouteLifecycleTest {
    private val provider = "example.provider/example.provider.McpService"
    private val identity = "uid:installation:signer"
    private val saved = mutableMapOf<String, String>()
    private var writes = 0
    private var nextReference = 0
    private val state = AndroidMcpState(
        load = saved::get,
        save = { id, value ->
            writes++
            if (value == null) saved.remove(id) else saved[id] = value
            true
        },
        newReference = { "route-${++nextReference}" },
    )

    private fun enable(): AndroidMcpRoute {
        assertTrue(state.completeEnable(state.beginEnable(provider, identity)))
        return requireNotNull(state.capture(provider))
    }

    @Test fun lostGrantRetiresAnEarlierActiveResultWithoutClearingTheLocalOptIn() {
        val route = enable()
        val authorized = listOf(AndroidMcpAuthorizedProvider(provider, "Provider", route))
        val installed = listOf(AndroidMcpProvider(provider, "example.provider", "Provider", true))
        assertTrue(state.observeAccess(route) { true })
        assertEquals(route, state.capture(provider))

        // A later access check observes revocation before the earlier result is published.
        assertFalse(state.observeAccess(route) { false })

        assertTrue(currentAndroidMcpAuthorizedProviders(
            authorized, mapOf(provider to identity), state::isCurrent, { true },
        ).isEmpty())
        assertEquals(installed, inactiveAndroidMcpProviders(installed, authorized, state::isCurrent, { true }))
        assertTrue(state.isEnabled(provider, identity))
        assertEquals(1, writes)
        assertNull(state.lookup(provider, route.reference))
        val failure = assertThrows(AndroidMcpException::class.java) {
            state.dispatch(route) { error("Retired route dispatched") }
        }
        assertEquals("provider_disabled", failure.code)
        val recovered = requireNotNull(state.capture(provider))
        assertTrue(state.observeAccess(recovered) { true })
        assertNotEquals(route.reference, recovered.reference)
        assertNull(state.lookup(provider, route.reference))
    }

    @Test fun failedProviderWorkRetiresOnlyTheRouteAndPreservesTheExactFailure() {
        for (code in listOf("provider_denied", "provider_unavailable", "provider_changed", "provider_outcome_unknown")) {
            val route = enable()
            val original = AndroidMcpException(code)
            val failure = assertThrows(AndroidMcpException::class.java) {
                state.observeRoute(route) { throw original }
            }
            assertSame(original, failure)
            assertFalse(state.isCurrent(route))
            assertTrue(state.isEnabled(provider, identity))
        }
    }

    @Test fun lateFailureCannotRetireAReplacementRouteOrBlockRegistryWork() {
        val route = enable()
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val original = AndroidMcpException("provider_unavailable")
        try {
            val failed = worker.submit<AndroidMcpException> {
                assertThrows(AndroidMcpException::class.java) {
                    state.observeRoute(route) {
                        assertFalse(Thread.holdsLock(state))
                        entered.countDown()
                        assertTrue(finish.await(5, TimeUnit.SECONDS))
                        throw original
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFalse(state.observeAccess(route) { false })
            val current = requireNotNull(state.capture(provider))
            assertTrue(state.observeAccess(current) { true })
            finish.countDown()
            assertSame(original, failed.get(5, TimeUnit.SECONDS))
            assertTrue(state.isCurrent(current))
            assertNull(state.lookup(provider, route.reference))
            assertEquals(1, writes)
        } finally {
            finish.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun lostGrantDoesNotCancelAnExplicitConnectionRequestInTheSameGeneration() {
        enable()
        val selection = state.beginEnable(provider, identity)
        val route = requireNotNull(state.capture(provider))
        assertFalse(state.observeAccess(route) { false })

        assertTrue(state.isCurrent(selection))
        assertTrue(state.completeEnable(selection))
        val current = requireNotNull(state.capture(provider))
        assertNotEquals(route.reference, current.reference)
        assertFalse(state.observeAccess(route) { false })
        assertTrue(state.isCurrent(current))
    }

    @Test fun callerAdmissionLossDoesNotChangeProviderAuthorization() {
        val route = enable()
        val original = AndroidMcpException("provider_forbidden")
        val failure = assertThrows(AndroidMcpException::class.java) {
            state.observeAccess(route) { throw original }
        }
        assertSame(original, failure)
        assertTrue(state.isCurrent(route))
        assertTrue(state.isEnabled(provider, identity))
        assertEquals(1, writes)
    }
}
