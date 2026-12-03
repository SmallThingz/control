package app.smallthingz.injector

/** Keep one Refresh press attached to its installation while the editor flush settles. */
internal class PluginRefreshRequest {
    private val pending = PluginReplaceConfirmation<Unit>()

    fun request(state: PluginDetailState, active: Boolean = true, flush: () -> Unit) {
        if (!active || !state.canRefreshApplications(hasUnsettledInputs = false)) return
        val plugin = state.installed ?: return
        pending.request(plugin.installationId, Unit, state.inputRevision, flush)
    }

    fun dispatch(state: PluginDetailState, active: Boolean, saving: Boolean, ready: Boolean, run: () -> Unit) {
        val request = pending.resolve(state.installed?.installationId, Unit, state.inputRevision,
            active, ready, saving, state.error || state.inputError != null || state.refreshIssue != null ||
                state.receipt?.status in setOf("unknown", "cancelled"))
        if (request != null) run()
    }

    fun cancel() = pending.cancel()
}
