package app.smallthingz.injector

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.text.NativeTypographyRole
import kotlin.math.roundToInt

/** Capture one explicit selection. Recycled cards, stale menus and duplicate clicks cannot retarget it. */
internal fun restoreMenuAction(generation: String?, current: () -> PluginDetailState?,
                               disable: (InstalledPlugin, Long?) -> Unit): (() -> Unit)? {
    fun selection() = current()?.takeIf { it.restoreAvailable && !it.busy && !it.waiting && !it.replacing &&
        !it.removed && it.installed?.installationId == generation }
    val state = selection() ?: return null
    val plugin = state.installed ?: return null
    val revision = state.receipt?.revision
    var consumed = false
    return {
        val latest = selection()
        if (!consumed && latest != null && latest.receipt?.revision == revision) {
            consumed = true
            disable(plugin, revision)
        }
    }
}

internal fun showPluginActions(panels: InjectorPanels, ui: InjectorAppearance, manifest: PluginManifest,
    deleteReason: String?, onFiles: () -> Unit, onLogs: () -> Unit, onDelete: () -> Unit,
    onAddTile: (() -> Unit)? = null, onRestore: (() -> Unit)? = null, placement: PanelPlacement = PanelPlacement.BOTTOM,
    onPinShortcut: (() -> Unit)? = null, filesReason: () -> String? = { null }) {
    panels.show(manifest.name, showClose = false, manifest = manifest, buttonPluginMark = true, placement = placement) { column, close, _ ->
        column.addView(ui.group {
            val style = ui.defaults.modals.floating.link
            setCornerRadiusDp(style.radiusDp)
            setPaletteImmediately(style.fill(ui.scheme), ui.scheme.border)
            fun action(label: String, icon: MaterialRoundedIcon, reason: String? = null,
                currentReason: () -> String? = { reason }, run: () -> Unit) {
                val glyph = ui.icon(icon)
                val row = NativeSettingsRow(column.context, ui.scheme.settingsControls,
                    NativeSettingsRowStyle(iconRole = NativeTextRole.CONTENT))
                bindPluginMenuAction(row, label, glyph, currentReason, close, run)
                addRow(row, NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    dividerTop = pointerContent.childCount > 0
                })
            }
            action("Files", MaterialRoundedIcon.Folder, currentReason = filesReason, run = onFiles)
            action("Logs", MaterialRoundedIcon.FormatListBulleted, run = onLogs)
            onPinShortcut?.let { action("Add to home screen", MaterialRoundedIcon.Add, run = it) }
            onAddTile?.let { action("Add Quick Settings tile", MaterialRoundedIcon.Add, run = it) }
            onRestore?.let {
                val label = if (BatteryRestorationInspection.supports(manifest)) "Verify restoration" else "Restore changes"
                action(label, MaterialRoundedIcon.RestartAlt, run = it)
            }
            action("Delete", MaterialRoundedIcon.Delete, deleteReason, run = onDelete)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
}

internal fun confirmPluginDelete(panels: InjectorPanels, ui: InjectorAppearance, manifest: PluginManifest,
    onDelete: () -> String?) {
    panels.show(manifest.name, showClose = false, manifest = manifest) { column, close, owned ->
        val gap = (12 * column.resources.displayMetrics.density).roundToInt()
        column.addView(ui.paragraph("Delete this plugin and its saved data?", NativeTypographyRole.BODY_MEDIUM),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = gap })
        val feedback = ui.paragraph("", NativeTypographyRole.BODY_MEDIUM, ui.scheme.error).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        column.addView(feedback, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = gap })
        column.addView(ui.dialogActions(owned, "Delete", close, MaterialRoundedIcon.Delete) {
            val reason = onDelete()
            if (reason == null) close() else { feedback.setText(reason); feedback.visibility = View.VISIBLE }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
}

internal fun pluginDeleteReason(state: PluginDetailState): String? = when {
    state.installed == null -> "Plugin is no longer installed."
    state.installed.enabled -> "Turn off before deleting."
    state.busy || state.waiting -> "Wait for the current action."
    state.receipt?.status == "unknown" -> "Check the unfinished action in Logs."
    else -> null
}

/** Recheck before dismissal: a stale enabled row becomes its one explanatory unavailable row. */
internal fun bindPluginMenuAction(row: NativeSettingsRow, label: String, icon: Drawable?,
    currentReason: () -> String?, close: () -> Unit, run: () -> Unit) {
    fun bind(reason: String?) {
        row.bind(label, reason, icon = icon, onClick = if (reason != null) null else ({
            val latest = currentReason()
            if (latest != null) {
                row.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                bind(latest)
            } else { close(); run() }
        }))
    }
    bind(currentReason())
}

internal fun pluginFilesReason(state: PluginDetailState): String? = when {
    state.installed == null || state.removed -> "Plugin is no longer installed."
    state.busy -> "Wait for the current action before opening Files."
    else -> null
}

/** Use a launcher-masked icon and explicit destination. The launcher owns confirmation. */
@androidx.annotation.MainThread
fun pinControlShortcut(context: android.content.Context, id: String, label: String, glyph: Int,
                       destination: android.content.Intent, fill: Int, ink: Int,
                       current: () -> Boolean, failed: () -> Unit) {
    if (!current()) return
    val manager = context.getSystemService(android.content.pm.ShortcutManager::class.java)
    if (manager == null || !manager.isRequestPinShortcutSupported ||
        destination.component?.packageName != context.packageName) {
        failed()
        return
    }
    // Snapshot the explicit destination before worker preparation; no UI view is retained.
    val app = context.applicationContext
    val launch = android.content.Intent(destination)
    // Resolve any context-themed drawable on its owner thread. The mutated instance is
    // privately owned by this request; worker rasterization does not touch the View tree.
    val drawable = runCatching { requireNotNull(context.getDrawable(glyph)).mutate() }.getOrElse {
        failed()
        return
    }
    shortcutPinDispatch().enqueue(current, failed, prepare = ShortcutPinDispatch.Prepare {
        val size = manager.iconMaxWidth.coerceIn(96, 512)
        val image = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        image.eraseColor(fill)
        val inset = size / 4
        drawable.apply {
            setTint(ink)
            setBounds(inset, inset, size - inset, size - inset)
            draw(android.graphics.Canvas(image))
        }
        android.content.pm.ShortcutInfo.Builder(app, id).setShortLabel(label)
            .setIcon(android.graphics.drawable.Icon.createWithAdaptiveBitmap(image))
            .setIntent(launch).build()
    }, request = ShortcutPinDispatch.Request { shortcut -> manager.requestPinShortcut(shortcut, null) })
}
