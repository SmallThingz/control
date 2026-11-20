package dev.aicore.app.phone

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import smallthingz.ui.components.*
import smallthingz.ui.controls.ControlPalette
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.FontWeight
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp
import kotlin.math.roundToInt

internal class PhoneStyle(private val context: Context) {
    private val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun ink(light: String, night: String) = Color.parseColor(if (dark) night else light)
    val componentPalette = ControlPalette(
        surface = ink("#F5F7F5", "#131916"), raised = ink("#FFFFFF", "#1D2521"),
        content = ink("#18241E", "#E6EEE8"), muted = ink("#495D50", "#B5C8BC"),
        accent = ink("#156247", "#92D7B4"), onAccent = ink("#FFFFFF", "#092D1D"),
        selection = ink("#CFEDDC", "#254A38"), outline = ink("#D4DED7", "#3A4941"),
    )
    private val buttonDensity = Density(context)
    private val buttonTypography = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
    private val fontResolver by lazy { createFontFamilyResolver(context) }
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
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
    fun icon(glyph: Drawable?, label: String, action: () -> Unit) = NativeMaterialButtonView(
        context, false, buttonTypography, buttonDensity, fontResolver,
        NativeMaterialButtonStyle(0, verticalPaddingDp = 0, minimumWidthDp = 48, minimumHeightDp = 48,
            iconSizeDp = 24, radiusDp = 24f, showLabel = false), onClick = action,
    ).apply {
        contentDescription = label
        tooltipText = label
        setLeadingIcon(glyph?.mutate())
        bindButton(this, true, label = "")
    }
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
    fun input() = NativeTextField(context, componentPalette)
    fun labeledInput(label: String, editor: NativeTextField) = NativeLabeledTextField(context, componentPalette, label,
        NativeLabeledTextFieldStyle(errorColor = ink("#A12E27", "#FFBBB0")), editor)
}
