package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSessionOwnershipTest {
    private val ownership = PhoneSessionOwnership<Any>()
    private val activity = Any()
    private val service = Any()

    @Test fun serviceKeepsShellAdmissionAfterActivityIsDestroyed() {
        assertTrue(ownership.attach(activity))
        assertTrue(ownership.transferTo(service))
        assertTrue(ownership.detach(activity))
        assertSame(service, ownership.service)
        assertNull(ownership.dispatchRejection(true, true, false, true, false))
        assertEquals("cancelled", ownership.dispatchRejection(true, true, false, true, true))
        assertEquals("cancelled", ownership.dispatchRejection(false, true, false, true, false))
        assertEquals("unavailable", ownership.dispatchRejection(true, false, false, true, false))
    }

    @Test fun noDispatchedActionCanOutliveRevocationOrFailedPromotion() {
        assertTrue(ownership.attach(activity))
        assertTrue(ownership.transferTo(service))
        assertEquals("cancelled", ownership.dispatchRejection(true, true, false, false, false))
        assertNull(ownership.dispatchRejection(true, true, true, false, true))
        assertTrue(ownership.revoke())
        assertNull(ownership.service)
        assertEquals("cancelled", ownership.dispatchRejection(true, true, true, true, false))
        assertFalse(ownership.transferTo(service))
        assertFalse(ownership.attach(activity))
        assertFalse(ownership.revoke())
    }

    @Test fun onlyPromotedBackgroundCommandsCanPassAShowingNonsecureKeyguard() {
        fun unlocked(userUnlocked: Boolean = true, deviceLocked: Boolean = false, keyguardShowing: Boolean = true,
            keyguardSecure: Boolean = false, backgroundCommand: Boolean = true) =
            phoneActionUnlocked(userUnlocked, deviceLocked, keyguardShowing, keyguardSecure, backgroundCommand)

        assertTrue(unlocked())
        assertFalse(unlocked(backgroundCommand = false))
        assertFalse(unlocked(userUnlocked = false))
        assertFalse(unlocked(deviceLocked = true, keyguardShowing = false))
        assertFalse(unlocked(keyguardSecure = true))
        assertTrue(unlocked(keyguardShowing = false, keyguardSecure = true, backgroundCommand = false))
    }

    @Test fun promotedNonvisibleCommandsCanRunBehindSecureKeyguardOnlyAfterFirstUnlock() {
        var firstUnlock = false
        val command = PhoneCommandAdmission({ true }, { firstUnlock }, { false }, { true })
        val visible = PhoneCommandAdmission({ true }, { firstUnlock }, { false }, null)

        assertFalse(command.isAllowed())
        firstUnlock = true
        assertTrue(command.isAllowed())
        assertFalse(visible.isAllowed())
    }

    @Test fun capturedBackgroundAdmissionIsRecheckedThroughoutDispatch() {
        for (revocationStage in 1..3) {
            var leaseValid = true
            val admission = PhoneCommandAdmission({ true }, { true }, { true }, { leaseValid })
            for (stage in 0..3) {
                // Offer, claim acknowledgement, worker launch and result use the same captured lease.
                if (stage == revocationStage) leaseValid = false
                assertEquals(stage < revocationStage, admission.isAllowed())
            }
        }
    }

    @Test fun lostNotificationPermissionRevokesAnOtherwiseValidBackgroundLease() {
        var notifications = true
        var sessionActive = true
        val admission = PhoneCommandAdmission({ sessionActive }, { true }, { false }, { notifications })
        assertTrue(admission.isAllowed())
        notifications = false
        assertFalse(admission.isAllowed())
        notifications = true
        sessionActive = false
        assertFalse(admission.isAllowed())
    }

    @Test fun staleCallbacksCannotDetachAReplacementActivityOrStealTheService() {
        val replacement = Any()
        assertTrue(ownership.attach(activity))
        assertTrue(ownership.transferTo(service))
        assertFalse(ownership.attach(replacement))
        assertTrue(ownership.detach(activity))
        assertTrue(ownership.attach(replacement))
        assertFalse(ownership.detach(activity))
        assertFalse(ownership.transferTo(Any()))
        assertSame(replacement, ownership.presentation)
        assertSame(service, ownership.service)
    }
}
