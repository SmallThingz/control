package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginTileFeedbackDeliveryTest {
    @Test fun deniedReceiptReachesTheRequestCallbackOnceEvenAfterListeningStops() {
        val queue = ArrayDeque<() -> Unit>()
        val events = PluginRuntimeEvents { queue.addLast(it) }
        val running = PluginReceipt("@tile/fixture", "caffeine", "enable", "running", "Submitted", 1)
        val failed = running.copy(status = "fail", message = "Allow Screen awake notifications first.", revision = 2)
        val initial = PluginRuntimeState("caffeine", "fixture-generation", false, running)
        val completed = initial.copy(receipt = failed)
        val received = mutableListOf<String>()
        val observer = events.observe("caffeine", listOf(initial)) { error("Observer closed before delivery") }
        events.request(running.key) { receipt ->
            tileFailureSummary(receipt, completed, "fixture-generation", null, "Fallback", "Denied", "Unknown")
                ?.let { received.add(it) }
        }
        events.emit(initial, request = null)
        events.emit(completed, request = failed)
        events.emit(completed, request = failed)
        observer.close()
        assertTrue(received.isEmpty())
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
        assertEquals(listOf("Allow Screen awake notifications first."), received)
        assertFalse(completed.enabled)
    }

    @Test fun notificationDenialSelectsOnlyTheLiveUnlockedTileDialog() {
        assertEquals(TileFailurePresentation.DIALOG, tileFailurePresentation(false, true))
        assertEquals(TileFailurePresentation.NONE, tileFailurePresentation(false, false))
        assertEquals(TileFailurePresentation.TOAST, tileFailurePresentation(true, true))
        assertEquals(TileFailurePresentation.TOAST, tileFailurePresentation(true, false))
    }
}
