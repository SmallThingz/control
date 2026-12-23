package app.smallthingz.injector

import android.content.Context
import android.view.View
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.injector.InjectPluginDetailToolbar

/** Plugin state and callbacks around shared toolbar geometry and presentation. */
internal class PluginDetailToolbar(
    private val context: Context, private val ui: InjectorAppearance, private val root: View,
    back: () -> Unit, private val menu: () -> Unit, onEnabled: (Boolean) -> Unit,
) : AutoCloseable {
    private val owned = mutableListOf<AutoCloseable>()
    private val toggle = PluginEnableControl(context, ui, "Plugin enabled", onChanged = { enabled ->
        root.withScreenTransitionInput { onEnabled(enabled) }
    }).also { owned += it }
    private val initialProgress = pluginActionSpinner(context, ui.scheme.ink)
    private var brandKey: Pair<String, Int>? = null
    val view = InjectPluginDetailToolbar(context, ui.theme,
        ui.semanticIconAction({ root }, "Back", MaterialRoundedIcon.ArrowBack, back), toggle, initialProgress)

    fun bind(label: String, manifest: PluginManifest?, detail: Boolean, installed: Boolean,
        checked: Boolean, canToggle: Boolean, progress: String?) {
        val name = manifest?.name ?: label
        val icon = manifest?.let(::pluginIcon) ?: R.drawable.ic_plugin_generic
        val key = name to icon
        if (brandKey != key) {
            view.setIdentity(ui.iconAction({ root }, "$name menu", icon) {
                root.withScreenTransitionInput(menu)
            })
            brandKey = key
        }
        view.bindPresentation(label, showIdentity = detail, showToggle = detail && installed,
            showStatus = !installed && progress != null, showEnd = detail && installed || progress != null,
            statusDescription = if (installed) null else progress)
        toggle.bind(checked, canToggle, progress)
    }
    override fun close() {
        owned.asReversed().forEach { it.close() }
    }
}
