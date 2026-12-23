package app.smallthingz.injector

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.injector.InjectDesign
import smallthingz.ui.injector.InjectTheme

internal fun injectorDarkTheme(context: Context): Boolean = InjectorThemePreferences.isDark(
    InjectorThemePreferences.read(context), injectorSystemUiMode(context),
)

internal fun injectorTheme(context: Context): InjectTheme = InjectDesign.theme(context, injectorDarkTheme(context))

internal fun injectorColorScheme(context: Context): NativeColorScheme =
    InjectDesign.appearance.resolveColorScheme(context, injectorDarkTheme(context))

internal fun injectorPalette(context: Context): ControlPalette = injectorColorScheme(context).pageControls

/** The observer is independent of our package mirror; application resources are only a fallback. */
internal fun injectorSystemUiMode(context: Context): Int = injectorSystemNightMode(
    PluginHost.displayNightObserver(context)?.dark?.value,
    context.applicationContext.resources.configuration.uiMode,
)

internal fun injectorSystemNightMode(independentDark: Boolean?, fallbackUiMode: Int): Int =
    independentDark?.let { if (it) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO }
        ?: (fallbackUiMode and Configuration.UI_MODE_NIGHT_MASK)

/** Exact 9d reference mapping: API32+, and clear forced state when independence is unavailable. */
internal fun injectorApplicationNightMode(mode: NativeThemeMode, sdkInt: Int, independent: Boolean): Int? {
    if (sdkInt < Build.VERSION_CODES.S_V2) return null
    if (!independent) return UiModeManager.MODE_NIGHT_AUTO
    return when (mode) {
        NativeThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
        NativeThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
        NativeThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
    }
}

/** Own-package starting-window state only. No system setting, permission, or global night write. */
internal fun applyInjectorLaunchTheme(context: Context, mode: NativeThemeMode, independent: Boolean) {
    if (PluginHost.isHosted(context) || !PluginHost.isUserUnlocked(context)) return
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S_V2) return
    val night = injectorApplicationNightMode(mode, Build.VERSION.SDK_INT, independent) ?: return
    val receipt = SettingsThemeDiagnostic.beginMirror(context, mode, independent, night)
    try {
        requireNotNull(context.getSystemService(UiModeManager::class.java)) { "UiModeManager unavailable" }
            .setApplicationNightMode(night)
    } catch (failure: RuntimeException) {
        SettingsThemeDiagnostic.endMirror(receipt, context, failure)
        throw failure
    }
    SettingsThemeDiagnostic.endMirror(receipt, context, null)
}
