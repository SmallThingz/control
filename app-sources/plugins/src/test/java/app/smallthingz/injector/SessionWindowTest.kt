package app.smallthingz.injector

import android.view.View
import androidx.lifecycle.Lifecycle.State
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionWindowTest {
    private fun allows(state: State? = State.STARTED, closing: Boolean = false, attached: Boolean = true,
                       shown: Boolean = true, windowVisibility: Int = View.VISIBLE,
                       recovery: Boolean = false, focused: Boolean = false, multiWindow: Boolean = false) =
        sessionWindowAllowsStart(state, closing, attached, shown, windowVisibility, recovery, focused, multiWindow)

    @Test fun explicitStartAcceptsPausedAndResumedVisibleWindowsWithoutFocus() {
        assertTrue(allows(State.STARTED))
        assertTrue(allows(State.RESUMED))
    }

    @Test fun invisibleOrClosingWindowCannotStartEvenWithFocus() {
        assertFalse(allows(state = null, focused = true))
        assertFalse(allows(State.CREATED, focused = true))
        assertFalse(allows(State.DESTROYED, focused = true))
        assertFalse(allows(closing = true, focused = true))
        assertFalse(allows(attached = false, focused = true))
        assertFalse(allows(shown = false, focused = true))
        assertFalse(allows(windowVisibility = View.INVISIBLE, focused = true))
        assertFalse(allows(windowVisibility = View.GONE, focused = true))
    }

    @Test fun recoveryRequiresVisibleResumedActivityWithFocusOrMultiWindow() {
        assertFalse(allows(State.STARTED, recovery = true, focused = true))
        assertFalse(allows(State.RESUMED, recovery = true))
        assertTrue(allows(State.RESUMED, recovery = true, multiWindow = true))
        assertFalse(allows(State.STARTED, recovery = true, multiWindow = true))
        assertFalse(allows(State.RESUMED, shown = false, recovery = true, focused = true))
        assertTrue(allows(State.RESUMED, recovery = true, focused = true))
    }
}
