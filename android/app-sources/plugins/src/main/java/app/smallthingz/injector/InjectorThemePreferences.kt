package app.smallthingz.injector

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import smallthingz.ui.components.NativeThemeMode

/** App-owned persistence; labels, icons and the selector remain shared UI components. */
internal object InjectorThemePreferences {
    const val KEY = "theme_mode"

    fun read(context: Context): NativeThemeMode =
        PluginHost.themeMode(context)

    fun read(preferences: SharedPreferences): NativeThemeMode = decode(
        try { preferences.getInt(KEY, 0) } catch (_: ClassCastException) { 0 },
    )

    fun write(context: Context, mode: NativeThemeMode) {
        checkNotNull(PluginHost.themeController(context)) { "Theme selection is unavailable in this host" }
            .select(mode)
    }

    /** Durable worker primitive; the selector uses the asynchronous Context overload above. */
    fun write(preferences: SharedPreferences, mode: NativeThemeMode): Boolean =
        persist(preferences, read(preferences), mode) == InjectorThemeWriteResult.Saved

    internal fun persist(preferences: SharedPreferences, previous: NativeThemeMode,
        mode: NativeThemeMode): InjectorThemeWriteResult {
        var cause: RuntimeException? = null
        val saved = try {
            preferences.edit().putInt(KEY, encode(mode)).commit()
        } catch (error: RuntimeException) { cause = error; false }
        if (saved) return InjectorThemeWriteResult.Saved
        // commit(false) may already have changed memory. Repair only this UI key, and preserve
        // whether the repair was durably confirmed instead of inferring that from memory.
        var rollbackCause: RuntimeException? = null
        val rollbackConfirmed = try {
            preferences.edit().putInt(KEY, encode(previous)).commit()
        } catch (error: RuntimeException) { rollbackCause = error; false }
        return InjectorThemeWriteResult.Failed(cause, rollbackConfirmed, rollbackCause)
    }

    internal fun encode(mode: NativeThemeMode): Int = when (mode) {
        NativeThemeMode.SYSTEM -> 0
        NativeThemeMode.LIGHT -> 1
        NativeThemeMode.DARK -> 2
    }

    internal fun decode(code: Int): NativeThemeMode = when (code) {
        1 -> NativeThemeMode.LIGHT
        2 -> NativeThemeMode.DARK
        else -> NativeThemeMode.SYSTEM
    }

    internal fun nightMode(mode: NativeThemeMode, systemUiMode: Int): Int = when (mode) {
        NativeThemeMode.SYSTEM -> if (systemUiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        NativeThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
        NativeThemeMode.DARK -> Configuration.UI_MODE_NIGHT_YES
    }

    fun isDark(mode: NativeThemeMode, systemUiMode: Int): Boolean =
        nightMode(mode, systemUiMode) == Configuration.UI_MODE_NIGHT_YES
}
