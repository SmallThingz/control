package app.smallthingz.injector

import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import org.json.JSONObject

internal object PluginQuickSettings {
    private val services = listOf(
        PluginTileService.Slot1::class.java, PluginTileService.Slot2::class.java, PluginTileService.Slot3::class.java, PluginTileService.Slot4::class.java,
        PluginTileService.Slot5::class.java, PluginTileService.Slot6::class.java, PluginTileService.Slot7::class.java, PluginTileService.Slot8::class.java,
        PluginTileService.Slot9::class.java, PluginTileService.Slot10::class.java, PluginTileService.Slot11::class.java, PluginTileService.Slot12::class.java,
        PluginTileService.Slot13::class.java, PluginTileService.Slot14::class.java, PluginTileService.Slot15::class.java, PluginTileService.Slot16::class.java,
    )

    data class AddResult(val platformResult: Int, val ready: Boolean, val conflictingTile: Boolean)

    private data class Prompt(val id: String, val startedAt: Long)
    private var prompt: Prompt? = null

    fun prefs(context: Context) = context.getSharedPreferences("plugin-quick-settings", Context.MODE_PRIVATE)

    fun reservation(context: Context, slot: Int): PluginTileReservation? =
        prefs(context).getString(slot.toString(), null)?.let { raw ->
            val json = JSONObject(raw)
            PluginTileReservation(PluginTileBinding(json.getString("plugin"), json.getString("lineage")),
                json.optString("token", "legacy:$slot"),
                TileReservationPhase.valueOf(json.optString("phase", TileReservationPhase.PENDING.name)),
                json.optBoolean("observed"))
        }

    private fun save(context: Context, slot: Int, reservation: PluginTileReservation) {
        val record = JSONObject().put("plugin", reservation.binding.pluginId).put("lineage", reservation.binding.lineage)
            .put("token", reservation.token).put("phase", reservation.phase.name).put("observed", reservation.observed)
        check(prefs(context).edit().putString(slot.toString(), record.toString()).commit()) { "Could not save tile binding." }
    }

    fun installed(context: Context, binding: PluginTileBinding): InstalledPlugin? =
        PluginStore(context).get(binding.pluginId)?.takeIf {
            binding.matches(it.manifest.id, it.stateDirectory.name)
        }

    fun canRequestAdd(): Boolean = canRequestPluginTile(Build.VERSION.SDK_INT)

    /** Call from a focused Activity with execution approval for this exact installation. */
    fun requestAdd(activity: Activity, pluginId: String, installationId: String, result: (AddResult) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (Build.VERSION.SDK_INT < 33) throw IllegalStateException("Adding Quick Settings tiles requires Android 13.")
        check(activity.hasWindowFocus()) { "Open injector to add this tile." }
        val statusBar = checkNotNull(activity.getSystemService(StatusBarManager::class.java)) {
            "Quick Settings is unavailable on this device."
        }
        val now = SystemClock.elapsedRealtime()
        check(prompt?.let { now - it.startedAt < 300_000L } != true) { "Finish the current Quick Settings prompt first." }
        val plugin = requireNotNull(PluginStore(activity).get(pluginId)) { "Plugin is no longer installed." }
        check(plugin.installationId == installationId) { "Plugin installation changed." }
        check(PluginRuntime(activity).tileApproved(plugin)) { "Review this installation in injector first." }
        val context = activity.applicationContext
        val binding = PluginTileBinding(pluginId, plugin.stateDirectory.name)
        val slots = services.indices.map { reservation(context, it) }
        val slot = tileSlot(slots, binding)
        check(slot >= 0) { "All injector tile slots are in use or awaiting confirmation." }
        val previous = slots[slot]
        check(previous?.phase != TileReservationPhase.BLOCKED) { "Remove the conflicting tile in Quick Settings first." }
        val reserved = previous ?: PluginTileReservation(binding, UUID.randomUUID().toString())
        val target = PluginTileRequest(binding, reserved.token, plugin.installationId)
        val icon = plugin.manifest.resolvedTileIcon().tileIcon(context, plugin.directory)
        save(context, slot, reserved)
        setEnabled(context, slot, true)
        val request = Prompt(UUID.randomUUID().toString(), now)
        prompt = request
        try {
            statusBar.requestAddTileService(
                ComponentName(context, services[slot]), plugin.manifest.tileLabel(), icon, activity.mainExecutor,
            ) { code ->
                if (prompt?.id == request.id) {
                    prompt = null
                    val next = try {
                        val current = reservation(context, slot)?.takeIf(target::owns)
                        val resolved = current?.afterPrompt(promptOutcome(code), recovering = previous != null)
                        if (current != null) {
                            if (resolved == null) release(context, slot, current.token)
                            else if (resolved != current) save(context, slot, resolved)
                        }
                        resolved
                    } catch (error: Exception) {
                        Log.w("PluginQuickSettings", "Could not record tile add result", error)
                        null
                    }
                    try {
                        val installed = installed(context, binding)
                        result(AddResult(code, target.confirmed(next, installed?.installationId),
                            next?.phase == TileReservationPhase.BLOCKED))
                    } catch (error: Exception) {
                        Log.w("PluginQuickSettings", "Tile add result listener failed", error)
                    }
                }
            }
        } catch (error: RuntimeException) {
            if (prompt?.id == request.id) prompt = null
            // Dispatch may have crossed Binder. A fresh request for this binding can reconcile it.
            throw error
        }
    }

    internal fun promptOutcome(code: Int) = when (code) {
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> TilePromptOutcome.ADDED
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> TilePromptOutcome.ALREADY_ADDED
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> TilePromptOutcome.NOT_ADDED
        StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS,
        StatusBarManager.TILE_ADD_REQUEST_ERROR_NO_STATUS_BAR_SERVICE,
        StatusBarManager.TILE_ADD_REQUEST_ERROR_BAD_COMPONENT,
        StatusBarManager.TILE_ADD_REQUEST_ERROR_MISMATCHED_PACKAGE,
        StatusBarManager.TILE_ADD_REQUEST_ERROR_NOT_CURRENT_USER,
        StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND -> TilePromptOutcome.REJECTED_BEFORE_PROMPT
        else -> TilePromptOutcome.UNKNOWN
    }

    fun observePresence(context: Context, slot: Int, token: String) {
        val current = reservation(context, slot)?.takeIf { it.token == token } ?: return
        if (!current.observed) save(context, slot, current.copy(observed = true))
    }

    fun release(context: Context, slot: Int, token: String) {
        if (reservation(context, slot)?.token != token) return
        setEnabled(context, slot, false)
        check(prefs(context).edit().remove(slot.toString()).commit()) { "Could not remove tile binding." }
    }

    private fun setEnabled(context: Context, slot: Int, enabled: Boolean) {
        context.packageManager.setComponentEnabledSetting(ComponentName(context, services[slot]),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
    }
}
