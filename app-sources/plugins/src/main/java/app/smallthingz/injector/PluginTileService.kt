package app.smallthingz.injector

import android.app.Dialog
import android.app.NotificationManager
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import app.smallthingz.injector.awake.ScreenAwakeCapability
import java.io.Closeable
import kotlin.math.roundToInt
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.components.NativeBoundedDialogContentLayout
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeSurfaceStyle
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.injector.InjectDesign
import smallthingz.ui.text.NativeTypographyRole

abstract class PluginTileService(private val slot: Int) : TileService() {
    class Slot1 : PluginTileService(0)
    class Slot2 : PluginTileService(1)
    class Slot3 : PluginTileService(2)
    class Slot4 : PluginTileService(3)

    class Slot5 : PluginTileService(4)
    class Slot6 : PluginTileService(5)
    class Slot7 : PluginTileService(6)
    class Slot8 : PluginTileService(7)
    class Slot9 : PluginTileService(8)
    class Slot10 : PluginTileService(9)
    class Slot11 : PluginTileService(10)
    class Slot12 : PluginTileService(11)
    class Slot13 : PluginTileService(12)
    class Slot14 : PluginTileService(13)
    class Slot15 : PluginTileService(14)
    class Slot16 : PluginTileService(15)

    private val runtime by lazy { PluginRuntime(this) }
    private var observation: Closeable? = null
    private var listening = false

