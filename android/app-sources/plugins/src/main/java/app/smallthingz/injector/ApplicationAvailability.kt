package app.smallthingz.injector

/** Presentation only: the session and backend remain the authorities for accepted edits. */
internal data class ApplicationUnavailableReason(val message: String)

internal fun coreApplicationUnavailableReason(app: SelectableApplication, filter: String): ApplicationUnavailableReason? {
    if (app.uid % 100000 >= 10000) return null
    val access = if (filter == "sensors") "raw sensor access" else "internet access"
    val shared = if (app.sharedPackages.size > 1)
        " This UID is shared by ${app.sharedPackages.size} apps; a UID-based restriction would affect all of them." else ""
    return ApplicationUnavailableReason(
        "This app runs under a core Android UID (${app.uid}). This plugin's UID-based backend does not block " +
            "$access for core UIDs because doing so could affect essential Android services." + shared)
}

/** Mirrors every availability gate in ApplicationAccessSession, without gating unrelated pending work. */
internal fun applicationSessionUnavailableReason(state: PluginDetailState, installationId: String): ApplicationUnavailableReason? {
    val message = when {
        state.removed -> "This plugin installation is no longer available. Reopen the plugin to use its current installation."
        state.replacing -> "This plugin is being replaced. App selection will be available after replacement finishes."
        state.installed == null -> "The plugin installation has not been loaded. Reopen the plugin before changing app selection."
        state.installed.installationId != installationId ->
            "The plugin installation has changed. Reopen the plugin before changing app selection."
        state.corruptInputs -> "The saved plugin settings could not be read because they are invalid. Recover the settings before changing app selection."
        state.receipt?.status == "unknown" ->
            "The outcome of the previous plugin action is unconfirmed. Resolve that action in the plugin before changing app selection."
        state.inputs == null && !state.inputError.isNullOrBlank() ->
            "The plugin settings could not be read: ${state.inputError}"
        state.inputs == null -> "The plugin settings are not available yet. Wait for them to load or retry before changing app selection."
        else -> return null
    }
    return ApplicationUnavailableReason(message)
}
