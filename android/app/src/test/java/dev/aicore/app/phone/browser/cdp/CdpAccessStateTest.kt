package dev.aicore.app.phone.browser.cdp

import org.junit.Assert.*
import org.junit.Test

class CdpAccessStateTest {
    @Test fun currentProbeSettlesPendingOnGrantOrDenial() {
        val cache = CdpAccessState<Any>()
        assertFalse(cache.isChecking())
        val granted = cache.begin()
        assertTrue(cache.isChecking())
        assertNull(cache.snapshot().broker)
        assertTrue(cache.complete(granted, CdpAccessProof(Any())))
        assertFalse(cache.isChecking())
        val denied = cache.begin()
        assertTrue(cache.isChecking())
        assertNull(cache.snapshot().broker)
        assertTrue(cache.complete(denied, CdpAccessProof()))
        assertFalse(cache.isChecking())
        assertNull(cache.snapshot().broker)
    }

    @Test fun staleProbeCannotClearTheCurrentPendingReason() {
        val cache = CdpAccessState<Any>()
        val old = cache.begin()
        val current = cache.begin()
        assertFalse(cache.complete(old, CdpAccessProof(Any(), root = true)))
        assertTrue(cache.isChecking())
        assertEquals(CdpAccessProof<Any>(), cache.snapshot())
        assertTrue(cache.complete(current, CdpAccessProof()))
        assertFalse(cache.isChecking())
    }

    @Test fun failedProbeSettlesWithoutGrantingAccess() {
        val cache = CdpAccessState<Any>()
        cache.recheck { CdpAccessProof(Any(), root = true) }
        val failure = IllegalStateException("probe failed")
        try {
            cache.recheck { throw failure }
            fail("expected the probe failure")
        } catch (caught: IllegalStateException) {
            assertSame(failure, caught)
        }
        assertFalse(cache.isChecking())
        assertEquals(CdpAccessProof<Any>(), cache.snapshot())
    }

    @Test fun sameAliveBrokerRevokedWhileApplyWaitsIsRejected() {
        val binder = Any()
        var granted = true
        val cache = CdpAccessState<Any>()
        fun probe() = CdpAccessProof(broker = binder.takeIf { granted })
        assertSame(binder, cache.recheck { probe() }.broker)
        granted = false // Apply was queued while granted; checks happen when its worker executes.
        assertNull(cache.recheck { probe() }.broker)
        assertNull(cache.snapshot().broker)
    }

    @Test fun startingRefreshImmediatelyClearsBothCachedRoutes() {
        val cache = CdpAccessState<Any>()
        cache.recheck { CdpAccessProof(Any(), root = true) }
        val revision = cache.begin()
        assertNull(cache.snapshot().broker)
        assertFalse(cache.snapshot().root)
        assertTrue(cache.complete(revision, CdpAccessProof(root = false)))
    }

    @Test fun stalePositiveProbeCannotResurrectAccessAfterNewDenial() {
        val cache = CdpAccessState<Any>()
        val old = cache.begin()
        val fresh = cache.begin()
        assertTrue(cache.complete(fresh, CdpAccessProof()))
        assertFalse(cache.complete(old, CdpAccessProof(Any(), root = true)))
        assertEquals(CdpAccessProof<Any>(), cache.snapshot())
    }

    @Test fun revokedRootProofDoesNotSurviveApplyRecheck() {
        val cache = CdpAccessState<Any>()
        assertTrue(cache.recheck { CdpAccessProof(root = true) }.root)
        assertFalse(cache.recheck { CdpAccessProof(root = false) }.root)
        assertFalse(cache.snapshot().root)
    }
}
