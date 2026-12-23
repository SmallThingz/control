package app.smallthingz.injector

/** A screen selects one installation; a successor must be reviewed through a new selection. */
internal fun detailInstallationObservation(state: PluginDetailState, id: String, generation: String?): PluginDetailState {
    val selected = state.installed ?: return state
    if (state.removed || state.replacing || selected.manifest.id != id || selected.installationId == generation) return state
    return state.copy(installed = null, inputs = null, removed = true, loading = null, loadingEnabled = null,
        inputError = null, corruptInputs = false, replacement = null, replacementSource = null,
        replacing = false, restoreAvailable = false)
}
