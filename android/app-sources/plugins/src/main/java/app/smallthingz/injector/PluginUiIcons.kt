package app.smallthingz.injector

/** One glyph vocabulary for installed identities, catalog rows and Quick Settings. */
internal fun pluginIcon(manifest: PluginManifest): Int =
    pluginIcon(resolvedPluginIcon(manifest.id, manifest.presentation?.icon))

internal fun PluginManifest.resolvedTileIcon(): PluginIconSpec = when (val declared = quickSettings?.icon) {
    is PluginIconSpec.LocalPng -> declared
    is PluginIconSpec.Builtin -> resolvedPluginIcon(id, declared)
    null -> resolvedPluginIcon(id, presentation?.icon)
}

internal fun resolvedPluginIcon(id: String, declared: PluginPresentationIcon?): PluginPresentationIcon {
    // Old shipped manifests used the generic glyph. Rendering upgrades them without replacing
    // their installation, approved payload, saved inputs or runtime state.
    if (id == "animation-speed" && declared == PluginPresentationIcon.WINDOWS) return PluginPresentationIcon.ANIMATION
    if (declared != null && declared != PluginPresentationIcon.PLUGIN) return declared
    return when (id) {
        "caffeine" -> PluginPresentationIcon.COFFEE
        "battery-charge-limit" -> PluginPresentationIcon.BATTERY
        "cpu-control" -> PluginPresentationIcon.CPU
        "miui-activity-retention", "miui-floating-windows" -> PluginPresentationIcon.WINDOWS
        "internet-blocker" -> PluginPresentationIcon.INTERNET
        "sensor-blocker" -> PluginPresentationIcon.SENSORS
        "animation-speed" -> PluginPresentationIcon.ANIMATION
        "display-timeout", "screen-timeout" -> PluginPresentationIcon.TIMER
        "system-summary" -> PluginPresentationIcon.INFO
        else -> PluginPresentationIcon.PLUGIN
    }
}

internal fun catalogPluginIcon(entry: CatalogEntry): Int {
    val declared = PluginPresentationIcon.entries.firstOrNull { it.name.lowercase() == entry.icon.builtin }
    val path = entry.release.manifestPath.split('/')
    val id = if (path.size == 3 && path.first() == "plugins" && path.last() == "plugin.json") path[1] else ""
    return pluginIcon(resolvedPluginIcon(id, declared))
}

internal fun pluginIcon(icon: PluginPresentationIcon?): Int = when (icon) {
    PluginPresentationIcon.BATTERY -> R.drawable.ic_plugin_battery
    PluginPresentationIcon.CPU -> R.drawable.ic_plugin_cpu
    PluginPresentationIcon.WINDOWS -> R.drawable.ic_plugin_windows
    PluginPresentationIcon.COFFEE -> R.drawable.ic_tile_coffee
    PluginPresentationIcon.INTERNET -> R.drawable.ic_plugin_internet
    PluginPresentationIcon.SENSORS -> R.drawable.ic_plugin_sensors
    PluginPresentationIcon.ANIMATION -> R.drawable.ic_plugin_animation
    PluginPresentationIcon.TIMER -> R.drawable.ic_plugin_timer
    PluginPresentationIcon.INFO -> R.drawable.ic_plugin_info
    else -> R.drawable.ic_plugin_generic
}
