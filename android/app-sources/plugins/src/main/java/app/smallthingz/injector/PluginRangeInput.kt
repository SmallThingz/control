package app.smallthingz.injector

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import java.text.NumberFormat
import smallthingz.ui.components.NativeRangeSlider
import smallthingz.ui.components.NativeSliderStyle
import smallthingz.ui.injector.InjectLabeledSliderLayout
import smallthingz.ui.injector.InjectLabeledSliderRecipe

internal class PluginRangeInput(
    context: Context,
    ui: InjectorAppearance,
    range: PluginInputRange,
    lowerInput: PluginInput,
    upperInput: PluginInput,
    lower: Int,
    upper: Int,
    onCommit: (Map<String, Any>) -> Unit,
) : AutoCloseable {
    private val numberFormat = NumberFormat.getIntegerInstance(context.resources.configuration.locales[0])
    private val rangeLabel = range.label
    private val unit = range.unit
    private val min = checkNotNull(lowerInput.min).toInt()
    private val max = checkNotNull(lowerInput.max).toInt()
    private val step = checkNotNull(lowerInput.step)
    private val intervals = (max.toLong() - min) / step
    private val slider = NativeRangeSlider(
        context = context,
        palette = ui.scheme.settingsControls,
        min = min,
        max = max,
        step = step,
        lower = lower,
        upper = upper,
        lowerLabel = endpointLabel(lowerInput.label),
        upperLabel = endpointLabel(upperInput.label),
        style = NativeSliderStyle(
            steps = if (intervals <= 20) (intervals - 1).coerceAtLeast(0).toInt() else 0,
            tickSizeDp = if (intervals <= 20) 4f else 0f,
        ),
        minGap = range.minGap,
    )

    private var touching = false
    private var editingKey: Int? = null
    private var deferredValues: Pair<Int, Int>? = null

    private val content = object : InjectLabeledSliderLayout(
        context, ui, range.label, slider, readoutSemanticsTarget = null,
    ) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touching = true
            val handled = super.dispatchTouchEvent(event)
            if (!handled || event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                touching = false
                bindDeferredValues()
            }
            return handled
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            val handled = super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_DOWN && handled) editingKey = event.keyCode
            if (event.action == KeyEvent.ACTION_UP && editingKey == event.keyCode) {
                editingKey = null
                bindDeferredValues()
            }
            return handled
        }

        override fun clearChildFocus(child: View) {
            super.clearChildFocus(child)
            editingKey = null
            bindDeferredValues()
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus) finishInteraction()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            finishInteraction()
        }
    }
    val view: View get() = content

    private var closed = false

    init {
        refreshReadout(slider.lower, slider.upper)
        slider.onRangePreview = ::refreshReadout
        slider.onRangeCommitted = { lowerValue, upperValue ->
            deferredValues = null
            refreshReadout(lowerValue, upperValue)
            onCommit(mapOf(lowerInput.id to lowerValue, upperInput.id to upperValue))
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (closed || slider.isEnabled == enabled) return
        if (!enabled) {
            slider.cancelInteraction()
            finishInteraction()
        }
        slider.isEnabled = enabled
        refreshReadout(slider.lower, slider.upper)
    }

    fun setValues(lower: Int, upper: Int) {
        if (closed) return
        deferredValues = lower to upper
        bindDeferredValues()
    }

    private fun finishInteraction() {
        touching = false
        editingKey = null
        bindDeferredValues()
    }

    private fun bindDeferredValues() {
        if (touching || editingKey != null) return
        val (lower, upper) = deferredValues ?: return
        deferredValues = null
        slider.setValues(lower, upper)
        refreshReadout(slider.lower, slider.upper)
    }

    override fun close() {
        if (closed) return
        setEnabled(false)
        closed = true
        slider.onRangePreview = null
        slider.onRangeCommitted = null
    }

    private fun refreshReadout(lower: Int, upper: Int) {
        val text = numberFormat.format(lower) + "\u2013" + numberFormat.format(upper) + unit
        content.bindReadout(text)
    }

    private fun endpointLabel(label: String) = InjectLabeledSliderRecipe.endpointLabel(rangeLabel, label, unit)
}
