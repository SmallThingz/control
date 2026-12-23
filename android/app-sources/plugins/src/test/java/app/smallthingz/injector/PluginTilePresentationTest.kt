package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class PluginTilePresentationTest {
    private val reserved = PluginTileReservation(PluginTileBinding("plugin", "lineage"), "token",
        TileReservationPhase.CONFIRMED)
    private val state = PluginRuntimeState("plugin", "current", false, null)
    private val waiting = state.copy(receipt = PluginReceipt("wait", "plugin", "enable", "waiting", "Pending"))

    private fun reason(
        reservation: PluginTileReservation? = reserved,
        installationId: String? = "current",
        snapshot: PluginRuntimeState? = state,
        approved: Boolean = true,
        unknown: Boolean = false,
    ) = pluginTileUnavailableReason(reservation, installationId, snapshot, approved, unknown)

    @Test fun removedBindingPrecedesOtherReasons() {
        assertEquals(PluginTileMessage.BINDING_REMOVED,
            reason(reservation = null, snapshot = waiting, approved = false, unknown = true))
        assertEquals(PluginTileMessage.BINDING_REMOVED,
            reason(reservation = reserved.copy(phase = TileReservationPhase.PENDING), installationId = null))
    }

    @Test fun pendingBindingRequiresReviewBeforeAdvisingAddAgain() {
        val pending = reserved.copy(phase = TileReservationPhase.PENDING)
        // requestAdd checks current-installation approval before it can reconcile a pending slot.
        // A durable reservation or old receipt cannot satisfy that prerequisite.
        for (snapshot in listOf(state, waiting, null, waiting.copy(installationId = "previous"))) {
            val nextStep = reason(reservation = pending, snapshot = snapshot, approved = false, unknown = true)
            assertEquals(PluginTileMessage.REVIEW_REQUIRED, nextStep)
            assertNotEquals("Add again cannot succeed before approval", PluginTileMessage.BINDING_PENDING, nextStep)
        }
    }

    @Test fun approvedPendingBindingCanAdviseAddAgainWithoutUsingReceiptState() {
        val pending = reserved.copy(phase = TileReservationPhase.PENDING)
        for (snapshot in listOf(state, waiting, null, waiting.copy(installationId = "previous"))) {
            assertEquals(PluginTileMessage.BINDING_PENDING,
                reason(reservation = pending, snapshot = snapshot, approved = true, unknown = true))
        }
    }

    @Test fun conflictingTileCanBeRemovedWithoutApprovalOrCurrentSnapshot() {
        val blocked = reserved.copy(phase = TileReservationPhase.BLOCKED)
        for (approved in listOf(false, true)) {
            assertEquals(PluginTileMessage.BINDING_BLOCKED,
                reason(reservation = blocked, snapshot = waiting, approved = approved, unknown = true))
            assertEquals(PluginTileMessage.BINDING_BLOCKED,
                reason(reservation = blocked, snapshot = null, approved = approved))
        }
    }

    @Test fun staleOrMissingSnapshotsNeverDescribeOldReceipts() {
        for (snapshot in listOf(null, waiting.copy(installationId = "previous"),
            waiting.copy(installationId = null), waiting.copy(id = "other"))) {
            assertEquals(PluginTileMessage.STATE_PENDING,
                reason(snapshot = snapshot, approved = false, unknown = true))
        }
    }

    @Test fun currentApprovalPrecedesUnknownOutcomeWhichPrecedesWaiting() {
        assertEquals(PluginTileMessage.REVIEW_REQUIRED,
            reason(snapshot = waiting, approved = false, unknown = true))
        assertEquals(PluginTileMessage.OUTCOME_UNKNOWN, reason(snapshot = waiting, unknown = true))
        assertEquals(PluginTileMessage.WAITING, reason(snapshot = waiting))
        // The admission projection, not an arbitrary receipt status, owns unknown blocking.
        val unknown = state.copy(receipt = PluginReceipt("unknown", "plugin", "enable", "unknown", "Old"))
        assertNull(reason(snapshot = unknown))
        assertEquals(PluginTileMessage.OUTCOME_UNKNOWN, reason(snapshot = unknown, unknown = true))
    }

    @Test fun availableAndBusyAppliedStatesHaveNoUnavailableReason() {
        for (enabled in listOf(false, true)) {
            assertNull(reason(snapshot = state.copy(enabled = enabled)))
            assertNull(reason(snapshot = state.copy(enabled = enabled,
                receipt = PluginReceipt("run", "plugin", "enable", "running", "Applying"))))
        }
    }

    private fun text(message: PluginTileMessage): String = when (message) {
        PluginTileMessage.ON -> "On"
        PluginTileMessage.OFF -> "Off"
        PluginTileMessage.APPLYING -> "Applying…"
        else -> "Review ${message.name}"
    }

    @Test fun unavailableCopyNeverFallsBackToBusyDurationOrAppliedState() {
        for (reason in PluginTileMessage.entries.filter {
            it !in listOf(PluginTileMessage.ON, PluginTileMessage.OFF, PluginTileMessage.APPLYING)
        } + listOf(null)) {
            val expected = text(reason ?: PluginTileMessage.STATE_PENDING)
            assertEquals(PluginTileText(expected, "Current name, $expected"),
                pluginTileText("Current name", PluginTileState.UNAVAILABLE, reason,
                    busy = true, durationLabel = "Old duration", text = ::text))
        }
    }

    @Test fun currentAvailableDescriptionsIncludeAppliedValueAndCurrentDuration() {
        for ((presentation, applied) in listOf(PluginTileState.ACTIVE to "On", PluginTileState.INACTIVE to "Off")) {
            // Recovery clears earlier reasons and duration; no retained presentation fallback.
            assertEquals(PluginTileText(null, "Current name, $applied"),
                pluginTileText("Current name", presentation, PluginTileMessage.WAITING,
                    busy = false, durationLabel = null, text = ::text))
            assertEquals(PluginTileText("15 minutes", "Current name, $applied, 15 minutes"),
                pluginTileText("Current name", presentation, null,
                    busy = false, durationLabel = "15 minutes", text = ::text))
        }
    }

    @Test fun busyDescriptionKeepsAppliedValueAndReplacesDuration() {
        for ((presentation, applied) in listOf(PluginTileState.ACTIVE to "On", PluginTileState.INACTIVE to "Off")) {
            assertEquals(PluginTileText("Applying…", "Current name, $applied, Applying…"),
                pluginTileText("Current name", presentation, null,
                    busy = true, durationLabel = "Old duration", text = ::text))
        }
    }
}
