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
        lateinit var reply: (String?) -> Unit
        var rejected = 0
        dispatchAdmittedBrowserAction<String>(
            admitted = admitted,
            read = { reply = it },
            valid = { it == "same document" },
            unavailable = { rejected++ },
        ) { error("An expired request must not dispatch") }
        now = 20L
        reply("same document")
        assertEquals(1, rejected)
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
