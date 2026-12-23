package app.smallthingz.injector

import android.view.View
import androidx.lifecycle.Lifecycle.State
import org.junit.Assert.*
import org.junit.Test

class RecoveryFocusTest {
    private var state = State.RESUMED
    private var attached = false
    private var shown = true
    private var focused = false
    private var multiWindow = true
    private var attempts = 0
    private val watch = RecoveryFocus({
        sessionWindowAllowsStart(state, false, attached, shown, View.VISIBLE, true, focused, multiWindow)
    }) { attempts++ }

    @Test fun resumedBeforeDrawInUnfocusedFreeformDispatchesExactlyOnce() {
        watch.sample()
        assertEquals(0, attempts)
        attached = true
        assertTrue(watch.onPreDraw())
        assertEquals(1, attempts)
        watch.finished()
        repeat(3) {
            focused = !focused
            watch.onWindowFocusChanged(focused)
            assertTrue(watch.onPreDraw())
        }
        assertEquals(1, attempts)
    }

    @Test fun hiddenWindowDropsQueuedDrawAndCanReenterWhenVisible() {
        attached = true
        watch.sample()
        shown = false
        watch.onPreDraw()
        shown = true
        watch.onPreDraw()
        shown = false
        watch.onPreDraw()
        watch.finished()
        assertEquals(1, attempts)
        shown = true
        watch.onPreDraw()
        assertEquals(2, attempts)
    }

    @Test fun pauseDropsPendingAndLateDraws() {
        attached = true
        watch.sample()
        shown = false
        watch.onPreDraw()
        shown = true
        watch.onPreDraw()
        watch.pause()
        watch.finished()
        watch.onPreDraw()
        assertEquals(1, attempts)
    }

    @Test fun fullscreenFocusRegainQueuesOneCheckBehindRunningOne() {
        attached = true
        multiWindow = false
        watch.onPreDraw()
        assertEquals(0, attempts)
        focused = true
        watch.onWindowFocusChanged(true)
        focused = false
        watch.onWindowFocusChanged(false)
        focused = true
        watch.onWindowFocusChanged(true)
        watch.onPreDraw()
        assertEquals(1, attempts)
        watch.finished()
        assertEquals(2, attempts)
    }
}
