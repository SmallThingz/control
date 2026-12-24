package app.smallthingz.injector

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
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

/** The isolated Apps process cannot own a session. Keep the visible list underneath
 * a foreground main-process window while its switch submits through the detail model. */
class PluginToggleActivity : ComponentActivity() {
    private val model by viewModels<PluginDetailModel>()
    private var submitted = false
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A restored command must never replay a user gesture.
        val id = intent.getStringExtra("pluginId")
        if (savedInstanceState != null || id.isNullOrBlank() || !intent.hasExtra("enabled") ||
            !PluginHost.canEnter(this)) return finish()
        model.onChanged = ::advance
        model.open(id, null, null)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        resumed = true
        advance()
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) advance()
    }

    private fun advance() {
        if (!resumed || isFinishing || !hasWindowFocus()) return
        if (!PluginHost.canEnter(this)) return finish()
        val state = model.state
        if (state.loading != null) return
        val app = state.installed ?: return finish()
        if (app.installationId != intent.getStringExtra("installation")) return finish()
        val enabled = intent.getBooleanExtra("enabled", false)
        if (submitted) {
            if (state.busy) return
            if (state.waiting || state.error) return review(app)
            if (state.receipt?.status == "success") setResult(RESULT_OK)
            return finish()
        }
        val checked = state.switchChecked()
        if (enabled == checked || !state.canToggle(checked)) return review(app)
        if (enabled && (state.corruptInputs || !app.manifest.ui?.inputs.isNullOrEmpty() && state.inputs == null)) {
            return review(app)
        }
        submitted = true
        model.setForegroundActivity(this)
        if (enabled) model.saveInputs(emptyMap(), enable = true) else model.execute("disable")
    }

    private fun review(app: InstalledPlugin) {
        startActivity(PluginDetailActivity.installedIntent(this, app))
        // The detail page owns the pending action or error message.
        setResult(RESULT_OK)
        finish()
    }

    companion object {
        fun intent(context: Context, app: InstalledPlugin, enabled: Boolean) =
            Intent(context, PluginToggleActivity::class.java)
                .putExtra("pluginId", app.manifest.id)
                .putExtra("installation", app.installationId)
                .putExtra("enabled", enabled)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
