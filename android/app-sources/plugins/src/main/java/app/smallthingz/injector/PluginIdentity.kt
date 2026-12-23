package app.smallthingz.injector

import android.content.Context
import android.widget.LinearLayout
import smallthingz.ui.injector.InjectPluginIdentityView

/** Manifest/resource selection stays local; shared UI owns the identity's shape and typography. */
internal fun pluginIdentity(context: Context, ui: InjectorAppearance, manifest: PluginManifest,
    title: String = manifest.name, buttonSurface: Boolean = false, showTitle: Boolean = true): LinearLayout =
    InjectPluginIdentityView(context, ui.theme, pluginIcon(manifest),
        title = title.takeIf { showTitle }, buttonSurface = buttonSurface)
