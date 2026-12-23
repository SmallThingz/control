package dev.aicore.app.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneAppearanceRecreationTest {
    @Test
    fun restoresOnlyTheOriginalPairingWithItsSingleUseRecreationToken() {
        val owner = PhoneSessionOwnership<Any>()
        val first = Any()
        val second = Any()
        val unrelated = Any()
        assertTrue(owner.attach(first))
        assertNull(owner.beginAppearanceRecreation(unrelated, 300L))

        val handoff = requireNotNull(owner.beginAppearanceRecreation(first, 300L))
        assertFalse(owner.finishAppearanceRecreation(handoff, second, 10L))
        assertTrue(owner.detach(first))
        assertTrue(owner.isRecreatingAppearance(20L))
        assertFalse(owner.attach(unrelated))
        assertNotNull(owner.dispatchRejection(true, true, true, false, true))
        assertTrue(owner.finishAppearanceRecreation(handoff, second, 20L))

        assertSame(second, owner.presentation)
        assertFalse(owner.finishAppearanceRecreation(handoff, unrelated, 21L))
        assertNull(owner.dispatchRejection(true, true, true, false, true))
    }

    @Test
    fun stopAndTimeoutPreventReattachingAnAbandonedAppearanceRecreation() {
        fun started() = PhoneSessionOwnership<Any>().also { assertTrue(it.attach(Any())) }
        val stopped = started()
        val original = requireNotNull(stopped.presentation)
        val stoppedToken = requireNotNull(stopped.beginAppearanceRecreation(original, 300L))
        assertTrue(stopped.detach(original))
        assertTrue(stopped.revoke())
        assertFalse(stopped.finishAppearanceRecreation(stoppedToken, Any(), 20L))

        val expired = started()
        val departing = requireNotNull(expired.presentation)
        val expiredToken = requireNotNull(expired.beginAppearanceRecreation(departing, 300L))
        assertTrue(expired.detach(departing))
        assertFalse(expired.isRecreatingAppearance(300L))
        assertFalse(expired.finishAppearanceRecreation(expiredToken, Any(), 300L))
        assertTrue(expired.clearAppearanceRecreation(expiredToken))
    }
}
