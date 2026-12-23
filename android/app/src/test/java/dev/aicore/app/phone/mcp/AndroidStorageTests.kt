package dev.aicore.app.phone.mcp

import dev.aicore.app.phone.PhoneIntegrationFileAdmission
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMcpRevocationStateTest {
    private val provider = "example.provider/example.provider.McpService"
    private val identity = "uid:installed:signer"
    private val stored = mutableMapOf<String, String>()
    private var writesSucceed = true
    private var references = 0
    private val state = AndroidMcpState(stored::get, { id, value ->
        if (writesSucceed) {
            if (value == null) stored.remove(id) else stored[id] = value
        }
        writesSucceed
    }, { "reference-${++references}" })

    private fun enable(id: String = provider) {
        assertTrue(state.completeEnable(state.beginEnable(id, identity)))
    }

    @Test fun offRetiresRoutesBeforeAnyProviderOrStorageWork() {
        enable()
        val pendingEnable = state.beginEnable(provider, identity)
        val route = requireNotNull(state.capture(provider))
        val off = state.beginDisable(provider, identity)
        assertEquals(identity, stored[provider]) // The worker has not persisted yet.
        assertFalse(state.isEnabled(provider, identity))
        assertFalse(state.isCurrent(route))
        assertNull(state.capture(provider))
        assertThrows(AndroidMcpException::class.java) { state.dispatch(route) { fail("stale route") } }
        assertThrows(AndroidMcpException::class.java) { state.completeEnable(pendingEnable) }
        assertTrue(state.isCurrentDisable(off))
    }

    @Test fun enableWaitsForOffCompletionAndReceivesANewRoute() {
        enable()
        val before = requireNotNull(state.capture(provider))
        val off = state.beginDisable(provider, identity)
        assertEquals("provider_revoking", assertThrows(AndroidMcpException::class.java) {
            state.beginEnable(provider, identity)
        }.code)
        assertTrue(state.persistDisable(off))
        state.finishDisable(off)
        enable()
        val after = requireNotNull(state.capture(provider))
        assertNotEquals(before.reference, after.reference)
        assertFalse(state.isCurrent(before))
    }

    @Test fun staleOffCannotClearANewerOffOrDispatchItsProviderCall() {
        enable()
        val older = state.beginDisable(provider, identity)
        val current = state.beginDisable(provider, identity)
        assertThrows(AndroidMcpException::class.java) { state.persistDisable(older) }
        assertThrows(AndroidMcpException::class.java) { state.dispatchDisable(older) { fail("stale revoke") } }
        state.finishDisable(older)
        assertTrue(state.isCurrentDisable(current))
        assertThrows(AndroidMcpException::class.java) { state.beginEnable(provider, identity) }
        assertTrue(state.persistDisable(current))
        state.finishDisable(current)
        assertFalse(state.isEnabled(provider, identity))
    }

    @Test fun failedPersistenceCannotReopenRoutesWhenTheWorkerFinishes() {
        enable()
        val off = state.beginDisable(provider, identity)
        writesSucceed = false
        assertFalse(state.persistDisable(off))
        state.finishDisable(off)
        assertEquals(identity, stored[provider])
        assertFalse(state.isEnabled(provider, identity))
        assertNull(state.capture(provider))
    }

    @Test fun settingsRefreshCannotReopenAnOffStillInProgress() {
        enable()
        val off = state.beginDisable(provider, identity)
        state.settingsOptInsChanged(setOf(provider))
        assertFalse(state.isEnabled(provider, identity))
        assertTrue(state.isCurrentDisable(off))
        assertTrue(state.persistDisable(off))
        state.finishDisable(off)
        assertNull(stored[provider])
    }

    @Test fun anotherProviderKeepsItsCurrentGrantAndRoute() {
        val other = "other.provider/other.provider.Service"
        enable(); enable(other)
        val route = requireNotNull(state.capture(other))
        val off = state.beginDisable(provider, identity)
        assertTrue(state.persistDisable(off))
        state.finishDisable(off)
        assertTrue(state.isCurrent(route))
        assertTrue(state.isEnabled(other, identity))
    }

    @Test fun enableRecoveryCannotStealTheLiveOffRevisionCapture() {
        enable()
        val disk = mutableMapOf<String, String>()
        val records = AndroidMcpRevocations(disk::get) { changes ->
            changes.forEach { (key, value) -> if (value == null) disk.remove(key) else disk[key] = value }
            true
        }
        val off = state.beginDisable(provider, identity)
        val original = records.begin(provider, "caller-installation", identity)
        assertTrue(state.persistDisable(off))

        // A paired enable arrives after OFF is durable but before its queued worker runs.
        assertNotNull(records.pending(provider))
        assertEquals("provider_revoking", assertThrows(AndroidMcpException::class.java) {
            state.beginDisableRecovery(provider, identity)
        }.code)
        assertTrue(state.isCurrentDisable(off))
        assertTrue(original.claimInitialCapture())
        var providerGranted = true
        state.dispatchDisable(off) {
            val pinned = records.capture(provider, original.pending, 7)
            pinned.complete("caller-installation", identity, access = { providerGranted }, revoke = { cutoff ->
                assertEquals(7L, cutoff)
                providerGranted = false
                AndroidMcpProtocol.AccessState(7, 7, false)
            })
            records.finish(provider, pinned)
        }
        state.finishDisable(off)
        assertFalse(providerGranted)
        assertNull(records.pending(provider))
    }

    @Test fun settledOffCanBeRecoveredOnceWithoutReopeningLocalAccess() {
        enable()
        val off = state.beginDisable(provider, identity)
        assertTrue(state.persistDisable(off))
        state.finishDisable(off)
        val recovery = state.beginDisableRecovery(provider, identity)
        assertTrue(state.isCurrentDisable(recovery))
        assertFalse(state.isEnabled(provider, identity))
        assertEquals("provider_revoking", assertThrows(AndroidMcpException::class.java) {
            state.beginDisableRecovery(provider, identity)
        }.code)
        state.finishDisable(recovery)
    }

    @Test fun recoveryForAnotherProviderDoesNotRetireTheLiveOff() {
        val off = state.beginDisable(provider, identity)
        val other = "other.provider/other.provider.Service"
        val recovery = state.beginDisableRecovery(other, "other-installation")
        assertTrue(state.isCurrentDisable(off))
        assertTrue(state.isCurrentDisable(recovery))
        state.finishDisable(recovery)
        assertTrue(state.isCurrentDisable(off))
    }
}

