package app.smallthingz.injector

import android.app.Activity
import android.app.StatusBarManager
import android.widget.Toast

/** A menu click can dismiss its window before the underlying Activity regains focus. */
internal class TileAddMenuAction {
    data class Selection(val pluginId: String, val installationId: String)
    private var selected: Selection? = null

    fun menuCallback(activity: Activity, plugin: InstalledPlugin?): (() -> Unit)? {
        if (plugin == null || !PluginQuickSettings.canRequestAdd()) return null
        val target = Selection(plugin.manifest.id, plugin.installationId)
        return {
            select(target)
            dispatchWhenFocused(activity)
        }
    }

    fun select(target: Selection) { selected = target }
    fun cancel() { selected = null }
    fun takeFocused(focused: Boolean): Selection? {
        if (!focused) return null
        return selected.also { selected = null }
    }

    fun dispatchWhenFocused(activity: Activity) {
        val target = takeFocused(activity.hasWindowFocus()) ?: return
        val context = activity.applicationContext
        fun report(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        try {
            // requestAdd re-reads the installation and its approval before calling Android.
            PluginQuickSettings.requestAdd(activity, target.pluginId, target.installationId) { result ->
                report(tileAddFeedback(result))
            }
        } catch (error: RuntimeException) {
            report(uiFailureReason(error, "Could not request the Quick Settings tile."))
        }
    }
}

internal fun tileAddFeedback(result: PluginQuickSettings.AddResult): String {
    if (result.conflictingTile) return "Remove the conflicting tile in Quick Settings first."
    return when (result.platformResult) {
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
            if (result.ready) "Tile added." else "Could not confirm this plugin’s tile."
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
            if (result.ready) "Tile already added." else "Could not confirm this plugin’s tile."
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Tile was not added."
        StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS -> "Finish the current Quick Settings prompt first."
        StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND -> "Open injector to add this tile."
        StatusBarManager.TILE_ADD_REQUEST_ERROR_NOT_CURRENT_USER -> "Switch to the current Android user to add this tile."
        StatusBarManager.TILE_ADD_REQUEST_ERROR_NO_STATUS_BAR_SERVICE -> "Quick Settings is currently unavailable."
        StatusBarManager.TILE_ADD_REQUEST_ERROR_BAD_COMPONENT -> "The tile service is unavailable."
        StatusBarManager.TILE_ADD_REQUEST_ERROR_MISMATCHED_PACKAGE -> "Android rejected the tile’s package identity."
        else -> "Android could not confirm the tile request (code ${result.platformResult})."
    }
}
