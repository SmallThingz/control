package app.smallthingz.injector

/** Only explicit, same-task app pages participate; external/system/consent windows keep Android ownership. */
internal enum class ScreenMotionRoute { SETTINGS_REVEAL, BOTTOM_PANEL, END_PANEL }

internal fun screenMotionRoute(className: String?, onboarding: Boolean): ScreenMotionRoute? = when (className) {
    "app.smallthingz.injector.PermissionsActivity" ->
        if (onboarding) ScreenMotionRoute.BOTTOM_PANEL else ScreenMotionRoute.SETTINGS_REVEAL
    "app.smallthingz.injector.PluginIncidentsActivity" -> ScreenMotionRoute.END_PANEL
    "app.smallthingz.injector.PluginCatalogActivity",
    "app.smallthingz.injector.PluginDetailActivity",
    "app.smallthingz.injector.IntegrationsActivity",
    "app.smallthingz.injector.AutomationsActivity" -> ScreenMotionRoute.BOTTOM_PANEL
    else -> null
}

/** Pure allocation policy, shared by first-entry and return snapshots. */
internal fun screenSnapshotSize(width: Int, height: Int, maxPixels: Int): Pair<Int, Int>? {
    if (width <= 0 || height <= 0 || maxPixels <= 0) return null
    val scale = minOf(1.0, kotlin.math.sqrt(maxPixels.toDouble() / (width.toDouble() * height)))
    val w = maxOf(1, (width * scale).toInt()).coerceAtMost(maxPixels)
    val h = maxOf(1, (height * scale).toInt()).coerceAtMost(maxPixels / w)
    return w to h
}
