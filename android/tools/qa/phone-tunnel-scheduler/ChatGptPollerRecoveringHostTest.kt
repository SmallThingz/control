package dev.aicore.app.phone

import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Schema boundaries for the connector's actual Android watchdog parser. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE)
class ChatGptPollerRecoveringHostTest {
    private val now = Instant.parse("2026-12-01T12:00:00Z")
    private fun recovering(body: JSONObject) = chatGptPollerRecovering(body, now)

    @Test fun currentPollAndScheduledRetryDemonstrateProgress() {
        assertTrue(recovering(snapshot("polling", age = 10)))
        assertTrue(recovering(snapshot("backoff", age = 10, retryIn = 10)))
        assertTrue(recovering(snapshot("idle", age = 1)))
        assertTrue(recovering(snapshot("backpressured", age = 1)))
    }

    @Test fun stallsAndTerminalStatesDoNotExtendTheWatchdog() {
        assertFalse(recovering(snapshot("polling", age = 61)))
        assertFalse(recovering(snapshot("backoff", age = 10, retryIn = -1)))
        assertFalse(recovering(snapshot("backoff", age = 10, retryIn = 51)))
        assertFalse(recovering(snapshot("idle", age = 3)))
        assertFalse(recovering(snapshot("backpressured", age = 3)))
        assertFalse(recovering(snapshot("stopped")))
        assertFalse(recovering(snapshot("starting")))
    }

    @Test fun staleSnapshotOrFutureObservationDoesNotDemonstrateLiveProgress() {
        val old = now.minusSeconds(6)
        assertFalse(recovering(snapshot("backoff", age = 1, retryIn = 10, at = old)))
        assertFalse(recovering(snapshot("polling", age = -1)))
        assertFalse(recovering(snapshot("idle", at = now.plusSeconds(6))))
    }

    @Test fun rejectsUnexpectedSchemaComponentAndMalformedDetails() {
        assertFalse(recovering(JSONObject()))
        assertFalse(recovering(snapshot("polling").put("schema_version", 2)))
        assertFalse(recovering(snapshot("polling").put("schema_version", 1.5)))
        assertFalse(recovering(snapshot("polling").put("component", "queue")))
        assertFalse(recovering(snapshot("polling").put("observed_at", "not-a-time")))
        assertFalse(recovering(snapshot("backoff").put("details", JSONObject())))
        for (deadline in listOf(0, 601, "60", "NaN")) {
            assertFalse(recovering(snapshot("polling")
                .put("details", JSONObject().put("deadline_seconds", deadline))))
        }
    }

    private fun snapshot(state: String, age: Long = 0, retryIn: Long = 10, at: Instant = now): JSONObject =
        JSONObject()
            .put("schema_version", 1).put("component", "control-plane")
            .put("status", "degraded").put("state", state).put("limited", false)
            .put("snapshot_at", at.toString()).put("observed_at", at.minusSeconds(age).toString())
            .put("details", JSONObject()
                .put("deadline_seconds", 60)
                .put("next_retry", at.plusSeconds(retryIn).toString()))
}
