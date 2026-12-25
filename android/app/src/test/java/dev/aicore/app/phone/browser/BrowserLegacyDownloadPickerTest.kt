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

    private class FeedbackTab(val web: Any = Any(), var document: String = "synthetic", var operation: Long = 1)
    private class FeedbackBrowser {
        val first = FeedbackTab()
        val second = FeedbackTab()
        var active = first
        var revision = 1L
        var visible = true
        var retired = false
        val messages = mutableListOf<String>()
        fun tabs() = if (retired) emptyList() else listOf(first, second)
        fun failure(): BrowserDownloadFailureDelivery<FeedbackBrowser, FeedbackTab> {
            val original = active
            val lease = BrowserFeedbackLease(original, original.web, original.document, original.operation, null, revision)
            return BrowserDownloadFailureDelivery(this, original, FeedbackBrowser::tabs,
                canDeliver = { b, _ -> lease.takeForDownload(b.active, b.active.web, b.active.document,
                    b.active.operation, null, b.visible) },
                pickerOwnerCurrent = { b, _ -> lease.matchesPickerOwner(b.active, b.active.web, b.active.document,
                    b.active.operation, null, b.revision) },
                showFailure = { b, _, message -> b.messages.add(message) })
        }
    }

    @Test fun pickerCancellationAndInvalidDestinationWaitForRealReturnFocusWithoutReplay() {
        val browser = FeedbackBrowser()
        var clock = 10L
        val deferred = BrowserDeferredPickerFeedback<BrowserDownloadFailureDelivery<FeedbackBrowser, FeedbackTab>> { clock }
        val picker = BrowserLegacyDownloadPicker<BrowserDownloadFailureDelivery<FeedbackBrowser, FeedbackTab>>()
        fun drain() = deferred.drain(browser.visible, { it.currentPickerOwner() }) { owner, message -> owner.report(message) }
        fun result(accepted: Boolean) {
            assertTrue(picker.offer(browser.failure()) { fail("unexpected busy") })
            browser.visible = false
            picker.complete(accepted, true,
                onCancelled = { deferred.offer(it, "cancelled") { owner -> owner.currentPickerOwner() } },
                // Same feedback path as actual invalid destination.
                onAccepted = { deferred.offer(it, "invalid destination") { owner -> owner.currentPickerOwner() } })
            drain() // onActivityResult: stopped/unfocused
            assertTrue(browser.messages.isEmpty() || browser.messages == listOf("cancelled"))
            clock += 10
            drain() // resume without window focus
            browser.visible = true
            drain() // actual focus (both conditions true)
            drain() // duplicate visibility notification cannot replay
        }
        result(false)
        assertEquals(listOf("cancelled"), browser.messages)
        result(true)
        assertEquals(listOf("cancelled", "invalid destination"), browser.messages)
    }

    @Test fun pickerFeedbackExpiryAndExactDocumentRevisionFenceRejectStaleDelivery() {
        val browser = FeedbackBrowser()
        var clock = 0L
        val pending = BrowserDeferredPickerFeedback<BrowserDownloadFailureDelivery<FeedbackBrowser, FeedbackTab>> { clock }
        fun offer(owner: BrowserDownloadFailureDelivery<FeedbackBrowser, FeedbackTab> = browser.failure()) =
            pending.offer(owner, "cancelled") { it.currentPickerOwner() }
        fun drain() = pending.drain(browser.visible, { it.currentPickerOwner() }) { owner, message -> owner.report(message) }
        browser.visible = false
        offer()
        browser.active = browser.second
        browser.revision++
        browser.active = browser.first
        browser.revision++
        browser.visible = true
        drain()
        assertTrue(browser.messages.isEmpty())
        browser.visible = false
        offer()
        clock = 5001L
        browser.visible = true
        drain()
        assertTrue(browser.messages.isEmpty())
        browser.visible = false
        val obsolete = browser.failure()
        browser.active.document = "changed"
        offer(obsolete)
        browser.visible = true
        drain()
        assertTrue(browser.messages.isEmpty())
        offer()
        browser.retired = true
        drain()
        assertTrue(browser.messages.isEmpty())
        browser.retired = false
        offer()
        pending.clear()
        drain()
        assertTrue(browser.messages.isEmpty())
    }
}