    private var serviceToken: String? = null
    private var displayedTarget: PluginTileTarget? = null
    private var iconInstallation: String? = null
    private var cachedIcon: Icon? = null
    private val reservationChanges = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == slot.toString()) observeReservation()
    }

    override fun onCreate() {
        super.onCreate()
        serviceToken = PluginQuickSettings.reservation(this, slot)?.token
    }

    private fun reservation(): PluginTileReservation? =
        PluginQuickSettings.reservation(this, slot)?.takeIf { it.token == serviceToken }

    override fun onTileAdded() {
        serviceToken?.let { PluginQuickSettings.observePresence(this, slot, it) }
        refresh()
    }

    override fun onStartListening() {
        listening = true
        if (qsTile != null) serviceToken?.let { PluginQuickSettings.observePresence(this, slot, it) }
        PluginQuickSettings.prefs(this).registerOnSharedPreferenceChangeListener(reservationChanges)
        observeReservation()
    }

    private fun observeReservation() {
        refresh()
        observation?.close()
        observation = reservation()?.takeIf { it.phase == TileReservationPhase.CONFIRMED }?.binding
            ?.let { binding -> runtime.observe(binding.pluginId) { refresh() } }
    }

    override fun onStopListening() {
        listening = false
        displayedTarget = null
        PluginQuickSettings.prefs(this).unregisterOnSharedPreferenceChangeListener(reservationChanges)
        observation?.close()
        observation = null
    }

    override fun onDestroy() {
        onStopListening()
        super.onDestroy()
    }

    override fun onTileRemoved() {
        if (reservation() == null) return
        bursts.remove(slot)
        serviceToken?.let { PluginQuickSettings.release(this, slot, it) }
    }

    override fun onClick() {
        val selected = displayedTarget ?: return refresh()
        val binding = selected.request.binding
        val plugin = PluginQuickSettings.installed(this, binding) ?: return refresh()
        val state = runtime.snapshot(binding.pluginId)
        if (!selected.matches(reservation(), plugin.installationId, state)) return refresh()
        if (isLocked) {
            // A new click obtains its own SystemUI foreground-service allowance.
            unlockAndRun {
                if (!isLocked && selected.request.confirmed(reservation(),
                        PluginQuickSettings.installed(this, binding)?.installationId))
                    Toast.makeText(this, R.string.plugin_qs_tap_again, Toast.LENGTH_SHORT).show()
            }
            return
        }
        val burst = bursts[slot]?.takeIf { it.request == selected.request }
            ?: Burst(selected.request).also { bursts[slot] = it }
        val now = SystemClock.elapsedRealtime()
        if (burst.running) {
            plugin.manifest.resolvedTileSpec().enqueuePendingTap(burst.taps, now)
            return
        }
        execute(binding, burst, now, state)
    }

    private fun execute(binding: PluginTileBinding, burst: Burst, tappedAt: Long, state: PluginRuntimeState) {
        val plugin = PluginQuickSettings.installed(this, binding)
        if (bursts[slot] !== burst || isLocked || plugin == null ||
            !PluginTileTarget(burst.request, state).matches(reservation(), plugin.installationId,
                runtime.snapshot(binding.pluginId))) {
            burst.taps.clear()
            return refresh()
        }
        val spec = plugin.manifest.resolvedTileSpec()
        val observed = ScreenAwakeCapability.snapshot(plugin.installationId)
        // A reservation's Burst survives multiple requests. Receipt callbacks may arrive
        // synchronously, before executeTile returns a key, so fence each dispatch by identity.
        val dispatch = Dispatch()
        burst.dispatch = dispatch
        fun ownsDispatch() = bursts[slot] === burst && burst.dispatch === dispatch
        burst.running = true
        val receipt = try {
            // Read only a new cycle's declared duration, from this admitted installation.
            // Stop/active cycling and generic toggles must not depend on readable saved inputs.
            val savedDuration = if (!state.enabled && spec.durationInput != null && spec.durations.isNotEmpty())
                PluginInputs.loadValues(plugin)[spec.durationInput] as? String else null
            val action = spec.action(state.enabled, observed?.sessionId, burst.cycle, tappedAt,
                observed?.duration, savedDuration)
            runtime.executeTile(plugin, state, action) { completed ->
                if (!ownsDispatch() || dispatch.terminal ||
                    completed.status in setOf("running", "waiting")) return@executeTile
                dispatch.terminal = true
                burst.running = false
                val active = ScreenAwakeCapability.snapshot(plugin.installationId)?.takeIf { it.active }
                val current = runtime.snapshot(binding.pluginId)
                val sameRequest = burst.request.confirmed(reservation(),
                    PluginQuickSettings.installed(this, binding)?.installationId) &&
                    current.installationId == burst.installationId && current.receipt?.key == completed.key
                burst.cycle = if (sameRequest && completed.status == "success" && active != null && action.step != null)
                    PluginTileCycle(active.sessionId, action.step, tappedAt) else null
                refresh()
                if ((completed.status == "fail" || completed.status == "unknown") &&
                    sameRequest) {
                    tileFailureSummary(completed, current, burst.installationId, burst.lastReportedFailure,
                        getString(R.string.plugin_qs_failed), getString(R.string.plugin_qs_start_denied),
                        getString(R.string.plugin_qs_unknown))?.let { summary ->
                        burst.lastReportedFailure = completed.key
                        showFailureFeedback(summary)
                    }
                }
                if (!sameRequest || completed.status != "success") burst.taps.clear()
                while (burst.taps.isNotEmpty()) {
                    val next = burst.taps.removeFirst()
                    if (SystemClock.elapsedRealtime() - next in 0..TILE_RAPID_WINDOW_MS) {
                        execute(binding, burst, next, current)
                        break
                    }
                }
            }
        } catch (error: RuntimeException) {
            // Admission can reject before returning a receipt (for example, pending recovery).
            // Never retry a dispatch whose outcome is uncertain, or leave a stuck tap burst.
            if (ownsDispatch()) {
                dispatch.terminal = true
                burst.cycle = null
                burst.running = false
                burst.taps.clear()
                showFailureFeedback(uiFailureReason(error, getString(R.string.plugin_qs_failed)))
            }
            null
        }
        if (receipt == null && ownsDispatch()) {
            dispatch.terminal = true
            burst.running = false
            burst.taps.clear()
        }
        refresh()
    }

    private fun showFailureFeedback(summary: String) {
        val notificationsEnabled = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        when (tileFailurePresentation(notificationsEnabled, listening && !isLocked)) {
            TileFailurePresentation.TOAST ->
                Toast.makeText(applicationContext, summary, Toast.LENGTH_SHORT).show()
            TileFailurePresentation.DIALOG -> showFailureDialog(summary)
            TileFailurePresentation.NONE -> Unit
        }
    }

    private fun showFailureDialog(summary: String) {
        val ui = InjectorAppearance(this)
        val recipe = ui.defaults.modals.permissionDialog
        val dialog = Dialog(this, recipe.windowTheme)
        val metrics = dialog.context.resources.displayMetrics
        fun dp(value: Int) = (value * metrics.density).roundToInt()
        val close = ui.filledButton(getString(android.R.string.ok), MaterialRoundedIcon.Check, dialog::dismiss)
        val body = ui.paragraph(summary, NativeTypographyRole.BODY_MEDIUM)
        val footer = LinearLayout(dialog.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(recipe.contentInsetDp))
            addView(close.view, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                gravity = Gravity.END
                topMargin = dp(recipe.requestGapDp)
            })
        }
        val content = NativeBoundedDialogContentLayout(dialog.context, body, footer, recipe.contentInsetDp,
            availableHeight = {
                val visible = Rect().also { dialog.window?.decorView?.getWindowVisibleDisplayFrame(it) }
                val height = visible.height().takeIf { it > 0 } ?: dialog.context.resources.displayMetrics.heightPixels
                (height - dp(recipe.windowInsetDp * 2)).coerceAtLeast(1)
            })
        // Keep the TileService dialog host; resolve its paint from the shared modal recipe.
        val modal = InjectDesign.actionSheetStyle(ui.theme)
        dialog.setContentView(NativeSurface(dialog.context, NativeSurfaceStyle(
            fillColor = modal.palette.surfaceContainerLow,
            cornerRadiusDp = recipe.cornerRadiusDp,
            outlineColor = modal.palette.edgeColor,
            outlineWidthDp = modal.palette.edgeWidthDp,
            noise = modal.recipe.grainSeed != null && modal.recipe.grainIntensity > 0f,
            noiseSeed = modal.recipe.grainSeed ?: NoiseDrawable.SEED_BACKGROUND,
        )).apply {
            setNoiseIntensity(modal.recipe.grainIntensity)
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        requireNotNull(dialog.window).apply {
            recipe.placeAtBottom(this)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((metrics.widthPixels - dp(recipe.windowInsetDp * 2)).coerceIn(1, dp(recipe.maxWidthDp)),
                WRAP_CONTENT)
        }
        dialog.setOnDismissListener { close.close() }
        try {
            showDialog(dialog)
        } catch (error: WindowManager.BadTokenException) {
            close.close()
            Log.d("PluginQuickSettings", "Tile dialog token is no longer available", error)
        }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val reserved = reservation()
        val plugin = reserved?.binding
            ?.let { PluginQuickSettings.installed(this, it) }
        val state = plugin?.let { runtime.snapshot(it.manifest.id) }
        val approved = plugin != null && runtime.tileApproved(plugin)
        val blockedByUnknown = plugin != null && runtime.tileBlockedByUnknown(plugin)
        val presentation = pluginTileState(reserved, plugin?.installationId, state, approved, blockedByUnknown)
        val unavailable = presentation == PluginTileState.UNAVAILABLE
        displayedTarget = if (!unavailable && reserved != null && plugin != null && state != null)
            PluginTileTarget(PluginTileRequest(reserved.binding, reserved.token, plugin.installationId), state)
        else null
        tile.label = plugin?.manifest?.tileLabel() ?: getString(R.string.plugin_qs_tile)
        if (cachedIcon == null || iconInstallation != plugin?.installationId) {
            iconInstallation = plugin?.installationId
            cachedIcon = (plugin?.manifest?.resolvedTileIcon() ?: PluginIconSpec.Builtin.PLUGIN)
                .tileIcon(this, plugin?.directory)
        }
        tile.icon = cachedIcon
        tile.state = when (presentation) {
            PluginTileState.UNAVAILABLE -> Tile.STATE_UNAVAILABLE
            PluginTileState.ACTIVE -> Tile.STATE_ACTIVE
            PluginTileState.INACTIVE -> Tile.STATE_INACTIVE
        }
        val reason = pluginTileUnavailableReason(reserved, plugin?.installationId, state, approved, blockedByUnknown)
        val text = pluginTileText(tile.label.toString(), presentation, reason, state?.busy == true,
            if (!unavailable && state?.busy != true) plugin?.let {
                it.manifest.tileDurationLabel(ScreenAwakeCapability.snapshot(it.installationId)?.duration)
            } else null,
        ) { message ->
            getString(when (message) {
                PluginTileMessage.BINDING_REMOVED -> R.string.plugin_qs_binding_removed
                PluginTileMessage.BINDING_PENDING -> R.string.plugin_qs_binding_pending
                PluginTileMessage.BINDING_BLOCKED -> R.string.plugin_qs_binding_blocked
                PluginTileMessage.STATE_PENDING -> R.string.plugin_qs_state_pending
                PluginTileMessage.REVIEW_REQUIRED -> R.string.plugin_qs_review_required
                PluginTileMessage.OUTCOME_UNKNOWN -> R.string.plugin_qs_unknown
                PluginTileMessage.WAITING -> R.string.plugin_qs_waiting
                PluginTileMessage.APPLYING -> R.string.plugin_qs_pending
                PluginTileMessage.ON -> R.string.plugin_qs_on
                PluginTileMessage.OFF -> R.string.plugin_qs_off
            })
        }
        tile.contentDescription = text.contentDescription
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = text.subtitle
        tile.updateTile()
    }

    private class Dispatch {
        var terminal = false
    }

    private class Burst(val request: PluginTileRequest) {
        val installationId get() = request.installationId
        var dispatch: Dispatch? = null
        var running = false
        var lastReportedFailure: String? = null
        var cycle: PluginTileCycle? = null
        val taps = ArrayDeque<Long>()
    }

    private companion object {
        // TileService instances can be rebound between clicks. All accesses are on main.
        val bursts = mutableMapOf<Int, Burst>()
    }
}
