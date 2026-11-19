package dev.aicore.app.phone

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import smallthingz.ui.components.*
import smallthingz.ui.controls.ControlPalette
import kotlin.math.roundToInt

internal class PhoneStyle(private val context: Context) {
    private val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private fun ink(light: String, night: String) = Color.parseColor(if (dark) night else light)
    val componentPalette = ControlPalette(
        surface = ink("#F5F7F5", "#131916"), raised = ink("#FFFFFF", "#1D2521"),
        content = ink("#18241E", "#E6EEE8"), muted = ink("#495D50", "#B5C8BC"),
        accent = ink("#156247", "#92D7B4"), onAccent = ink("#FFFFFF", "#092D1D"),
        selection = ink("#CFEDDC", "#254A38"), outline = ink("#B7C9BD", "#56675C"),
    )
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    fun text(value: String = "", secondary: Boolean = false, heading: Boolean = false) = NativeText(context, componentPalette,
        if (heading) NativeTextStyle(22f, 28f, weight = 600) else NativeTextStyle(15f, 22f),
        if (secondary) NativeTextRole.MUTED else NativeTextRole.CONTENT).apply { text = value; isAccessibilityHeading = heading }
    fun button(label: String, primary: Boolean, outlined: Boolean) = NativeButton(context, componentPalette, NativeButtonStyle(
        tone = if (primary) NativeButtonTone.FILLED else if (outlined) NativeButtonTone.OUTLINED else NativeButtonTone.TEXT,
        radiusDp = 12f, minHeightDp = 48f)).apply { text = label; isSingleLine = false }
    fun icon(resource: Int, label: String) = NativeIconButton(context, componentPalette, NativeIconButtonStyle(minSizeDp = 48f)).apply {
        setImageResource(resource); contentDescription = label; tooltipText = label
    }
    fun input() = NativeTextField(context, componentPalette)
    fun labeledInput(label: String, editor: NativeTextField) = NativeLabeledTextField(context, componentPalette, label,
        NativeLabeledTextFieldStyle(errorColor = ink("#A12E27", "#FFBBB0")), editor)
}
