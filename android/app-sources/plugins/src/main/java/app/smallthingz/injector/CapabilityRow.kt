package app.smallthingz.injector

import android.content.Context
import android.view.View
import smallthingz.ui.components.NativeDetailCardStyle
import smallthingz.ui.injector.InjectPermissionRow
import smallthingz.ui.injector.InjectPluginVisuals

private const val UNVERIFIED_CAPABILITY_STATUS = "Not verified"

internal val Capability.shortTitle: String get() = when (this) {
    Capability.ROOT -> "Root"
    Capability.SHIZUKU -> "Shizuku"
    Capability.DHIZUKU -> "Dhizuku"
    Capability.WRITE_SETTINGS -> "System settings"
    Capability.POST_NOTIFICATIONS -> "Notifications"
    Capability.BATTERY_OPTIMIZATION -> "Background activity"
    Capability.USAGE_STATS -> "Usage access"
    Capability.DEVICE_ADMIN -> "Device admin"
    Capability.OVERLAY -> "Display over apps"
}

internal data class CapabilityRowPresentation(val status: String, val showStatus: Boolean, val requestLabel: String)

/** Observation callbacks can change without changing the row's rendered state. */
internal class CapabilityRowBinding {
    private var state: CapabilityState? = null
    private var busy = false
    private var enabled = false
    private var onRequest: (() -> Unit)? = null
    val request: () -> Unit = { onRequest?.invoke() }

    fun bind(state: CapabilityState, busy: Boolean, enabled: Boolean, onRequest: () -> Unit,
        publish: () -> Unit) {
        this.onRequest = onRequest
        if (this.state == state && this.busy == busy && this.enabled == enabled) return
        publish()
        this.state = state
        this.busy = busy
        this.enabled = enabled
    }
}

internal fun capabilityRowPresentation(capability: Capability, state: CapabilityState, busy: Boolean): CapabilityRowPresentation {
    val uncheckedRoot = capability == Capability.ROOT && state == CapabilityState.UNKNOWN
    val status = when {
        busy -> "Waiting…"
        state == CapabilityState.GRANTED -> "Allowed"
        state == CapabilityState.UNAVAILABLE -> "Unavailable"
        state == CapabilityState.UNKNOWN -> UNVERIFIED_CAPABILITY_STATUS
        else -> "Not allowed"
    }
    val requestLabel = if (uncheckedRoot) "Check root access" else "Allow ${capability.shortTitle}"
    // An unchecked control cannot distinguish a pending/failed observation from denied access.
    return CapabilityRowPresentation(status, busy || state == CapabilityState.UNAVAILABLE || state == CapabilityState.UNKNOWN, requestLabel)
}

private val Capability.iconRes: Int get() = when (this) {
    Capability.ROOT -> R.drawable.ic_capability_root
    Capability.SHIZUKU -> R.drawable.ic_capability_shizuku
    Capability.DHIZUKU -> R.drawable.ic_capability_dhizuku
    Capability.WRITE_SETTINGS -> R.drawable.ic_capability_write_settings
    Capability.POST_NOTIFICATIONS -> R.drawable.ic_capability_notifications
    Capability.BATTERY_OPTIMIZATION -> R.drawable.ic_capability_battery
    Capability.USAGE_STATS -> R.drawable.ic_capability_usage_stats
    Capability.DEVICE_ADMIN -> R.drawable.ic_capability_device_admin
    Capability.OVERLAY -> R.drawable.ic_capability_overlay
}

internal class CapabilityRow(context: Context, private val ui: InjectorAppearance,
    private val capability: Capability,
    style: NativeDetailCardStyle = InjectPluginVisuals.permissionStyle,
    inputRoot: () -> View?,
) : InjectPermissionRow(context, ui.theme, capability.iconRes, style, inputRoot,
    reservedStatusText = UNVERIFIED_CAPABILITY_STATUS) {
    private val binding = CapabilityRowBinding()

    fun bind(state: CapabilityState, busy: Boolean, enabled: Boolean, onRequest: () -> Unit) {
        binding.bind(state, busy, enabled, onRequest) {
            val granted = state == CapabilityState.GRANTED
            val presentation = capabilityRowPresentation(capability, state, busy)
            bindStatus(capability.shortTitle, presentation.status, presentation.showStatus,
                granted, enabled, requestEnabled = enabled && !busy,
                requestLabel = presentation.requestLabel, onRequest = binding.request)
        }
    }
}
