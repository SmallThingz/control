package dev.aicore.app.phone

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import dev.aicore.app.R
import smallthingz.ui.components.NativeDiscreteSliderView
import smallthingz.ui.components.NativeDividerLayout
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.geometry.Offset
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.phase.NativeNestedPointerRoot
import smallthingz.ui.input.phase.NativeViewPointerHitLayout
import smallthingz.ui.input.phase.NativeWindowPointerCoordinates
import smallthingz.ui.reverb.ReverbEnvironment
import java.text.NumberFormat
import kotlin.math.abs
import kotlin.math.roundToInt

/** The discrete slider used by Reverb Settings, with its own retained pointer nodes. */
internal class PhoneHistoryLimitSetting(
    context: Context,
    private val environment: ReverbEnvironment,
    private val inputAllowed: () -> Boolean,
    private val onChange: (Int) -> Unit,
) : AutoCloseable {
    private val label = context.getString(R.string.rc_settings_tool_history_limit)
    private val numbers = NumberFormat.getIntegerInstance(context.resources.configuration.locales[0])
    private var displayed = PhoneHistoryLimit.DEFAULT
    private var editable: Boolean? = null
    private var closed = false
    private val slider = NativeDiscreteSliderView(context, PhoneHistoryLimit.step(displayed),
        PhoneHistoryLimit.LAST_STEP, false, environment.textDensity.density, environment.appearance.discreteSlider,
        environment.palette, label, { abs(it.delta.y) > abs(it.delta.x) }) { step ->
        if (canEdit()) onChange(PhoneHistoryLimit.capacity(step))
    }
    private val target = slider.pointerView
    private val geometry = NativeWindowPointerCoordinates { slider.parent as View }
    private val hit = object : NativeViewPointerHitLayout {
        override val placed get() = target.isShown && target.isLaidOut && target.isEnabled
        override val size get() = Size(target.width.toFloat(), target.height.toFloat())
        override val minimumTouchTarget get() = Size(slider.width.toFloat(), slider.height.toFloat())
        override val childrenInHitOrder = emptyList<NativeViewPointerHitLayout>()
        override val nodes get() = slider.pointerNodes
        override fun screenToLocal(screen: Offset) = geometry.coordinates(target).local(screen)
        override fun withinLayerBounds(local: Offset) = true
    }
    private val pointerRoot = NativeNestedPointerRoot(context, geometry, hit).apply {
        filterTouchesWhenObscured = true
        addView(slider, FrameLayout.LayoutParams(-1, -2))
    }
    val row = NativeSettingsRow(context, environment.palette.settingsControls).apply {
        setDetailContent(pointerRoot)
    }

    /** Both controls occupy the request section's final slot, inside its single painted surface. */
    fun below(previousRow: View): View = NativeDividerLayout(row.context).apply {
        orientation = LinearLayout.VERTICAL
        setDividerColor(environment.appearance.groupSurfaces.settingsGroup.borderColor(environment.palette))
        addView(previousRow, NativeGroupLayout.LayoutParams(-1, -2))
        addView(row, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = true })
    }

    init {
        target.tag = "tool-history-limit-step"
        target.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        slider.tag = "tool-history-limit-slider"
        slider.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        slider.contentDescription = label
        // Reverb exposes slider positions 0..8. Describe and accept the actual entry counts.
        slider.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.SeekBar::class.java.name
                info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,
                    PhoneHistoryLimit.MIN.toFloat(), PhoneHistoryLimit.MAX.toFloat(), displayed.toFloat())
                AccessibilityNodeInfoCompat.wrap(info).stateDescription = numbers.format(displayed)
                if (!host.isEnabled) return
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
                if (PhoneHistoryLimit.step(displayed) < PhoneHistoryLimit.LAST_STEP) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                if (PhoneHistoryLimit.step(displayed) > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id) {
                    if (!canEdit() || args == null) return false
                    val requested = args.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN)
                    if (!requested.isFinite()) return false
                    val count = requested.roundToInt().coerceIn(PhoneHistoryLimit.MIN, PhoneHistoryLimit.MAX)
                    val step = PhoneHistoryLimit.step(count)
                    // An import may lie between stops. Selecting that nearest stop is still an edit.
                    if (step == PhoneHistoryLimit.step(displayed) && PhoneHistoryLimit.capacity(step) != displayed) {
                        onChange(PhoneHistoryLimit.capacity(step))
                        return true
                    }
                    return target.performAccessibilityAction(action, Bundle().apply {
                        putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, step.toFloat())
                    })
                }
                if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                    return canEdit() && target.performAccessibilityAction(action, args)
                }
                return super.performAccessibilityAction(host, action, args)
            }
        }
    }

    private fun canEdit(): Boolean =
        !closed && editable == true && row.isAttachedToWindow && row.isShown && inputAllowed()

    fun bind(capacity: Int, enabled: Boolean) {
        if (closed || (displayed == capacity && editable == enabled)) return
        displayed = capacity
        editable = enabled
        row.bind(title = label, value = numbers.format(capacity))
        row.isEnabled = enabled
        slider.isEnabled = enabled
        slider.bind(PhoneHistoryLimit.step(capacity), enabled, environment.textDensity.density,
            environment.appearance.discreteSlider, environment.palette)
    }

    override fun close() {
        if (closed) return
        closed = true
        pointerRoot.cancelPointerInput()
        slider.close()
    }
}
