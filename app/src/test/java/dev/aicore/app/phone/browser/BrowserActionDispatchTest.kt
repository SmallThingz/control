package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserActionDispatchTest {
    @Test fun stopBeforePageCallbackPreventsTheBrowserEffect() {
        var admitted = true
        lateinit var reply: (String?) -> Unit
        var effects = 0
        var rejected = 0
        dispatchAdmittedBrowserAction<String>(
            admitted = { admitted },
            read = { reply = it },
            valid = { it == "same document" },
            unavailable = { rejected++ },
        ) { effects++ }
        admitted = false
        reply("same document")
        admitted = true
        reply("same document")
        assertEquals(0, effects)
        assertEquals(1, rejected)
    }

    @Test fun anAdmittedStablePageDispatchesOnceWithoutAnotherApproval() {
        lateinit var reply: (String?) -> Unit
        var effects = 0
        var reads = 0
        dispatchAdmittedBrowserAction<String>(
            admitted = { true },
            read = { reads++; reply = it },
            valid = { it == "same document" },
            unavailable = { error("The existing session authorizes this action") },
        ) { effects++ }
        reply("same document")
        reply("same document")
        assertEquals(1, reads)
        assertEquals(1, effects)
    }

    @Test fun preflightCallbackAfterDeadlineCannotDispatchBeforeTimeoutHandler() {
        var now = 19L
        val admitted = browserActionAdmission(deadline = 20L, elapsedRealtime = { now }) { true }
        val observation = BrowserActionObservation(deadline = 20L) { now }
        lateinit var reply: (String?) -> Unit
        val receipts = mutableListOf<BrowserActionObservation.Result>()
        dispatchAdmittedBrowserAction<String>(
            admitted = admitted,
            read = { reply = it },
            valid = { it == "same document" },
            unavailable = { observation.finish("unavailable")?.let(receipts::add) },
        ) { error("An expired request must not dispatch") }
        now = 20L
        reply("same document")
        observation.finish("cancelled", timedOut = true)?.let(receipts::add)
        assertEquals(listOf(BrowserActionObservation.Result("cancelled", expired = true)), receipts)
    }

    @Test fun lateRendererCompletionAndTimeoutProduceOneUnknownInEitherOrder() {
        for (rendererReplyFirst in listOf(true, false)) {
            var now = 19L
            val observation = BrowserActionObservation(deadline = 20L) { now }
            val receipts = mutableListOf<BrowserActionObservation.Result>()
            observation.markInputDispatched()
            now = 20L
            val rendererReply = { observation.finish("completed")?.let(receipts::add) }
            val timeout = { observation.finish("cancelled", timedOut = true)?.let(receipts::add) }
            if (rendererReplyFirst) {
                rendererReply()
                timeout()
            } else {
                timeout()
                rendererReply()
            }
            assertEquals(listOf(BrowserActionObservation.Result("unknown", expired = true)), receipts)
        }
    }

    @Test fun rendererCompletionBeforeDeadlineIsPreserved() {
        val observation = BrowserActionObservation(deadline = 20L) { 19L }
        observation.markInputDispatched()
        assertEquals(BrowserActionObservation.Result("completed", expired = false), observation.finish("completed"))
    }

    @Test fun staleOrUnavailablePageCannotUseTheExistingSessionGrant() {
        for (page in listOf(null, "replacement document")) {
            var rejected = 0
            dispatchAdmittedBrowserAction<String>(
                admitted = { true },
                read = { it(page) },
                valid = { it == "same document" },
                unavailable = { rejected++ },
            ) { error("A stale page must not receive input") }
            assertEquals(1, rejected)
        }
    }

    @Test fun aRevokedSessionCannotEvenBeginThePageRead() {
        var rejected = 0
        dispatchAdmittedBrowserAction<String>(
            admitted = { false },
            read = { error("Stop must prevent a new read") },
            valid = { true },
            unavailable = { rejected++ },
        ) { error("Stop must prevent dispatch") }
        assertEquals(1, rejected)
    }
}
