package dev.aicore.app.phone.browser.cdp

import org.junit.Assert.*
import org.junit.Test

class CdpAccessStateTest {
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
