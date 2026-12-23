package app.smallthingz.injector

internal fun canRequestPluginTile(sdkInt: Int): Boolean = sdkInt >= 33

/**
 * Every installation has the ordinary Enable/Disable tile. Optional, validated manifest
 * metadata supplies its icon and existing duration cycle; it does not grant execution access.
 * Future tile behaviors belong in PluginTileSpec's parser and action resolver, with matching
 * runtime admission. Do not translate arbitrary manifest strings into runtime events here.
 */
internal fun PluginManifest.resolvedTileSpec(): PluginTileSpec =
    quickSettings ?: PluginTileSpec(resolvedTileIcon())

internal fun PluginManifest.tileLabel(): String {
    val label = name.filterNot(Char::isISOControl).trim().take(120)
    // Legacy manifests did not constrain their names; never cut a Unicode glyph in half.
    return label.dropLast(if (label.lastOrNull()?.isHighSurrogate() == true) 1 else 0).ifEmpty { id }
}

internal enum class PluginTileState { UNAVAILABLE, INACTIVE, ACTIVE }

/** Applied state, never the requested value of an in-flight or failed receipt. */
internal fun pluginTileState(
    reservation: PluginTileReservation?,
    installationId: String?,
    state: PluginRuntimeState?,
    approved: Boolean,
    blockedByUnknown: Boolean,
): PluginTileState = when {
    reservation == null || reservation.phase != TileReservationPhase.CONFIRMED || installationId == null || state == null ||
        state.id != reservation.binding.pluginId || state.installationId != installationId ||
        !approved || blockedByUnknown || state.waiting -> PluginTileState.UNAVAILABLE
    state.enabled -> PluginTileState.ACTIVE
    else -> PluginTileState.INACTIVE
}

/** The displayed installation and snapshot must still be current when SystemUI delivers a tap. */
internal data class PluginTileTarget(val request: PluginTileRequest, val state: PluginRuntimeState) {
    fun matches(reservation: PluginTileReservation?, installationId: String?, current: PluginRuntimeState): Boolean =
        request.confirmed(reservation, installationId) && state == current &&
            current.id == request.binding.pluginId && current.installationId == installationId
}
