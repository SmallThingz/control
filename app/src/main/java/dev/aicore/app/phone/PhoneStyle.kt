package dev.aicore.app.phone

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView
import androidx.core.graphics.PathParser
import dev.aicore.app.R
import smallthingz.ui.components.*
import smallthingz.ui.reverb.ReverbApplicationAction
import smallthingz.ui.reverb.ReverbApplicationGroup
import smallthingz.ui.reverb.ReverbApplicationWidgets
import smallthingz.ui.reverb.ReverbDesign
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import kotlin.math.roundToInt

internal class PhoneStyle(
    private val context: Context,
    themeMode: NativeThemeMode = PhoneTheme.windowMode(context),
) {
    val appearance = ReverbDesign.appearance
    // A supplied window/dialog context can still carry the previous appearance. Resolve
    // the selected mode explicitly instead of assuming its resource override survived.
    var dark = PhoneTheme.isDark(themeMode, context.resources.configuration.uiMode)
        private set
    var colors = appearance.resolveColorScheme(context, dark)
        private set
    val componentPalette get() = colors.pageControls
    val settingsSelectionPalette get() = colors.settingsControls
    val textDensity = Density(context)
    val fontResolver by lazy { createFontFamilyResolver(context) }
    var reverbTheme = ReverbDesign.windowTheme(textDensity, fontResolver, colors)
        private set

    private var widgets = ReverbApplicationWidgets(context, reverbTheme)

    /** Keep the style identity held by live owners; replace only immutable presentation recipes. */
    fun refreshAppearance() {
        dark = PhoneTheme.isDark(PhoneTheme.windowMode(context), context.resources.configuration.uiMode)
        colors = appearance.resolveColorScheme(context, dark)
        reverbTheme = ReverbDesign.windowTheme(textDensity, fontResolver, colors)
        widgets = ReverbApplicationWidgets(context, reverbTheme)
    }

    fun dp(value: Int) = dp(value.toFloat())
    fun dp(value: Float) = (value * textDensity.density).roundToInt()

    fun background(topBar: Boolean = false) = widgets.background(topBar)
    fun informationalSheet(anchor: View, title: String, onDismiss: () -> Unit): NativeActionSheet =
        widgets.informationalSheet(anchor, title, onDismiss)
    fun floatingPanel(body: View): NativeFloatingPanelSurface = widgets.floatingPanel(body)
    fun sectionLabel(label: Int, topInset: Boolean = true) = widgets.sectionLabel(context.getText(label), topInset)

    // Compatibility signatures bind only published roles. New call sites should use semantic widgets.
    fun settingsGroup(recipe: NativeGroupSurfaceRecipe = appearance.groupSurfaces.settingsGroup) =
        widgets.settingsGroup(when (recipe) {
            appearance.groupSurfaces.settingsGroup -> ReverbApplicationGroup.SETTINGS
            appearance.groupSurfaces.settingsChoices -> ReverbApplicationGroup.CHOICES
            appearance.groupSurfaces.settingsWarning -> ReverbApplicationGroup.WARNING
            appearance.groupSurfaces.recordingRow.surface -> ReverbApplicationGroup.RECORDING
            else -> error("Use a shared semantic group role")
        })

    fun text(value: String = "", secondary: Boolean = false, heading: Boolean = false,
        role: NativeTypographyRole = when {
            heading -> NativeTypographyRole.TITLE_LARGE
            secondary -> NativeTypographyRole.BODY_SMALL
            else -> NativeTypographyRole.BODY_MEDIUM
        }) = widgets.text(value, secondary, heading, role)
    fun nativeTextStyle(role: NativeTypographyRole): NativeTextStyle = widgets.nativeTextStyle(role)

    fun button(label: String, primary: Boolean = false, action: () -> Unit) = widgets.button(label, primary, action)
    fun button(label: String, recipe: NativeButtonRecipe, action: () -> Unit) = widgets.button(label,
        when (recipe) {
            appearance.buttons.filled -> ReverbApplicationAction.PRIMARY
            appearance.buttons.neutralText -> ReverbApplicationAction.SECONDARY
            appearance.buttons.text -> ReverbApplicationAction.ACCENT
            appearance.buttons.destructive -> ReverbApplicationAction.DESTRUCTIVE
            appearance.buttons.destructiveText -> ReverbApplicationAction.DESTRUCTIVE_TEXT
            appearance.buttons.tonal -> ReverbApplicationAction.TONAL
            appearance.buttons.footerBack -> ReverbApplicationAction.FOOTER_BACK
            appearance.buttons.footerContinue -> ReverbApplicationAction.FOOTER_CONTINUE
            appearance.buttons.raisedText -> ReverbApplicationAction.RAISED_TEXT
            appearance.buttons.raisedIcon -> ReverbApplicationAction.ICON
            appearance.buttons.largeRaisedIcon -> ReverbApplicationAction.LARGE_ICON
            else -> error("Use a shared semantic action role")
        }, action)
    fun bindButton(button: NativeMaterialButtonView, enabled: Boolean, primary: Boolean = false,
        label: String = button.label.getText()) = widgets.bindButton(button, enabled, primary, label)
    fun actionPair(first: NativeMaterialButtonView, second: NativeMaterialButtonView): View = widgets.actionPair(first, second)
    fun icon(resource: Int, label: String, action: () -> Unit) = icon(context.getDrawable(resource), label, action)
    fun icon(glyph: Drawable?, label: String, action: () -> Unit) = widgets.icon(glyph, label, action)
    /** Render the shared bell geometry directly, without an intermediate VectorDrawable cache. */
    fun requestIcon(): Drawable {
        val path = requireNotNull(PathParser.createPathFromPathData(context.getString(R.string.rc_notifications_path)))
        val mask = NativePathIconMask(path)
        return object : CachedPathIconDrawable({ mask }, textDensity.density, colors.ink) {
            // Cache at the dialog ImageView's measured size instead of upscaling a 24dp cache.
            override fun getIntrinsicWidth(): Int = -1
            override fun getIntrinsicHeight(): Int = -1
        }
    }
    fun toolbarIcon(resource: Int, label: String, action: () -> Unit) =
        widgets.toolbarIcon(requireNotNull(context.getDrawable(resource)), label, action)
    fun bindToolbarIcon(button: NativeTopBarAction, enabled: Boolean, action: () -> Unit) =
        widgets.bindToolbarIcon(button, enabled, action)
    fun toggle(label: String, changed: (Boolean) -> Unit) = widgets.toggle(label, changed)
    fun toggle(label: TextView, changed: (Boolean) -> Unit) = widgets.toggle(label, changed)
    fun toggle(label: TextView, detail: TextView?, changed: (Boolean) -> Unit) = widgets.toggle(label, detail, changed)
    fun bindToggle(row: NativeToggleRow, checked: Boolean, enabled: Boolean = true) = widgets.bindToggle(row, checked, enabled)
    fun settingsSegments(inputAllowed: () -> Boolean): NativeSegmentedControl = widgets.settingsSegments(inputAllowed)
    fun selectorRow(label: String, selector: NativeSegmentedControl, titleAction: View? = null): View =
        widgets.selectorRow(label, selector, titleAction)
    fun input() = widgets.input()
    fun labeledInput(label: String, editor: NativeTextField) = widgets.labeledInput(label, editor)
    fun joinedInputs(vararg inputs: Pair<String, NativeTextField>): View = widgets.joinedInputs(*inputs)
}

