package app.smallthingz.injector

import android.app.Application
import java.io.Closeable

internal fun PluginManifest.hasApplicationPage(): Boolean =
    id in setOf("internet-blocker", "sensor-blocker") &&
        ui?.inputs?.singleOrNull()?.type == PluginInputType.APPLICATIONS

internal data class ApplicationSelectionEdit(val value: String, val enable: Boolean)
internal fun applicationSelectionEdit(group: Set<String>, current: Set<String>, enabled: Boolean): ApplicationSelectionEdit {
    val next = ApplicationSelection.toggle(current, group)
    return ApplicationSelectionEdit(ApplicationSelection.encode(next),
        !enabled && next.isNotEmpty() && group.none(current::contains))
}

internal data class ApplicationTileState(val selected: Boolean, val pending: Boolean, val blocked: Boolean)

internal fun applicationTileState(group: Set<String>, desired: Set<String>, committed: Set<String>,
                                 enabled: Boolean, working: Boolean): ApplicationTileState {
    val selected = group.any(desired::contains)
    val blocked = enabled && group.any(committed::contains)
    return ApplicationTileState(selected, working && selected != blocked, blocked)
}

/** Owns accepted taps independently of an Activity. Only the two access plugins use this session. */
internal class ApplicationAccessSession private constructor(
    app: Application, val installationId: String, private val id: String,
) {
    val model = PluginDetailModel(app)
    private val listeners = linkedSetOf<() -> Unit>()
    var error: String? = null
        private set
    val state get() = model.state
    val selected: Set<String> get() = ApplicationSelection.entries(
        (model.inputDrafts["applications"] ?: state.inputs?.get("applications") ?: "").toString()).toSet()
    val committed: Set<String> get() =
        ApplicationSelection.entries(state.inputs?.get("applications")?.toString().orEmpty()).toSet()
    val working get() = model.hasPendingInputWork || state.busy || state.waiting
    val available get() = state.installed?.installationId == installationId && state.inputs != null &&
        !state.removed && !state.replacing && !state.corruptInputs && state.receipt?.status != "unknown"

    init {
        model.onChanged = { listeners.toList().forEach { it() } }
        model.open(id, null, null)
    }

    fun observe(listener: () -> Unit): Closeable {
        listeners += listener
        listener()
        return Closeable { listeners -= listener }
    }

    fun toggle(packages: Set<String>) {
        if (!available) return
        val edit = runCatching { applicationSelectionEdit(packages, selected, state.installed?.enabled == true) }
            .getOrElse {
                error = it.message ?: "Choose fewer applications."
                listeners.toList().forEach { it() }
                return
            }
        error = null
        // Capture the complete latest intent before submitting; older acknowledgements cannot erase it.
        model.inputDrafts["applications"] = edit.value
        model.saveInputs(mapOf("applications" to edit.value), enable = edit.enable)
        listeners.toList().forEach { it() }
    }

    fun close() {
        listeners.clear()
        model.releaseApplicationPageModel()
    }

    companion object {
        // Bounded by the two known IDs. No Activity, View, icon or catalog is retained here.
        private val sessions = linkedMapOf<String, ApplicationAccessSession>()
        fun get(app: Application, plugin: InstalledPlugin): ApplicationAccessSession {
            check(plugin.manifest.hasApplicationPage())
            return sessions[plugin.manifest.id]?.takeIf { it.installationId == plugin.installationId }
                ?: ApplicationAccessSession(app, plugin.installationId, plugin.manifest.id).also {
                    sessions.put(plugin.manifest.id, it)?.close()
                }
        }
    }
}
