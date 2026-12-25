package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserNavigationMenuSnapshotTest {
    private val tab = Any()
    private val web = Any()
    private val position = BrowserNavigationHistoryPosition(1, 3, "same", "same", "same")

    private fun snapshot(
        owner: Any = tab, renderer: Any? = web, revision: Long = 4,
        back: BackDestination = BackDestination.HISTORY, forward: Boolean = true,
        history: BrowserNavigationHistoryPosition? = position,
    ) = BrowserNavigationMenuSnapshot(owner, renderer, revision, back, forward, history)

    @Test
    fun staleHistoryBackCannotFallThroughToClosingTabOrExiting() {
        val opened = snapshot()
        var historyCalls = 0
        var closes = 0
        for (changed in listOf(
            snapshot(back = BackDestination.CLOSE_TAB, forward = false, history = null),
            snapshot(back = BackDestination.EXIT, forward = false, history = null),
            snapshot(revision = 5),
            snapshot(history = position.copy(index = 2, size = 4)),
            snapshot(history = position.copy(previous = "changed")),
            snapshot(owner = Any()),
            snapshot(renderer = Any()),
        )) {
            assertFalse(opened.matches(changed))
            opened.dispatchBack(changed, { historyCalls++ }, { closes++ })
        }
        assertEquals(0, historyCalls)
        assertEquals(0, closes)
        opened.dispatchBack(snapshot(), { historyCalls++ }, { closes++ })
        assertEquals(1, historyCalls)
        assertEquals(0, closes)
    }

    @Test
    fun forwardAndCloseRequireExactCurrentAdmission() {
        val opened = snapshot()
        var forwarded = 0
        opened.dispatchForward(snapshot(forward = false)) { forwarded++ }
        opened.dispatchForward(snapshot(history = position.copy(next = "different"))) { forwarded++ }
        opened.dispatchForward(snapshot()) { forwarded++ }
        assertEquals(1, forwarded)
        val close = snapshot(back = BackDestination.CLOSE_TAB, forward = false, history = null)
        var closes = 0
        close.dispatchBack(snapshot(), { error("history") }, { closes++ })
        close.dispatchBack(close, { error("history") }, { closes++ })
        assertEquals(1, closes)
    }

    @Test
    fun unavailableNativePositionCannotAdmitHistoryAction() {
        val unreadable = snapshot(history = null)
        assertFalse(unreadable.backEnabled)
        assertFalse(unreadable.forwardEnabled)
        unreadable.dispatchBack(unreadable, { error("history") }, { error("close") })
        unreadable.dispatchForward(unreadable) { error("forward") }
        assertTrue(snapshot().backEnabled)
        assertTrue(snapshot().forwardEnabled)
    }
}