internal object PhoneTheme {
    private const val PREFERENCES = "rc.appearance"
    private const val MODE = "theme"

    fun mode(context: Context): NativeThemeMode {
        val saved = readCommittedSettingsString(pendingSettingsImport(context), MODE) {
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(MODE, null)
        }
        return NativeThemeMode.entries.firstOrNull { it.name == saved } ?: NativeThemeMode.SYSTEM
    }

    /** Dialog/sheet factories inherit the selected window preview, never a global draft. */
    fun windowMode(context: Context): NativeThemeMode {
        var current = context
        while (current is ContextWrapper) {
            if (current is PhoneAppearance) return current.mode
            val next = current.baseContext
            if (next === current) break
            current = next
        }
        return mode(context)
    }

    fun select(context: Context, mode: NativeThemeMode) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(MODE, mode.name).apply()
    }

    fun isDark(mode: NativeThemeMode, systemUiMode: Int): Boolean = when (mode) {
        NativeThemeMode.SYSTEM -> systemUiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        NativeThemeMode.LIGHT -> false
        NativeThemeMode.DARK -> true
    }

    // Pass the unoverridden base context. An explicit mode allows a window-local
    // preview without writing preferences or bypassing the settings transaction.
    fun wrap(context: Context, mode: NativeThemeMode = mode(context)): Context {
        if (mode == NativeThemeMode.SYSTEM) return context
        return context.createConfigurationContext(Configuration().apply {
            // Override only night mode; inherit text size and UI type from the host.
            fontScale = 0f
            uiMode = if (isDark(mode, context.resources.configuration.uiMode))
                Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        })
    }
}
