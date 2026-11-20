package dev.aicore.app.phone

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
        assertTrue(ownership.canDispatch(true, true, false, true, false))
        assertFalse(ownership.canDispatch(true, true, false, true, true))
        assertFalse(ownership.canDispatch(false, true, false, true, false))
        assertFalse(ownership.canDispatch(true, false, false, true, false))
    }

    @Test fun noDispatchedActionCanOutliveRevocationOrFailedPromotion() {
        assertTrue(ownership.attach(activity))
        assertTrue(ownership.transferTo(service))
        assertFalse(ownership.canDispatch(true, true, false, false, false))
        assertTrue(ownership.canDispatch(true, true, true, false, true))
        assertTrue(ownership.revoke())
        assertNull(ownership.service)
        assertFalse(ownership.canDispatch(true, true, true, true, false))
        assertFalse(ownership.transferTo(service))
        assertFalse(ownership.attach(activity))
        assertFalse(ownership.revoke())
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
