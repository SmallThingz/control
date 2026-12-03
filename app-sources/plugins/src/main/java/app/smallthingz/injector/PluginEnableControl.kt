package app.smallthingz.injector

import android.content.Context
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.injector.InjectProgressSwitch
import smallthingz.ui.injector.injectActionSpinner

internal fun pluginActionSpinner(context: Context, color: Int) = injectActionSpinner(context, color)

/** Plugin cancellation policy and wording over the shared standalone progress switch. */
internal class PluginEnableControl(
    context: Context,
    ui: InjectorAppearance,
    name: String,
    onChanged: (Boolean) -> Unit,
    mark: NativeMaterialSwitchView = NativeMaterialSwitchView(context, ui.scheme),
) : InjectProgressSwitch(context, ui.scheme, name, onChanged,
    minimumTargetDp = ui.defaults.toolbars.action.minimumTargetDp, mark = mark) {
    private var cancellable = false
    override val accessibilityClickLabel: CharSequence? get() = "Turn off".takeIf { cancellable }

    fun bind(checked: Boolean, enabled: Boolean, progress: String?) {
        cancellable = enabled && progress != null
        bindProgress(checked, enabled, progress)
    }
}
