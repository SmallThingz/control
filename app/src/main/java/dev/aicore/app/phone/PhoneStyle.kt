package dev.aicore.app.phone

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import dev.aicore.app.R
import smallthingz.ui.components.*
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.graphics.hct.Cam16Color
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.FontWeight
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp
import kotlin.math.roundToInt

internal class PhoneStyle(private val context: Context) {
    private val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun ink(light: String, night: String) = Color.parseColor(if (dark) night else light)
    private fun systemColor(name: String, fallback: Int, minSdk: Int = 31): Int {
        if (Build.VERSION.SDK_INT < minSdk) return fallback
        val id = context.resources.getIdentifier("system_$name", "color", "android")
        return if (id == 0) fallback else context.getColor(id)
    }
    private fun tonal(family: String, day: Int, night: Int, light: String, deep: String): Int =
        systemColor("${family}_${if (dark) night else day}", ink(light, deep))
    private fun materialRole(name: String, fallback: Int): Int =
        systemColor("${name}_${if (dark) "dark" else "light"}", fallback, minSdk = 34)

    // Android 12 and 13 expose tonal palettes, while Android 14 adds resolved Material roles.
    // Reverb uses neutral2 to derive the intermediate surface tones on Android 12 and 13.
    private val neutralBase by lazy { Cam16Color.fromArgb(systemColor("neutral2_600", Color.GRAY)) }
    private fun surfaceTone(light: Float, night: Float, fallback: Int): Int =
        if (Build.VERSION.SDK_INT in 31..33) Cam16Color.toneToArgb(neutralBase.hue, neutralBase.chroma,
            if (dark) night else light) else fallback

    private val field = materialRole("surface_container_low", if (dark) tonal("neutral2", 50, 900, "#F7F2FA", "#1D1B20")
        else surfaceTone(96f, 10f, ink("#F7F2FA", "#1D1B20")))
    private val surfaceInk = materialRole("on_surface", tonal("neutral2", 900, 100, "#1D1B20", "#E6E0E9"))
    private val fieldBorder = ColorUtils.setAlphaComponent(surfaceInk, (0.14f * 255).roundToInt())

    val componentPalette = ControlPalette(
        surface = materialRole("surface", surfaceTone(98f, 6f, context.getColor(R.color.rc_background))),
        raised = materialRole("surface_container_high", surfaceTone(92f, 17f, ink("#ECE6F0", "#2B2930"))),
        content = surfaceInk,
        muted = materialRole("on_surface_variant", tonal("neutral2", 700, 200, "#49454F", "#CAC4D0")),
        accent = materialRole("primary", tonal("accent1", 600, 200, "#6750A4", "#D0BCFF")),
        onAccent = materialRole("on_primary", tonal("accent1", 0, 800, "#FFFFFF", "#381E72")),
        selection = materialRole("primary_container", tonal("accent1", 100, 700, "#EADDFF", "#4F378B")),
        outline = materialRole("outline_variant", tonal("neutral2", 200, 700, "#CAC4D0", "#49454F")),
    )
    val settingsSelectionPalette = componentPalette.copy(surface = field, raised = field,
        selection = componentPalette.accent, outline = fieldBorder)
    private val switchColors = NativeMaterialSwitchPalette(componentPalette.surface, componentPalette.content,
        componentPalette.accent, componentPalette.onAccent,
        materialRole("outline", tonal("neutral2", 500, 400, "#79747E", "#938F99")),
        materialRole("surface_container_highest", if (dark) surfaceTone(90f, 22f, ink("#E6E0E9", "#36343B"))
            else tonal("neutral2", 100, 800, "#E6E0E9", "#36343B")))
    // The disabled checked thumb uses the surface RGB at full opacity. A transparent outline tone
    // keeps that thumb visible while letting the low-opacity track blend over the actual row.
    private val disabledCheckedSwitchColors = switchColors.copy(surface = ColorUtils.setAlphaComponent(switchColors.outline, 0))
    private val buttonDensity = Density(context)
    private val buttonTypography = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
    private val fontResolver by lazy { createFontFamilyResolver(context) }
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    fun background(topBar: Boolean = false) = NoiseDrawable(componentPalette.surface,
        if (topBar) NoiseDrawable.SEED_TOP_BAR else NoiseDrawable.SEED_BACKGROUND)