class AndroidMcpSaveFileRouteTest {
    private val provider = "app.provider/app.provider.Service"
    private var references = 0
    private val optIns = mutableMapOf(provider to "original-install")
    private val state = AndroidMcpState(optIns::get, { id, identity ->
        if (identity == null) optIns.remove(id) else optIns[id] = identity
        true
    }, { "route-${++references}" })
    private var grant = AndroidMcpGrantVersion(1, 0)
    private val route = requireNotNull(state.authorizedRoute(requireNotNull(state.capture(provider)), grant))
    private var providerGranted = true
    private var fileGranted = true
    private var admitted = true

    private fun checkUri() {
        if (!fileGranted) throw AndroidMcpException("provider_denied")
    }

    private fun save(copy: (PhoneIntegrationFileAdmission) -> JSONObject) =
        saveAuthorizedAndroidMcpFile(state, route, { admitted }, {
            assertFalse(Thread.holdsLock(state))
            if (!providerGranted) throw AndroidMcpException("provider_denied")
            grant
        }, ::checkUri, copy)

    @Test fun oneDeniedUriDoesNotRevokeAccessToAnotherFileOrLeakARevokedReceipt() {
        fileGranted = false
        val failure = assertThrows(AndroidMcpException::class.java) { save { checkUri(); JSONObject() } }
        assertEquals("provider_denied", failure.code)
        assertSame(route, state.lookup(provider, route.reference))
        fileGranted = true
        val receipt = save { admission ->
            admission.checkAccess()
            admission.publish { assertTrue(Thread.holdsLock(state)) }
            JSONObject().put("path", "first-file")
        }
        assertTrue(receipt.reportAllowed())
        fileGranted = false
        assertFalse(receipt.reportAllowed())
        assertSame(route, state.lookup(provider, route.reference))
        fileGranted = true
        providerGranted = false
        assertFalse(receipt.reportAllowed())
        assertNull(state.lookup(provider, route.reference))
    }

    @Test fun reissuingAProviderGrantCannotReviveItsPreviousFileRoute() {
        val receipt = save { JSONObject() }
        grant = AndroidMcpGrantVersion(2, 1)
        assertFalse(receipt.reportAllowed())
        assertNull(state.lookup(provider, route.reference))
        val current = requireNotNull(state.authorizedRoute(requireNotNull(state.capture(provider)), grant))
        assertNotEquals(route.reference, current.reference)
        assertNull(state.authorizedRoute(route, grant))
        assertFalse(receipt.reportAllowed())
        assertSame(current, state.lookup(provider, current.reference))
    }

    @Test fun grantChangeDuringCopyAndLocalDisableBeforePublicationBlockTheLink() {
        val failure = assertThrows(AndroidMcpException::class.java) {
            save { admission ->
                grant = AndroidMcpGrantVersion(2, 1)
                admission.checkAccess()
                error("Replacement grant must not reach publication")
            }
        }
        assertEquals("provider_denied", failure.code)
        val current = requireNotNull(state.authorizedRoute(requireNotNull(state.capture(provider)), grant))
        val stopped = assertThrows(AndroidMcpException::class.java) {
            saveAuthorizedAndroidMcpFile(state, current, { true }, { grant }, ::checkUri) { admission ->
                state.disable(provider)
                admission.publish { error("Disabled route must not create a link") }
                JSONObject()
            }
        }
        assertEquals("provider_disabled", stopped.code)
    }

    @Test fun freshDiscoveryRotatesOnlyWhenTheProviderGrantHasChanged() {
        assertSame(route, state.authorizedRoute(route, grant))
        val next = AndroidMcpGrantVersion(2, 1)
        val current = requireNotNull(state.authorizedRoute(route, next))
        assertNotEquals(route.reference, current.reference)
        assertNull(state.authorizedRoute(route, grant))
        assertSame(current, state.authorizedRoute(current, next))
    }
}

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
