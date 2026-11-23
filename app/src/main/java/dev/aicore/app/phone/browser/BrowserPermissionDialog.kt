package dev.aicore.app.phone.browser

import android.app.Activity
import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import androidx.annotation.StringRes
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.components.NativePermissionDialog

@StringRes
internal fun browserPermissionPromptTitle(permissions: Set<BrowserSitePermission>): Int = when {
    permissions == setOf(BrowserSitePermission.CAMERA, BrowserSitePermission.MICROPHONE) ->
        R.string.browser_site_use_camera_and_microphone
    else -> when (permissions.singleOrNull()) {
        BrowserSitePermission.CAMERA -> R.string.browser_site_use_camera
        BrowserSitePermission.MICROPHONE -> R.string.browser_site_use_microphone
        BrowserSitePermission.LOCATION -> R.string.browser_site_use_location
        BrowserSitePermission.PROTECTED_MEDIA -> R.string.browser_site_play_protected_media
        BrowserSitePermission.MIDI_SYSEX -> R.string.browser_site_control_midi_devices
        null -> R.string.browser_site_permission_prompt
    }
}

internal fun browserPermissionDialog(
    activity: Activity,
    style: PhoneStyle,
    origin: String,
    permissions: Set<BrowserSitePermission>,
    onCancel: () -> Unit,
    block: () -> Unit,
    allow: () -> Unit,
): NativePermissionDialog = NativePermissionDialog(
    activity = activity,
    colors = style.colors,
    icon = activity.getDrawable(R.drawable.rc_material_lock)?.mutate()?.apply { setTint(style.colors.muted) },
    appName = BidiFormatter.getInstance().unicodeWrap(origin, TextDirectionHeuristics.LTR),
    summary = activity.getString(browserPermissionPromptTitle(permissions)),
    denyLabel = activity.getString(R.string.browser_block),
    allowLabel = activity.getString(R.string.browser_allow),
    onDeny = block,
    onAllow = allow,
    onCancel = onCancel,
    appearance = style.appearance,
    showDragHandle = true,
    recipe = style.appearance.modals.permissionDialog.copy(
        contentInsetDp = 16,
        iconSizeDp = 20,
        identityGapDp = 8,
        requestGapDp = 12,
        scopeGapDp = 12,
        actionMinimumHeightDp = 48,
        dimAmount = 0.18f,
    ),
)
