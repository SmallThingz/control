package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Test

class InjectorPanelDismissalApiTest {
    @Test fun acceptedActionCanReceiveDismissalAsAFunctionAndCloseBeforeContinuing() {
        val events = mutableListOf<String>()
        val dismissal = InjectorPanelDismissal({ events += "closed" }, { events += "hide" })
        fun acceptedAction(close: () -> Unit, run: () -> Unit) {
            close()
            run()
        }

        // Same Function0 boundary as bindPluginMenuAction; operator invoke alone cannot compile here.
        acceptedAction(dismissal) { events += "accepted" }
        assertEquals(listOf("closed", "accepted"), events)
    }

    @Test fun explicitUserCancelCallbackRequestsHideInsteadOfImmediateCleanup() {
        val events = mutableListOf<String>()
        val dismissal = InjectorPanelDismissal({ events += "closed" }, { events += "hide" })
        val cancel: () -> Unit = dismissal::cancel
        val terminal: () -> Unit = dismissal

        cancel()
        assertEquals(listOf("hide"), events)
        terminal()
        assertEquals(listOf("hide", "closed"), events)
    }
}
