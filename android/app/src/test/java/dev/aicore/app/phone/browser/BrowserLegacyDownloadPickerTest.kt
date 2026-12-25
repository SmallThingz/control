package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserLegacyDownloadPickerTest {
    @Test fun busyRejectsOnlySecondRequestWithoutReplacingFirstOrReplaying() {
        val lease = BrowserLegacyDownloadPicker<Any>()
        val first = Any()
        val second = Any()
        val busy = mutableListOf<Any>()
        val accepted = mutableListOf<Any>()
        val cancelled = mutableListOf<Any>()
        assertTrue(lease.offer(first, busy::add))
        assertFalse(lease.offer(second, busy::add))
        assertEquals(listOf(second), busy)
        lease.complete(true, true, cancelled::add, accepted::add)
        lease.complete(true, true, cancelled::add, accepted::add)
        assertEquals(listOf(first), accepted)
        assertTrue(cancelled.isEmpty())
        // The rejected request does not automatically run, but is eligible
        // for a fresh explicit request after the original picker is done.
        assertTrue(lease.offer(second, busy::add))
        lease.complete(false, true, cancelled::add, accepted::add)
        assertEquals(listOf(second), cancelled)
        assertEquals(listOf(first), accepted)
    }

    @Test fun ownerRetirementAndCancelledResultConsumeLeaseWithoutLaterReplay() {
        val lease = BrowserLegacyDownloadPicker<Any>()
        val first = Any()
        val next = Any()
        val busy = mutableListOf<Any>()
        val accepted = mutableListOf<Any>()
        val cancelled = mutableListOf<Any>()
        assertTrue(lease.offer(first, busy::add))
        lease.complete(false, false, cancelled::add, accepted::add)
        lease.complete(true, true, cancelled::add, accepted::add)
        assertTrue(cancelled.isEmpty())
        assertTrue(accepted.isEmpty())
        assertTrue(lease.offer(next, busy::add))
        lease.clear()
        lease.complete(true, true, cancelled::add, accepted::add)
        assertTrue(accepted.isEmpty())
        assertTrue(lease.offer(next, busy::add))
        lease.complete(false, true, cancelled::add, accepted::add)
        assertEquals(listOf(next), cancelled)
        assertTrue(accepted.isEmpty())
        assertTrue(busy.isEmpty())
    }
}
