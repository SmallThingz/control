package app.smallthingz.injector

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.components.NativeThemeMode

/** First-party settings only; authorization and mutation receipts belong to the caller. */
internal object ControlAppSettings {
    fun read(context: Context): JSONObject {
        val application = context.applicationContext
        return read(standaloneThemeController(context), injectorSystemUiMode(application))
    }

    /** Call on main after rechecking management access. Retains only the application. */
    fun requestTheme(context: Context, mode: String, beforePersist: (() -> Unit)? = null,
        complete: (JSONObject) -> Unit) {
        val application = context.applicationContext
        requestTheme(standaloneThemeController(context), mode, { injectorSystemUiMode(application) }, beforePersist, complete)
    }

    private fun standaloneThemeController(context: Context): InjectorThemeController {
        check(!PluginHost.isHosted(context) && PluginHost.isUserUnlocked(context)) {
            "Theme settings require the unlocked standalone injector app; hosted or locked access is unavailable."
        }
        return checkNotNull(PluginHost.themeController(context)) {
            "Standalone injector theme controller is unavailable."
        }
    }

    internal fun read(controller: InjectorThemeController, systemUiMode: Int): JSONObject {
        val selected = controller.mode
        val persistence = controller.persistenceState.value
        return JSONObject().put("theme", JSONObject()
            .put("mode", wireMode(selected))
            .put("effective", if (InjectorThemePreferences.isDark(selected, systemUiMode)) "dark" else "light")
            .put("saved_mode", wireMode(persistence.mode))
            .put("persistence_confirmed", persistence.confirmed)
            .put("available_modes", JSONArray(listOf("system", "light", "dark"))))
    }

    internal fun requestTheme(controller: InjectorThemeController, mode: String,
        systemUiMode: () -> Int, complete: (JSONObject) -> Unit) =
        requestTheme(controller, mode, systemUiMode, null, complete)

    internal fun requestTheme(controller: InjectorThemeController, mode: String,
        systemUiMode: () -> Int, beforePersist: (() -> Unit)?, complete: (JSONObject) -> Unit) {
        val selected = when (mode) {
            "system" -> NativeThemeMode.SYSTEM
            "light" -> NativeThemeMode.LIGHT
            "dark" -> NativeThemeMode.DARK
            else -> throw IllegalArgumentException("Theme mode must be system, light, or dark.")
        }
        controller.select(selected, beforePersist = beforePersist) { result ->
            // The receipt describes this write; the snapshot may include a later UI selection.
            val reply = read(controller, systemUiMode()).put("requested_mode", mode)
                .put("persisted", result == InjectorThemeWriteResult.Saved)
            when (result) {
                InjectorThemeWriteResult.Saved -> reply.put("status", "succeeded")
                is InjectorThemeWriteResult.Failed -> {
                    reply.put("status", if (result.rollbackConfirmed) "failed" else "unknown")
                        .put("rollback_confirmed", result.rollbackConfirmed)
                        .withReceiptMessage(injectorThemeSaveError(
                            InjectorThemeSaveFailure(0, selected, result), mode))
                }
            }
            complete(reply)
        }
    }

    private fun wireMode(mode: NativeThemeMode): String = when (mode) {
        NativeThemeMode.SYSTEM -> "system"
        NativeThemeMode.LIGHT -> "light"
        NativeThemeMode.DARK -> "dark"
    }
}
