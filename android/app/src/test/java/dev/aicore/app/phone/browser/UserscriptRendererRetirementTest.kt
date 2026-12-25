package dev.aicore.app.phone.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserscriptRendererRetirementTest {
    @Test fun activeRendererCannotBeDestroyedBeforeRetirement() {
        val lease = UserscriptRendererRetirement()
        assertFalse(lease.retired)
        assertFalse(lease.claimDestroy())
        assertTrue(lease.retire())
        assertTrue(lease.retired)
        assertTrue(lease.claimDestroy())
        assertFalse(lease.retire())
        assertFalse(lease.claimDestroy())
    }

    @Test fun crashBeforeQueuedDetachDisposalHasOneDestructionAndNoSecondRouteClose() {
        val lease = UserscriptRendererRetirement()
        assertTrue(lease.retire()) // detach closes admission immediately
        assertFalse(lease.retire()) // later crash must not close a replacement route
        assertTrue(lease.claimDestroy()) // crash owns physical disposal
        assertFalse(lease.claimDestroy()) // queued detach must not destroy again
    }

    @Test fun sharedRendererLossDoesNotInvalidateDifferentReplacementLease() {
        val old = UserscriptRendererRetirement()
        val replacement = UserscriptRendererRetirement()
        assertTrue(old.retire())
        assertTrue(old.claimDestroy())
        assertFalse(old.retire())
        assertFalse(old.claimDestroy())
        assertFalse(replacement.retired)
        assertFalse(replacement.claimDestroy())
    }
}
