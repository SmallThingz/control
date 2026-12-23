package dev.aicore.app.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BackgroundControllerAdmissionTest {
    private val id = "12345678-1234-1234-1234-123456789abc"
    private val other = "98765432-4321-4321-4321-987654321abc"
    private val request = BackgroundControllerAdmission(id)

    @Test fun admitsOnlyTheSelectedLocalController() {
        val profile = RememberedControllerProfile(id, "Phone", RememberedControllerKind.ON_DEVICE_MCP, null)
        assertTrue(request.accepts(profile))
        assertFalse(request.accepts(profile.copy(id = other)))
        assertFalse(request.accepts(profile.copy(kind = RememberedControllerKind.EXISTING_BRIDGE_PAIRING,
            origin = "https://bridge.example")))
    }

    @Test fun restartDisableAndProfileReplacementRevokeOldWork() {
        assertTrue(request.current(request, id))
        assertFalse(request.current(BackgroundControllerAdmission(id), id))
        assertFalse(request.current(null, id))
        assertFalse(request.current(request, null))
        assertFalse(request.current(request, other))
    }

    @Test fun expiryWaitsForListenerReleaseThenRestoresTheSameGrant() {
        val session = Any()
        val grant = grant()
        var released: (() -> Unit)? = null
        var restores = 0
        assertTrue(recoverExpiredBackgroundPairing(session, { session }, { grant },
            release = { released = it }, restore = { restores++ }))
        assertEquals(0, restores)
        requireNotNull(released).invoke()
        assertEquals(1, restores)
    }

    @Test fun stopOrReplacementWhileReleaseIsPendingPreventsRecovery() {
        val session = Any()
        val originalGrant = grant()
        for ((nextSession, nextGrant) in listOf(null to null, session to null, session to originalGrant.copy(), Any() to originalGrant)) {
            var ownedSession: Any? = session
            var activeGrant: BackgroundRunGrant? = originalGrant
            var released: (() -> Unit)? = null
            assertTrue(recoverExpiredBackgroundPairing(session, { ownedSession }, { activeGrant },
                release = { released = it }, restore = { throw AssertionError("stale pairing was restored") }))
            ownedSession = nextSession
            activeGrant = nextGrant
            requireNotNull(released).invoke()
        }
        assertFalse(recoverExpiredBackgroundPairing(session, { session }, { null },
            release = { throw AssertionError("no authorized background grant") }, restore = {}))
        assertFalse(recoverExpiredBackgroundPairing(session, { Any() }, { originalGrant },
            release = { throw AssertionError("another pairing owns the service") }, restore = {}))
    }

    @Test fun unavailableCredentialsRetryAndStartTheListenerExactlyOnce() {
        val recovery = CredentialRecovery(RememberedControllerRead.Unavailable, RememberedControllerRead.Ready("credential"))
        recovery.resume()
        recovery.resume()
        recovery.drainAttempt()
        assertEquals(1, recovery.reads)
        assertEquals(listOf(1_000L), recovery.delays)
        recovery.resume()
        recovery.runRetry()
        recovery.drainAttempt()
        recovery.resume()

        assertEquals(2, recovery.reads)
        assertEquals(listOf("credential"), recovery.listenerStarts)
        assertEquals(0, recovery.failures)
        assertTrue(recovery.idle())
    }

    @Test fun stopAndReplacementPreventDelayedAndQueuedReads() {
        for (next in listOf(null, BackgroundControllerAdmission(other), BackgroundControllerAdmission(id))) {
            for (workerAlreadyQueued in listOf(false, true)) {
                val recovery = CredentialRecovery(RememberedControllerRead.Unavailable, RememberedControllerRead.Ready("credential"))
                recovery.resume()
                recovery.drainAttempt()
                if (workerAlreadyQueued) recovery.runRetry()
                recovery.active = next
                if (workerAlreadyQueued) recovery.drainAttempt() else recovery.runRetry()

                assertEquals(1, recovery.reads)
                assertTrue(recovery.listenerStarts.isEmpty())
                assertEquals(0, recovery.failures)
                assertTrue(recovery.idle())
            }
        }
    }

    @Test fun stopAfterAReadRejectsTheReadyResultBeforeStartingTheListener() {
        val recovery = CredentialRecovery(RememberedControllerRead.Unavailable, RememberedControllerRead.Ready("credential"))
        recovery.resume()
        recovery.drainAttempt()
        recovery.runRetry()
        recovery.runWorker()
        recovery.active = null
        recovery.runResult()

        assertEquals(2, recovery.reads)
        assertTrue(recovery.listenerStarts.isEmpty())
        assertTrue(recovery.idle())
    }

    @Test fun aLongStoreOutageContinuesAtTheCappedRateAndRecovers() {
        val unavailable = List(9) { RememberedControllerRead.Unavailable }
        val recovery = CredentialRecovery(*(unavailable + RememberedControllerRead.Ready("credential")).toTypedArray())
        recovery.resume()
        repeat(unavailable.size) {
            recovery.drainAttempt()
            recovery.resume()
            recovery.runRetry()
        }
        recovery.drainAttempt()

        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L), recovery.delays)
        assertEquals(10, recovery.reads)
        assertEquals(0, recovery.failures)
        assertEquals(listOf("credential"), recovery.listenerStarts)
        assertTrue(recovery.idle())
    }

    @Test fun changedAndCancelledCredentialsDoNotScheduleRetries() {
        for (result in listOf(RememberedControllerRead.Changed, RememberedControllerRead.Cancelled)) {
            val recovery = CredentialRecovery(result)
            recovery.resume()
            recovery.drainAttempt()

            assertEquals(1, recovery.reads)
            assertEquals(if (result == RememberedControllerRead.Changed) 1 else 0, recovery.failures)
            assertTrue(recovery.listenerStarts.isEmpty())
            assertTrue(recovery.idle())
        }
    }

    private inner class CredentialRecovery(vararg results: RememberedControllerRead<String>) {
        private val responses = ArrayDeque(results.toList())
        private val worker = ArrayDeque<() -> Unit>()
        private val main = ArrayDeque<() -> Unit>()
        private val delayed = ArrayDeque<() -> Unit>()
        val delays = mutableListOf<Long>()
        val listenerStarts = mutableListOf<String>()
        var active: BackgroundControllerAdmission? = request
        var reads = 0
        var failures = 0
        private val recovery = BackgroundControllerCredentialRecovery(
            current = { request.current(active, id) },
            execute = { worker.addLast(it) },
            schedule = { delay, work ->
                if (delay == 0L) main.addLast(work) else {
                    delays += delay
                    delayed.addLast(work)
                }
            },
            load = {
                reads++
                responses.removeFirst()
            },
            ready = { listenerStarts += it },
            retrying = {},
            failed = { failures++ },
        )

        fun resume() = recovery.resume()
        fun runWorker() = worker.removeFirst()()
        fun runResult() = main.removeFirst()()
        fun runRetry() = delayed.removeFirst()()
        fun drainAttempt() {
            runWorker()
            runResult()
        }
        fun idle() = worker.isEmpty() && main.isEmpty() && delayed.isEmpty()
    }

    private fun grant() = BackgroundRunGrant(UUID.randomUUID(), UUID.fromString(id), TunnelProvider.CHATGPT,
        setOf("android"), null, 1, 1, 1, 0)

    @Test fun recoverableFailureReleasesAndAllowsTheNextCheck() {
        var released = false
        assertFalse(checkBackgroundListener({ throw IllegalStateException() }, { released = true }))
        assertTrue(released)
        assertTrue(checkBackgroundListener({ true }, { throw AssertionError("unexpected release") }))
    }

    @Test fun notificationFailureRollsBackNativeStartAndFreshAdmissionCanRetry() {
        var running = false
        var failNotification = true
        val notifications = mutableListOf<String?>()
        val bridge = LocalPhoneBridge({ _, _ ->
            check(!running)
            running = true
            true
        }, {
            check(running)
            running = false
        }, { running }, { bearer ->
            if (bearer != null && failNotification) throw IllegalStateException()
            notifications += bearer
        })
        val owner = Any()
        assertFalse(checkBackgroundListener(
            attempt = { bridge.keepAvailable(owner, "synthetic") { request.current(request, id) } },
            release = { bridge.suspendAvailability(owner) },
        ))
        assertFalse(running)
        assertEquals(listOf<String?>(null), notifications)
        failNotification = false
        val restarted = BackgroundControllerAdmission(id)
        assertFalse(bridge.keepAvailable(owner, "old") { request.current(restarted, id) })
        assertTrue(bridge.keepAvailable(owner, "synthetic") { restarted.current(restarted, id) })
        assertTrue(running)
        assertEquals(listOf<String?>(null, "synthetic"), notifications)
    }
}
