package app.smallthingz.injector

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

internal fun needsPluginSettingsRecovery(state: PluginDetailState): Boolean {
    val schema = state.installed?.manifest?.ui ?: return false
    return !state.removed && (schema.inputs.isNotEmpty() || schema.monitor == "cpu") &&
        (state.inputs == null || state.corruptInputs || state.inputError != null)
}

/** Recheck the exact installation when a retained row or confirmation is activated. */
internal fun pluginSettingsRecoveryRejection(state: PluginDetailState, generation: String, reset: Boolean): String? = when {
    state.removed || state.installed?.installationId != generation -> "Plugin changed. Close and review it again."
    state.busy || state.waiting || state.replacing -> "Wait for the current operation to finish."
    !needsPluginSettingsRecovery(state) -> "Settings are available. Close this confirmation."
    reset && state.receipt?.status == "unknown" -> "Check the unfinished action in Logs before resetting settings."
    reset && !state.corruptInputs -> "Retry reading the settings before resetting them."
    else -> null
}

/** Shared recovery remains available even when an older editor is retained. */
internal class PluginSettingsRecovery(
    context: Context,
    private val ui: InjectorAppearance,
    private val panels: InjectorPanels,
    private val current: () -> PluginDetailState,
    private val retry: () -> Unit,
    private val reset: () -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    private val message = ui.paragraph("", NativeTypographyRole.BODY_MEDIUM, ui.scheme.error).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val retryRow = ui.settingsRow()
    private val resetRow = ui.settingsRow()
    private val actions = ui.group().apply {
        addRow(retryRow, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addRow(resetRow, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = true })
    }
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(message, item(8))
        addView(actions, item())
    }

    fun bind(state: PluginDetailState, visible: Boolean, showMessage: Boolean) {
        view.visibility = if (visible && needsPluginSettingsRecovery(state) && !state.busy && !state.waiting &&
            !state.replacing) View.VISIBLE else View.GONE
        val generation = state.installed?.installationId ?: return
        message.setText(state.inputError?.lineSequence()?.firstOrNull()?.take(180) ?: "Could not read plugin settings.")
        message.visibility = if (showMessage) View.VISIBLE else View.GONE
        retryRow.bind("Retry settings", onClick = if (pluginSettingsRecoveryRejection(state, generation, false) == null) ({
            if (pluginSettingsRecoveryRejection(current(), generation, false) == null) retry()
        }) else null)
        resetRow.visibility = if (state.corruptInputs) View.VISIBLE else View.GONE
        resetRow.bind("Reset to defaults", onClick = if (pluginSettingsRecoveryRejection(state, generation, true) == null) ({
            confirmReset(generation)
        }) else null)
    }

    private fun confirmReset(generation: String) {
        if (pluginSettingsRecoveryRejection(current(), generation, true) != null) return
        panels.show("Reset saved settings and drafts?", showClose = false) { column, close, owned ->
            val rejection = ui.paragraph("", NativeTypographyRole.BODY_MEDIUM, ui.scheme.error).apply {
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            column.addView(rejection, item(12))
            column.addView(ui.dialogActions(owned, "Reset", close, MaterialRoundedIcon.RestartAlt) {
                val reason = pluginSettingsRecoveryRejection(current(), generation, true)
                if (reason == null) {
                    close()
                    reset()
                } else {
                    rejection.setText(reason)
                    rejection.visibility = View.VISIBLE
                }
            }, item())
        }
    }

    private fun item(bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        bottomMargin = (bottom * density).roundToInt()
    }
}
