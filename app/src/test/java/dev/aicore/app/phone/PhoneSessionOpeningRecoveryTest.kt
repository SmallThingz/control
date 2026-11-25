package dev.aicore.app.phone

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSessionOpeningRecoveryTest {
    @Test fun restoredGrantSurvivesListenerDeathBeforeFirstSessionAck() {
        for (origin in listOf(BackgroundRecoveryOrigin.STICKY, BackgroundRecoveryOrigin.PACKAGE_REPLACED)) {
            val f = Fixture(origin)
            val first = requireNotNull(f.owned)
            f.open(first, loseListener = true)
            f.exchange()

            assertFalse(first.ownership.isActive)
            assertSame(f.grant, f.activeGrant)
            assertEquals(f.grant, BackgroundRunGrant.decode(f.persisted))
            assertEquals(0, f.acknowledgements)
            assertEquals(0, f.restores)

            f.exchange() // Release the old listener before the paced replacement.
            assertEquals(0, f.restores)
            f.advance(1_000L)
            assertEquals(1, f.restores)
            f.exchange()
            assertEquals(1, f.acknowledgements)
            assertEquals(listOf(first, f.owned), f.sessionPosts)
            assertEquals(2, f.listenerStarts)
            assertEquals(0, f.stops)
            assertSame(f.grant, f.activeGrant)
            assertEquals(f.grant, BackgroundRunGrant.decode(f.persisted))
            assertTrue(f.worker.isEmpty())
            assertTrue(f.owner.isEmpty())
        }
    }

    @Test fun explicitStopDuringListenerReleasePreventsRestoration() {
        for (releaseFinished in listOf(false, true)) {
            val f = Fixture()
            f.open(requireNotNull(f.owned), loseListener = true)
            f.exchange()
            if (releaseFinished) f.exchange()
            f.stop()
            if (!releaseFinished) f.exchange()
            f.advance(1_000L)

            assertEquals(1, f.stops)
            assertNull(BackgroundRunGrant.decode(f.persisted))
            assertNull(f.owned)
            assertEquals(0, f.restores)
            assertEquals(0, f.acknowledgements)
            assertEquals(1, f.sessionPosts.size)
        }
    }

    @Test fun stopBeforeOpeningFailureIsDeliveredCannotRecover() {
        val f = Fixture()
        f.open(requireNotNull(f.owned), loseListener = true)
        f.worker.removeFirst().invoke()
        f.stop()
        f.owner.removeFirst().invoke()
        assertEquals(0, f.restores)
        assertEquals(0, f.recoveryAttempts)
        assertNull(BackgroundRunGrant.decode(f.persisted))
        assertTrue(f.worker.isEmpty())
    }

    @Test fun replacedOwnerOrGrantRejectsLateReleaseCallback() {
        for (replaceOwner in listOf(false, true)) {
            val f = Fixture()
            f.open(requireNotNull(f.owned), loseListener = true)
            f.exchange()
            if (replaceOwner) f.owned = f.newSession() else f.activeGrant = f.grant.copy()
            val replacement = f.owned
            val grant = f.activeGrant
            f.exchange()
            f.advance(1_000L)
            assertEquals(0, f.restores)
            assertSame(replacement, f.owned)
            assertSame(grant, f.activeGrant)
            assertTrue(f.worker.isEmpty())
        }
    }

    @Test fun everyEarlyListenerDeathWaitsAndReadinessCannotBypassTheRetiredOwner() {
        val f = Fixture()
        f.failReplacements = true
        f.open(requireNotNull(f.owned), loseListener = true)
        repeat(3) { cycle ->
            f.exchange() // Opening fails; the old in-memory session is revoked.
            f.exchange() // Native cleanup completes, then schedules recovery.
            assertEquals(cycle + 1, f.sessionPosts.size)
            assertEquals(cycle, f.restores)
            f.restoreWhenReady() // Listener-ready or unlock event during the delay.
            assertTrue(f.worker.isEmpty())
            f.advance(999L)
            f.restoreWhenReady()
            assertEquals(cycle, f.restores)
            assertTrue(f.worker.isEmpty())
            f.advance(1L)
            assertEquals(cycle + 1, f.restores)
            assertEquals(1, f.worker.size)
            assertEquals(0, f.stops)
            assertEquals(f.grant, BackgroundRunGrant.decode(f.persisted))
        }
        f.stop()
        f.worker.removeFirst().invoke() // A queued replacement cannot open after Stop.
        assertEquals(3, f.sessionPosts.size)
        assertTrue(f.owner.isEmpty())
    }

    @Test fun listenerTimeoutAndUnknownLivenessDoNotAuthorizeRecovery() {
        for (checkThrows in listOf(false, true)) {
            var ownsBridge = false
            val timeout = SocketTimeoutException("synthetic session ACK timeout")
            val recovery = PhoneLocalBridgeRecovery({ ownsBridge }, {
                if (checkThrows) throw IllegalStateException("synthetic liveness failure")
                true
            }, { throw AssertionError("A timeout cannot authorize a new pairing") })
            val failure = assertThrows(IOException::class.java) {
                recovery.attempt<Unit> { ownsBridge = true; throw timeout }
            }
            assertSame(timeout, failure)
            assertFalse(recovery.recover(failure))
        }
    }

    @Test fun unownedListenerAndMissingServiceGrantCannotAuthorizeRecovery() {
        val io = IOException("synthetic failure")
        val unowned = PhoneLocalBridgeRecovery({ false }, {
            throw AssertionError("A remote or unopened bridge has no local liveness")
        }, { throw AssertionError("No local ownership") })
        assertSame(io, assertThrows(IOException::class.java) { unowned.attempt<Unit> { throw io } })
        assertFalse(unowned.recover(PhoneLocalBridgeLost(io)))

        val f = Fixture()
        f.activeGrant = null
        f.open(requireNotNull(f.owned), loseListener = true)
        f.exchange()
        assertEquals(1, f.recoveryAttempts)
        assertEquals(1, f.stops)
        assertEquals(0, f.restores)
        assertTrue(f.worker.isEmpty())
    }

    @Test fun successfulOpeningAndNonIoFailuresNeverInspectListenerLiveness() {
        val recovery = PhoneLocalBridgeRecovery({ true }, {
            throw AssertionError("Only transport I/O failures need liveness inspection")
        }, { throw AssertionError("No listener death") })
        assertEquals("ack", recovery.attempt { "ack" })
        val failure = IllegalStateException("synthetic invalid session ACK")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            recovery.attempt<Unit> { throw failure }
        })
        assertFalse(recovery.recover(failure))
    }

    private class Session(service: Any) {
        val ownership = PhoneSessionOwnership<Any>().apply { check(transferTo(service)) }
        var ownsBridge = false
    }

    /** Host lifecycle model: real grant/ownership/request/bridge helpers; fake native I/O and queues. */
    private class Fixture(origin: BackgroundRecoveryOrigin = BackgroundRecoveryOrigin.STICKY) {
        private val service = Any()
        val grant: BackgroundRunGrant
        var persisted: ByteArray
        var activeGrant: BackgroundRunGrant?
        var owned: Session? = newSession()
        private var current: Session? = owned
        val worker = ArrayDeque<() -> Unit>()
        val owner = ArrayDeque<() -> Unit>()
        private val delayed = ArrayDeque<Pair<Long, () -> Unit>>()
        private var now = 0L
        var failReplacements = false
        val sessionPosts = mutableListOf<Session>()
        var listenerStarts = 0
        var acknowledgements = 0
        var restores = 0
        var stops = 0
        var recoveryAttempts = 0
        private var nativeRunning = false
        private val bridge = LocalPhoneBridge({ _, _ ->
            listenerStarts++
            nativeRunning = true
            true
        }, { nativeRunning = false }, { nativeRunning })

        init {
            val saved = BackgroundRunGrant(UUID.randomUUID(), UUID.randomUUID(), TunnelProvider.CHATGPT,
                setOf("android"), null, 123, 2000L, 1000L, 8)
            val update = if (origin == BackgroundRecoveryOrigin.PACKAGE_REPLACED) 1001L else 1000L
            val exit = if (origin == BackgroundRecoveryOrigin.PACKAGE_REPLACED)
                BackgroundPreviousExit.PACKAGE_UPDATED else BackgroundPreviousExit.SYSTEM_INTERRUPTION
            check(saved.admitsRecovery(origin, saved.boot, update, false, exit) { error("Unexpected revocation") })
            grant = saved.copy(process = 456, recordedAt = 3000L, packageUpdatedAt = update)
            persisted = grant.encode()
            activeGrant = grant
            // Synthetic host-only bearer, never a device credential or UI Start substitute.
            check(bridge.keepAvailable(service, "synthetic-bearer") { true })
        }

        fun newSession() = Session(service)

        fun open(session: Session, loseListener: Boolean) {
            val requests = PhoneSessionRequests({ worker.addLast(it) }, { owner.addLast(it) },
                { session.ownership.isActive }, { owned === session }, { stop() })
            val recovery = PhoneLocalBridgeRecovery({ session.ownsBridge }, { nativeRunning }, {
                recoveryAttempts++
                recoverExpiredBackgroundPairing(session, { owned }, { activeGrant }, release = { ready ->
                    check(session.ownership.revoke())
                    current = null
                    worker.addLast {
                        bridge.close(session, disconnected = true)
                        owner.addLast {
                            schedulePhonePairingRecovery({ delay, task -> delayed.addLast(now + delay to task) }, ready)
                        }
                    }
                }, restore = {
                    owned = null
                    restoreWhenReady()
                })
            })
            requests.submit({
                recovery.attempt {
                    check(bridge.open(session, "synthetic-bearer", "synthetic-pairing") != null)
                    session.ownsBridge = true
                    sessionPosts += session
                    if (loseListener) {
                        nativeRunning = false
                        throw IOException("synthetic listener death before session ACK")
                    }
                    "ack"
                }
            }) { result ->
                result.fold({ assertEquals("ack", it); acknowledgements++ }, {
                    if (!recovery.recover(it)) stop()
                })
            }
        }

        fun exchange() {
            worker.removeFirst().invoke()
            owner.removeFirst().invoke()
        }

        fun restoreWhenReady() {
            // Same slot/current guard as BridgeAvailabilityService.restoreWhenUnlocked().
            if (activeGrant == null || current !== owned || owned != null) return
            restores++
            val replacement = newSession()
            owned = replacement
            current = replacement
            open(replacement, loseListener = failReplacements)
        }

        fun advance(millis: Long) {
            now += millis
            while (delayed.firstOrNull()?.first?.let { it <= now } == true) delayed.removeFirst().second()
        }

        fun stop() {
            stops++
            owned?.ownership?.revoke()
            owned = null
            current = null
            activeGrant = null
            persisted = BackgroundRunGrant.stopped()
        }
    }
}
