package dev.aicore.app.phone.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import smallthingz.ui.reverb.ReverbDownloadAction
import smallthingz.ui.reverb.ReverbDownloadRow
import smallthingz.ui.reverb.ReverbDownloadState

class BrowserDownloadNotificationCancelTest {
    private val id = 100_002
    private val nonce = "synthetic-current-attempt"
    private fun action(revision: Long, target: Int = id, identity: String = nonce) =
        "$BROWSER_DOWNLOAD_CANCEL_ACTION:$target:$revision:$identity"
    private fun row(revision: Long, state: ReverbDownloadState = ReverbDownloadState.ACTIVE,
        pause: Boolean = true, target: Int = id) =
        ReverbDownloadRow(target.toString(), revision, "fixture", 4, 12, state,
            state.name, "4", pauseEligible = pause)
    private fun admit(shown: Long, current: ReverbDownloadRow?, received: String = action(shown),
        target: Int = id, owns: Boolean = true) =
        browserDownloadNotificationCancelRevision(received, target, shown, id, nonce, current, owns)

    @Test fun sameAttemptOldNotificationStillCancelsAfterDurablePauseCapabilityAdmission() {
        val store = BrowserDownloadSnapshotStore({}, { 0L }, { _, _ -> }, {})
        assertTrue(store.update(row(2, pause = false)))
        assertEquals(2L, admit(2, store.current(id.toString())))
        assertTrue(store.update(row(3)))
        // The previous immutable notification remains safe: only its host
        // cancellation target is re-admitted, never an old dashboard action.
        assertNull(store.admitAction(id.toString(), 2, ReverbDownloadAction.CANCEL))
        val revision = requireNotNull(admit(2, store.current(id.toString())))
        assertEquals(3L, revision)
        assertEquals(3L, admit(3, store.current(id.toString())))
        assertTrue(store.consumeAction(id.toString(), revision, ReverbDownloadAction.CANCEL, "Working") != null)
        assertNull(admit(2, store.current(id.toString())))
        assertNull(admit(3, store.current(id.toString())))
    }

    @Test fun staleDifferentAttemptUnknownFutureAndTerminalActionsRemainDenied() {
        val active = row(5)
        assertNull(admit(3, active, received = action(3, identity = "synthetic-retired-retry")))
        assertNull(admit(3, active, received = action(3, target = id + 1), target = id + 1))
        assertNull(admit(3, active, received = "unrelated"))
        assertNull(admit(3, active, received = action(4)))
        assertNull(admit(3, active, owns = false))
        assertNull(admit(3, row(5, target = id + 1)))
        assertNull(admit(6, active))
        assertNull(admit(-1, active))
        assertNull(admit(3, null))
        assertNull(admit(3, row(5, ReverbDownloadState.WORKING, pause = false)))
        assertNull(admit(3, row(5, ReverbDownloadState.PAUSED, pause = false)))
        assertNull(admit(3, row(5, ReverbDownloadState.COMPLETE, pause = false)))
        assertNull(admit(3, row(5, ReverbDownloadState.CANCELLED, pause = false)))
    }
}
