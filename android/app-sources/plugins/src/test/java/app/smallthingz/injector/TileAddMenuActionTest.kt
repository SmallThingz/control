package app.smallthingz.injector

import android.app.StatusBarManager
import org.junit.Assert.*
import org.junit.Test

class TileAddMenuActionTest {
    @Test fun focusAloneCannotAddAndDismissalConsumesTheSelectionOnce() {
        val action = TileAddMenuAction()
        assertNull(action.takeFocused(true))
        val selected = TileAddMenuAction.Selection("caffeine", "generation")
        action.select(selected)
        assertNull(action.takeFocused(false))
        assertEquals(selected, action.takeFocused(true))
        assertNull(action.takeFocused(true))
    }

    @Test fun leavingBeforeFocusReturnsCancelsThePendingSelection() {
        val action = TileAddMenuAction()
        action.select(TileAddMenuAction.Selection("caffeine", "old"))
        action.cancel()
        assertNull(action.takeFocused(true))
    }

    @Test fun homeFocusDispatchUsesTheGenerationSelectedBeforeCardReplacement() {
        val selected = TileAddMenuAction.Selection("caffeine", "old-installation")
        val replacement = selected.copy(installationId = "new-installation")
        val action = TileAddMenuAction()
        action.select(selected)
        assertNull(action.takeFocused(false))
        val dispatched = requireNotNull(action.takeFocused(true))
        assertEquals(selected, dispatched)
        assertNotEquals(replacement, dispatched)
        assertNull(action.takeFocused(true))
    }

    @Test fun unavailableStatusBarFreesOnlyAnUnobservedNewReservation() {
        val code = StatusBarManager.TILE_ADD_REQUEST_ERROR_NO_STATUS_BAR_SERVICE
        val outcome = PluginQuickSettings.promptOutcome(code)
        val fresh = PluginTileReservation(PluginTileBinding("caffeine", "lineage"), "token")
        assertNull(fresh.afterPrompt(outcome, recovering = false))
        assertEquals(fresh, fresh.afterPrompt(outcome, recovering = true))
        val observed = fresh.copy(observed = true)
        assertEquals(observed, observed.afterPrompt(outcome, recovering = false))
        assertEquals("Quick Settings is currently unavailable.",
            tileAddFeedback(PluginQuickSettings.AddResult(code, false, false)))
    }

    @Test fun platformCancelOrDenialDoesNotClaimSuccess() {
        val code = StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED
        for (ready in listOf(false, true)) {
            assertEquals("Tile was not added.", tileAddFeedback(PluginQuickSettings.AddResult(code, ready, false)))
        }
    }

    @Test fun successRequiresAConfirmedBindingAndConflictsHaveOneActionableMessage() {
        fun message(code: Int, ready: Boolean, conflict: Boolean = false) =
            tileAddFeedback(PluginQuickSettings.AddResult(code, ready, conflict))
        assertEquals("Tile added.", message(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED, true))
        assertEquals("Tile already added.", message(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED, true))
        assertEquals("Remove the conflicting tile in Quick Settings first.",
            message(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED, false, true))
        assertEquals("Could not confirm this plugin’s tile.",
            message(StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED, false))
        assertEquals("Open injector to add this tile.",
            message(StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND, false))
        assertTrue(message(12345, false).contains("12345"))
    }
}
