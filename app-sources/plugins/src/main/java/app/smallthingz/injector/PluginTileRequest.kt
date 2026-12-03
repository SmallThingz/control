package app.smallthingz.injector

/** Slot identity outlives a verified replacement; a dispatched request does not. */
internal data class PluginTileRequest(
    val binding: PluginTileBinding,
    val token: String,
    val installationId: String,
) {
    fun owns(reservation: PluginTileReservation): Boolean =
        reservation.token == token && reservation.binding == binding

    fun confirmed(reservation: PluginTileReservation?, currentInstallationId: String?): Boolean =
        reservation != null && owns(reservation) && reservation.phase == TileReservationPhase.CONFIRMED &&
            currentInstallationId == installationId
}