    fun sectionLabel(label: Int) = NativeText(context, componentPalette,
        NativeTextStyle(19f, 26f, weight = 500)).apply {
        setText(label)
        isAccessibilityHeading = true
        setPaddingRelative(dp(16), dp(16), dp(16), dp(8))
    }

    fun settingsGroup() = NativeGroupLayout(context, cornerRadiusDp = 23f).apply {
        setPaletteImmediately(field, Color.TRANSPARENT)
    }
    fun text(value: String = "", secondary: Boolean = false, heading: Boolean = false) = NativeText(context, componentPalette,
        if (heading) NativeTextStyle(22f, 28f, weight = 600) else NativeTextStyle(15f, 22f),
        if (secondary) NativeTextRole.MUTED else NativeTextRole.CONTENT).apply { text = value; isAccessibilityHeading = heading }
    fun button(label: String, primary: Boolean = false, action: () -> Unit) = NativeMaterialButtonView(
        context, primary, buttonTypography, buttonDensity, fontResolver,
        NativeMaterialButtonStyle(12, minimumWidthDp = 48, minimumHeightDp = 48, radiusDp = 12f), onClick = action,
    ).apply { bindButton(this, true, primary, label) }
    fun bindButton(button: NativeMaterialButtonView, enabled: Boolean, primary: Boolean = false,
        label: String = button.label.getText()) {
        val palette = componentPalette
        val fill = if (!primary) Color.TRANSPARENT else if (enabled) palette.accent else palette.selection
        val text = if (!enabled) palette.muted else if (primary) palette.onAccent else palette.content
        button.bind(label, enabled, fill, text)
    }
    fun actionPair(first: NativeMaterialButtonView, second: NativeMaterialButtonView): View {
        val entries = listOf(first, second)
        val group = NativeGroupLayout(context, cornerRadiusDp = 12f).apply {
            setPaletteImmediately(componentPalette.raised, componentPalette.outline)
            entries.forEach { addRow(it, NativeGroupLayout.LayoutParams(-1, -2)) }
        }
        return object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val both = first.visibility == View.VISIBLE && second.visibility == View.VISIBLE
                val width = MeasureSpec.getSize(widthMeasureSpec)
                val horizontal = both && (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED ||
                    width >= 2 * maxOf(first.preferredWidth(false), second.preferredWidth(false)))
                group.setRowOrientation(if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL)
                for (entry in entries) {
                    val row = entry.layoutParams as NativeGroupLayout.LayoutParams
                    row.width = if (horizontal) 0 else ViewGroup.LayoutParams.MATCH_PARENT
                    row.weight = if (horizontal) 1f else 0f
                    row.dividerStart = entry === second && both && horizontal
                    row.dividerTop = entry === second && both && !horizontal
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply { addView(group, FrameLayout.LayoutParams(-1, -2)) }
    }
    fun icon(resource: Int, label: String, action: () -> Unit) = icon(context.getDrawable(resource), label, action)
    fun icon(glyph: Drawable?, label: String, action: () -> Unit) = iconButton(label, action).apply {
        setLeadingIcon(glyph?.mutate())
    }

    fun brandIcon(label: String, action: () -> Unit) = icon(brandDrawable(), label, action)

    fun brandMark() = ImageView(context).apply {
        setImageDrawable(brandDrawable().apply { setTint(componentPalette.content) })
        adjustViewBounds = true
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun brandDrawable(): Drawable =
        requireNotNull(context.getDrawable(R.drawable.ic_rc_monochrome)).mutate()

    private fun iconButton(label: String, action: () -> Unit) = NativeMaterialButtonView(
        context, false, buttonTypography, buttonDensity, fontResolver,
        NativeMaterialButtonStyle(0, verticalPaddingDp = 0, minimumWidthDp = 48, minimumHeightDp = 48,
            iconSizeDp = 24, radiusDp = 24f, showLabel = false), onClick = action,
    ).apply {
        contentDescription = label
        tooltipText = label
        filterTouchesWhenObscured = true
        bindButton(this, true, label = "")
    }
    fun toggle(label: String, changed: (Boolean) -> Unit) = toggle(text(label), changed)

    fun toggle(label: TextView, changed: (Boolean) -> Unit) = toggle(label, null, changed)

    fun toggle(label: TextView, detail: TextView?, changed: (Boolean) -> Unit) = NativeToggleRow(context,
        label, detail, NativeMaterialSwitchView(context, switchColors), onChanged = changed).apply {
        filterTouchesWhenObscured = true
    }
    fun bindToggle(row: NativeToggleRow, checked: Boolean, enabled: Boolean = true) = row.bindToggle(
        checked, enabled, context.resources.displayMetrics.density, componentPalette.content,
        if (checked && !enabled) disabledCheckedSwitchColors else switchColors,
    )
    fun checkbox(label: String) = NativeChip(context, componentPalette,
        NativeChoiceStyle(textSizeSp = 14f, outlined = false, selectedFill = false), NativeChoiceSemantics.CHECKBOX).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setSingleLine(false)
        text = label
        val indicator = context.obtainStyledAttributes(intArrayOf(android.R.attr.listChoiceIndicatorMultiple))
        try { buttonDrawable = indicator.getDrawable(0)?.mutate() } finally { indicator.recycle() }
        val palette = componentPalette
        buttonTintList = ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),
            intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(
            ColorUtils.setAlphaComponent(palette.content, 96), palette.accent, palette.muted))
    }
    fun settingsSegments(inputAllowed: () -> Boolean) =
        NativeSegmentedControl(context, settingsSelectionPalette, inputAllowed = inputAllowed)

    fun settingWithControl(label: String, control: View) = NativeSettingsRow(context, componentPalette).apply {
        bind(label)
        setAccessory(control, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private val labeledInputStyle = NativeLabeledTextFieldStyle(errorColor = ink("#A12E27", "#FFBBB0"))

    fun input() = NativeTextField(context, componentPalette)
    fun labeledInput(label: String, editor: NativeTextField) =
        NativeLabeledTextField(context, componentPalette, label, labeledInputStyle, editor)

    fun joinedInputs(vararg fields: Pair<String, NativeTextField>) = settingsGroup().apply {
        setPaletteImmediately(Color.TRANSPARENT, fieldBorder)
        val joinedStyle = labeledInputStyle.copy(outlineWidthDp = 0f, focusedOutlineWidthDp = 0f)
        fields.forEachIndexed { index, (label, editor) ->
            val input = NativeLabeledTextField(context, componentPalette, label, joinedStyle, editor)
            addRow(input, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = index > 0 })
        }
    }
}

internal object PhoneTheme {
    private const val PREFERENCES = "rc.appearance"
    private const val MODE = "theme"

    fun mode(context: Context): NativeThemeMode {
        val saved = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(MODE, null)
        return NativeThemeMode.entries.firstOrNull { it.name == saved } ?: NativeThemeMode.SYSTEM
    }

    fun select(context: Context, mode: NativeThemeMode) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(MODE, mode.name).apply()
    }

    fun wrap(context: Context): Context {
        val night = when (mode(context)) {
            NativeThemeMode.SYSTEM -> return context
            NativeThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
            NativeThemeMode.DARK -> Configuration.UI_MODE_NIGHT_YES
        }
        return context.createConfigurationContext(Configuration().apply {
            uiMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        })
    }
}
