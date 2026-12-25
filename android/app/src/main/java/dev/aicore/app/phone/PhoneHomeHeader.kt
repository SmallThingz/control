package dev.aicore.app.phone

import android.content.Context
import android.view.View
import dev.aicore.app.R
import smallthingz.ui.reverb.ReverbHomeHeader
import smallthingz.ui.reverb.sectionHeader

internal class PhoneHomeHeader(
    context: Context, style: PhoneStyle, onAbout: () -> Unit, onApps: () -> Unit, onBrowser: () -> Unit,
    onIntegrations: (accessibilityFocused: Boolean) -> Unit, onSettings: () -> Unit,
) : ReverbHomeHeader(
    context, style.reverbTheme, R.mipmap.ic_launcher, R.drawable.rc_browser_apps, R.drawable.rc_material_power,
    context.getString(R.string.rc_about_control), context.getString(R.string.browser_apps_title),
    context.getString(R.string.rc_open_browser), context.getString(R.string.rc_settings_integrations),
    context.getString(R.string.rc_settings_title),
    { anchor, identity, dismiss -> anchor.phoneAboutDialog(style.reverbTheme, identity, dismiss) },
    onAbout, onApps, onBrowser, onIntegrations, onSettings,
)

internal fun integrationsHeader(context: Context, style: PhoneStyle, back: () -> Unit): View =
    style.reverbTheme.sectionHeader(context, context.getString(R.string.rc_settings_integrations),
        style.toolbarIcon(R.drawable.rc_back, context.getString(R.string.rc_back_to_control), back))
