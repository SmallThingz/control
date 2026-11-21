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
