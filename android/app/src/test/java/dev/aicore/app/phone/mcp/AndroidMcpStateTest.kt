package dev.aicore.app.phone.mcp

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMcpStateTest {
    private val provider = "example.provider/example.provider.McpService"
    private val identity = "uid:installed:signer"
    private val enabled = mutableMapOf<String, String>()
    private var writeSucceeds = true
    private var nextReference = 0
    private val state = AndroidMcpState(
        load = enabled::get,
        save = { id, value ->
            if (writeSucceeds) {
                if (value == null) enabled.remove(id) else enabled[id] = value
            }
            writeSucceeds
        },
        newReference = { "ref-${++nextReference}" },
    )

    @Test fun providerRequiresADedicatedUidThatResolvesToItsPackage() {
        val packageName = "example.provider"
        assertTrue(hasDedicatedProviderUid(packageName, null, arrayOf(packageName)))
        assertFalse(hasDedicatedProviderUid(packageName, "example.shared", arrayOf(packageName)))
        assertFalse(hasDedicatedProviderUid(packageName, null, arrayOf(packageName, "example.other")))
        assertFalse(hasDedicatedProviderUid(packageName, null, arrayOf("example.other")))
        assertFalse(hasDedicatedProviderUid(packageName, null, null))
    }

    @Test fun discoveryDoesNotEnableProvider() {
        assertFalse(state.isEnabled(provider, identity))
        assertNull(state.capture(provider))
        assertNull(state.lookup(provider, "guessed"))
    }

    @Test fun completionAppliesOnlyToTheSelectedInstallation() {
        val selection = state.beginEnable(provider, identity)
        assertTrue(state.completeEnable(selection))
        assertTrue(state.isEnabled(provider, identity))
        assertFalse(state.isEnabled(provider, "uid:installed:different-signer"))
        assertFalse(state.isEnabled(provider, "uid:reinstalled:signer"))
        val failure = assertThrows(AndroidMcpException::class.java) { state.completeEnable(selection) }
        assertEquals("provider_disabled", failure.code)
    }

    @Test fun disableInvalidatesQueuedWorkAndOldRouteAfterReenable() {
        assertTrue(state.completeEnable(state.beginEnable(provider, identity)))
        val oldRoute = requireNotNull(state.capture(provider))
        assertEquals(oldRoute, state.capture(provider))
        assertEquals(oldRoute, state.lookup(provider, oldRoute.reference))

        assertTrue(state.disable(provider))
        assertNull(state.lookup(provider, oldRoute.reference))
        assertTrue(state.completeEnable(state.beginEnable(provider, identity)))
        val current = requireNotNull(state.capture(provider))
        assertNotEquals(oldRoute.reference, current.reference)
        assertNull(state.lookup(provider, oldRoute.reference))
        assertNotNull(state.lookup(provider, current.reference))
        val failure = assertThrows(AndroidMcpException::class.java) { state.dispatch(oldRoute) { error("stale dispatch") } }
        assertEquals("provider_disabled", failure.code)
        assertEquals("admitted", state.dispatch(current) { "admitted" })
    }

    @Test fun approvedDisableRejectsMissingStaleOrMismatchedRoutesBeforeClaimingApproval() {
        enabled[provider] = identity
        fun rejected(reference: String, expectedIdentity: String, code: String) {
            val failure = assertThrows(AndroidMcpException::class.java) {
                state.beginApprovedDisable(provider, expectedIdentity, reference) { error("claimed stale approval") }
            }
            assertEquals(code, failure.code)
        }
        rejected("guessed", identity, "provider_disabled")
        assertEquals(0, nextReference)
        val old = requireNotNull(state.capture(provider))
        state.observeAccess(old) { false }
        val current = requireNotNull(state.capture(provider))
        rejected(old.reference, identity, "provider_disabled")
        rejected(current.reference, "replacement", "provider_changed")
        assertTrue(state.isCurrent(current))
    }

    @Test fun approvedDisableClaimsOnceAndRetiredCleanupPreservesNewerOff() {
        enabled[provider] = identity
        val route = requireNotNull(state.capture(provider))
        val denied = assertThrows(AndroidMcpException::class.java) {
            state.beginApprovedDisable(provider, identity, route.reference) { false }
        }
        assertEquals("provider_forbidden", denied.code)
        assertTrue(state.isCurrent(route))
        var claims = 0
        fun claim() = state.beginApprovedDisable(provider, identity, route.reference) { claims++; true }
        val first = claim()
        assertNull(state.capture(provider))
        assertTrue(state.persistDisable(first))
        assertThrows(AndroidMcpException::class.java) { claim() }
        val newer = state.beginDisable(provider, identity)
        state.finishDisable(first)
        assertTrue(state.isCurrentDisable(newer))
        state.finishDisable(newer)
        assertThrows(AndroidMcpException::class.java) { claim() }
        assertEquals(1, claims)
        assertNull(enabled[provider])
    }

    @Test fun disableInvalidatesConsentInProgress() {
        val pending = state.beginEnable(provider, identity)
        assertTrue(state.disable(provider))
        val failure = assertThrows(AndroidMcpException::class.java) { state.completeEnable(pending) }
        assertEquals("provider_disabled", failure.code)
        assertFalse(state.isEnabled(provider, identity))
    }

    @Test fun abandonedOwnerCannotCommitAQueuedCompletion() {
        val pending = state.beginEnable(provider, identity)
        val active = AtomicBoolean(true)
        val workerWaiting = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val result = synchronized(state) {
                worker.submit<String?> {
                    workerWaiting.countDown()
                    try {
                        state.completeEnable(pending) {
                            assertTrue(Thread.holdsLock(state))
                            active.get()
                        }
                        null
                    } catch (failure: AndroidMcpException) {
                        failure.code
                    }
                }.also {
                    assertTrue(workerWaiting.await(5, TimeUnit.SECONDS))
                    active.set(false)
                }
            }
            assertEquals("provider_disabled", result.get(5, TimeUnit.SECONDS))
            assertFalse(state.isEnabled(provider, identity))
            assertThrows(AndroidMcpException::class.java) { state.completeEnable(pending) }
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun cancelWithAnOlderOrCompletedTicketLeavesCurrentOptInIntact() {
        val older = state.beginEnable(provider, identity)
        val current = state.beginEnable(provider, identity)
        state.cancelEnable(older)
        assertTrue(state.completeEnable(current))
        val route = requireNotNull(state.capture(provider))
        state.cancelEnable(current)
        assertTrue(state.isCurrent(route))
    }

    @Test fun failedDisableClosesAdmissionInMemory() {
        assertTrue(state.completeEnable(state.beginEnable(provider, identity)))
        val oldRoute = requireNotNull(state.capture(provider))
        writeSucceeds = false

        assertFalse(state.disable(provider))
        assertFalse(state.isEnabled(provider, identity))
        assertFalse(state.isCurrent(oldRoute))
        assertNull(state.capture(provider))
    }
}
