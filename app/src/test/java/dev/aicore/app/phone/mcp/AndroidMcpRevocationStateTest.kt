package dev.aicore.app.phone.mcp

import org.junit.Assert.*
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
            pinned.complete("caller-installation", identity, true, access = { providerGranted }, revoke = { cutoff ->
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
