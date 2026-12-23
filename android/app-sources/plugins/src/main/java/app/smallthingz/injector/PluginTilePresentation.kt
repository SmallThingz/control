package app.smallthingz.injector

/** Presentation only: these reasons never grant a tile permission to dispatch. */
internal enum class PluginTileMessage {
    BINDING_REMOVED, BINDING_PENDING, BINDING_BLOCKED, STATE_PENDING,
    REVIEW_REQUIRED, OUTCOME_UNKNOWN, WAITING, APPLYING, ON, OFF,
}

internal fun pluginTileUnavailableReason(
    reservation: PluginTileReservation?,
    installationId: String?,
    state: PluginRuntimeState?,
    approved: Boolean,
    blockedByUnknown: Boolean,
): PluginTileMessage? = when {
    reservation == null || installationId == null -> PluginTileMessage.BINDING_REMOVED
    // Adding again requires approval for the current installation, independently of its receipt.
    reservation.phase == TileReservationPhase.PENDING ->
        if (approved) PluginTileMessage.BINDING_PENDING else PluginTileMessage.REVIEW_REQUIRED
    reservation.phase == TileReservationPhase.BLOCKED -> PluginTileMessage.BINDING_BLOCKED
    // Do not describe receipts or applied values from a previous installation/snapshot.
    state == null || state.id != reservation.binding.pluginId || state.installationId != installationId ->
        PluginTileMessage.STATE_PENDING
    !approved -> PluginTileMessage.REVIEW_REQUIRED
    blockedByUnknown -> PluginTileMessage.OUTCOME_UNKNOWN
    state.waiting -> PluginTileMessage.WAITING
    else -> null
}

internal data class PluginTileText(val subtitle: String?, val contentDescription: String)

internal fun pluginTileText(
    label: String,
    presentation: PluginTileState,
    reason: PluginTileMessage?,
    busy: Boolean,
    durationLabel: String?,
    text: (PluginTileMessage) -> String,
): PluginTileText {
    val unavailable = presentation == PluginTileState.UNAVAILABLE
    val subtitle = when {
        unavailable -> text(reason ?: PluginTileMessage.STATE_PENDING)
        busy -> text(PluginTileMessage.APPLYING)
        else -> durationLabel
    }
    val applied = when (presentation) {
        PluginTileState.ACTIVE -> text(PluginTileMessage.ON)
        PluginTileState.INACTIVE -> text(PluginTileMessage.OFF)
        PluginTileState.UNAVAILABLE -> null
    }
    return PluginTileText(subtitle, listOfNotNull(label, applied, subtitle).joinToString(", "))
}
