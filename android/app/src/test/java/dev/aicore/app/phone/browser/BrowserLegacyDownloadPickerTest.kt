package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class BrowserLegacyDownloadPickerTest {
    /** Synthetic OS transport with the same single-owner, retire-before-result
     * contract as PhoneActivity.launchBrowserFilePicker. Keep the raw callback
     * only in the test to exercise stale deliveries the host normally rejects. */
    private class FakeTransport<R> {
        class Token<R>(val callback: (R) -> Unit) { var closes = 0 }
        var current: Token<R>? = null
            private set
        fun launch(callback: (R) -> Unit): AutoCloseable? {
            if (current != null) return null
            val token = Token(callback)
            current = token
            return AutoCloseable {
                token.closes++
                if (current === token) current = null
            }
        }
        fun deliver(token: Token<R>, result: R) {
            check(current === token)
            current = null
            token.callback(result)
        }
    }

    @Test fun busyRejectsOnlySecondRequestWithoutReplacingFirstOrReplaying() {
        val picker = BrowserLegacyDownloadPicker<Any>()
        val host = FakeTransport<Boolean>()
        val first = Any()
        val second = Any()
        val busy = mutableListOf<Any>()
        val accepted = mutableListOf<Any>()
        val cancelled = mutableListOf<Any>()
        fun launch(request: Any) = picker.launch(request, busy::add, { fail("unexpected unavailable") },
            host::launch) { owner, ok -> if (ok) accepted.add(owner) else cancelled.add(owner) }
        assertTrue(launch(first))
        val original = host.current!!
        assertFalse(launch(second))
        assertSame(original, host.current)
        assertEquals(listOf(second), busy)
        host.deliver(original, true)
        original.callback(true)
        assertEquals(listOf(first), accepted)
        assertTrue(cancelled.isEmpty())
        // Rejected request is eligible only after a fresh explicit launch.
        assertTrue(launch(second))
        host.deliver(host.current!!, false)
        assertEquals(listOf(second), cancelled)
        assertEquals(listOf(first), accepted)
        assertEquals(0, original.closes) // host retired before delivery
    }

    @Test fun ownerRetirementAndCancellationConsumeLeaseWithoutLaterReplay() {
        val picker = BrowserLegacyDownloadPicker<Any>()
        val host = FakeTransport<Boolean>()
        val same = Any()
        val accepted = mutableListOf<Any>()
        val cancelled = mutableListOf<Any>()
        fun launch() = picker.launch(same, { fail("unexpected busy") }, { fail("unexpected unavailable") },
            host::launch) { owner, ok -> if (ok) accepted.add(owner) else cancelled.add(owner) }
        assertTrue(launch())
        val retired = host.current!!
        picker.clear()
        picker.clear()
        assertEquals(1, retired.closes)
        assertNull(host.current)
        assertTrue(launch()) // even the same value has a distinct launch identity
        val replacement = host.current!!
        retired.callback(true)
        assertSame(replacement, host.current)
        assertTrue(accepted.isEmpty())
        host.deliver(replacement, false)
        replacement.callback(true)
        assertEquals(listOf(same), cancelled)
        assertTrue(accepted.isEmpty())
    }

    @Test fun retiredManagerCannotConsumeReplacementDirectoryPickerResult() {
        val host = FakeTransport<String>()
        val oldManager = BrowserLegacyDownloadPicker<Any>()
        val newManager = BrowserLegacyDownloadPicker<Any>()
        val oldRequest = Any()
        val newRequest = Any()
        val accepted = mutableListOf<Pair<Any, String>>()
        fun launch(manager: BrowserLegacyDownloadPicker<Any>, request: Any) =
            manager.launch(request, { fail("unexpected busy") }, { fail("unexpected unavailable") },
                host::launch) { owner, location -> accepted.add(owner to location) }
        assertTrue(launch(oldManager, oldRequest))
        val old = host.current!!
        oldManager.clear()
        assertEquals(1, old.closes)
        assertTrue(launch(newManager, newRequest))
        val current = host.current!!
        old.callback("synthetic stale directory")
        assertTrue(accepted.isEmpty())
        assertSame(current, host.current)
        host.deliver(current, "synthetic chosen directory")
        old.callback("synthetic stale directory")
        current.callback("synthetic duplicate")
        assertEquals(listOf(newRequest to "synthetic chosen directory"), accepted)
    }

    @Test fun existingWebFilePickerIsNotPreemptedByLegacyDownload() {
        val host = FakeTransport<Boolean>()
        val upload = mutableListOf<Boolean>()
        host.launch(upload::add)
        val existing = host.current!!
        val picker = BrowserLegacyDownloadPicker<Any>()
        val request = Any()
        val unavailable = mutableListOf<Any>()
        val completed = mutableListOf<Any>()
        fun launch() = picker.launch(request, { fail("unexpected busy") }, unavailable::add,
            host::launch) { owner, _ -> completed.add(owner) }
        assertFalse(launch())
        assertEquals(listOf(request), unavailable)
        assertSame(existing, host.current)
        assertEquals(0, existing.closes)
        assertTrue(completed.isEmpty())
        host.deliver(existing, true)
        assertEquals(listOf(true), upload)
        assertTrue(launch())
        host.deliver(host.current!!, true)
        assertEquals(listOf(request), completed)
    }

    @Test fun synchronousResultAndReentrantLaunchCannotBindOldHandleToReplacement() {
        val picker = BrowserLegacyDownloadPicker<Any>()
        val host = FakeTransport<Boolean>()
        val first = Any()
        val second = Any()
        val completed = mutableListOf<Any>()
        var oldCloses = 0
        lateinit var duplicate: (Boolean) -> Unit
        assertTrue(picker.launch<Boolean>(first, { fail("unexpected busy") }, { fail("unexpected unavailable") },
            transport = { callback ->
                duplicate = callback
                callback(true)
                AutoCloseable { oldCloses++ }
            },
            onResult = { owner, _ ->
                completed.add(owner)
                assertTrue(picker.launch(second, { fail("unexpected busy") }, { fail("unexpected unavailable") },
                    host::launch) { next, _ -> completed.add(next) })
            }))
        val replacement = host.current!!
        assertEquals(1, oldCloses)
        duplicate(true)
        assertSame(replacement, host.current)
        assertEquals(listOf(first), completed)
        host.deliver(replacement, true)
        assertEquals(listOf(first, second), completed)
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
            val host = FakeTransport<Boolean>()
            assertTrue(picker.launch(browser.failure(), { fail("unexpected busy") }, { fail("unexpected unavailable") },
                host::launch) { owner, ok ->
                    // Same feedback path as actual cancelled or invalid destination.
                    deferred.offer(owner, if (ok) "invalid destination" else "cancelled") { it.currentPickerOwner() }
                })
            browser.visible = false
            host.deliver(host.current!!, accepted)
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
