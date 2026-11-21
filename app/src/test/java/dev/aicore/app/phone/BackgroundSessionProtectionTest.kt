package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundSessionProtectionTest {
    @Test fun wakeIsHeldOnlyForTheCurrentAcknowledgedSession() {
        val events = mutableListOf<String>()
        val protection = BackgroundSessionProtection<Any> {
            events += "acquired"
            AutoCloseable { events += "released" }
        }

        assertNull(protection.update(null))
        assertTrue(events.isEmpty())
        val session = Any()
        assertNull(protection.update(session, admitted = false))
        assertTrue(events.isEmpty())
        val lease = requireNotNull(protection.update(session))
        assertSame(lease, protection.update(session))
        assertTrue(lease.isActive())
        assertEquals(listOf("acquired"), events)

        protection.clear()
        protection.clear()
        assertFalse(lease.isActive())
        assertEquals(listOf("acquired", "released"), events)
    }

    @Test fun replacementInvalidatesOldLeaseBeforeAcquiringNewWake() {
        val events = mutableListOf<String>()
        val protection = BackgroundSessionProtection<Any> {
            events += "acquired"
            AutoCloseable { events += "released" }
        }

        val old = requireNotNull(protection.update(Any()))
        val next = requireNotNull(protection.update(Any()))
        assertFalse(old.isActive())
        assertTrue(next.isActive())
        assertEquals(listOf("acquired", "released", "acquired"), events)
    }

    @Test fun notificationLossRevokesEvenIfTheSamePairingIsStillConnected() {
        var held = false
        val protection = BackgroundSessionProtection<Any> {
            held = true
            AutoCloseable { held = false }
        }
        val session = Any()
        val lease = requireNotNull(protection.update(session))
        assertTrue(held)

        assertNull(protection.update(session, admitted = false))
        assertFalse(held)
        assertFalse(lease.isActive())
    }

    @Test fun unavailableWakeLockStillProvidesRevocableSessionScope() {
        var attempts = 0
        val protection = BackgroundSessionProtection<Any> { attempts++; null }
        val session = Any()
        val lease = requireNotNull(protection.update(session))
        assertSame(lease, protection.update(session))
        assertEquals(1, attempts)
        assertTrue(lease.isActive())
        assertNull(protection.update(null))
        assertFalse(lease.isActive())
    }
}
