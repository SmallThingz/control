package app.smallthingz.injector

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeThemedToolbarAction
import smallthingz.ui.components.NativeToolbarActionTone
import smallthingz.ui.components.NativeToolbarBackground
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.injector.InjectSelectionTopBarLayout
import smallthingz.ui.text.view.NativePlainTextViewGeometry
import smallthingz.ui.text.view.NativeSourceAccessibilityNode
import smallthingz.ui.text.view.PlainTextAccessibilityWindowScope
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** The same shared-surface action composition as Reverb's library selection toolbar. */
// Keep the host signature while toolbar actions use their shared standalone semantics.
@Suppress("UNUSED_PARAMETER")
internal fun availableCatalogToolbar(
    context: Context,
    ui: InjectorAppearance,
    root: View,
    cursor: PlainTextAccessibilityWindowScope,
    geometry: NativePlainTextViewGeometry,
    source: (View) -> NativeSourceAccessibilityNode,
    owned: MutableList<AutoCloseable>,
    onBack: () -> Unit,
    onInstallZip: () -> Unit,
    onManageCatalogs: () -> Unit,
): AvailableCatalogToolbar {
    val density = context.resources.displayMetrics.density
    val style = ui.defaults.toolbars
    val tone = NativeToolbarActionTone.NEUTRAL
    val target = (style.action.minimumTargetDp * density).roundToInt()
    fun action(label: String, icon: MaterialRoundedIcon, onClick: () -> Unit, sharedSurface: Boolean = true) =
        NativeThemedToolbarAction(context, density, ui.scheme, { root }, label,
            selectionWrapper = true, sharedSurface = sharedSurface, rolePresent = true,
            style = style).apply {
            val actionTone = if (sharedSurface) tone else NativeToolbarActionTone.MUTED
            val tint = style.actionTint(ui.scheme, actionTone)
            setGlyph(ui.icon(icon, tint), tint)
            bindToolbarAction(density, ui.scheme, true, actionTone, onClick)
        }
    val endActions = listOf(
        action("Install plugin from ZIP", MaterialRoundedIcon.Add, onInstallZip),
        action("Manage catalogs", MaterialRoundedIcon.FormatListBulleted, onManageCatalogs),
    )
    val actions = NativeGroupLayout(context, style.action.radiusDp, LinearLayout.HORIZONTAL).apply {
        NativeForeground.bindGroup(this, ui.scheme.settingsControls)
        setPaletteImmediately(style.actionFill(ui.scheme), style.actionOutline(ui.scheme, tone))
        endActions.forEachIndexed { index, action ->
            addRow(action, NativeGroupLayout.LayoutParams(target, target).apply { dividerStart = index > 0 })
        }
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
    }
    val back = action("Back", MaterialRoundedIcon.ArrowBack, onBack, sharedSurface = false)
    val title = ui.paragraph("Available plugins", style.selectionTitleRole, style.contentColor(ui.scheme)).apply {
        isAccessibilityHeading = true
    }
    return AvailableCatalogToolbar(context, back, title, actions, endActions).also {
        NativeToolbarBackground(it, style, ui.scheme)
    }
}

/** Retain the title handle for the host's narrow-width second row; placement stays shared. */
internal class AvailableCatalogToolbar(
    context: Context,
    back: View,
    val titleView: ParagraphView,
    actions: View,
    endActions: List<View>,
) : InjectSelectionTopBarLayout(context, back, titleView, actions, endActions) {
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
}
