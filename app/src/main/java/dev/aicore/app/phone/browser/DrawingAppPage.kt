package dev.aicore.app.phone.browser

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import java.io.Closeable
import java.text.NumberFormat
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeChoiceSemantics
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeRangeSlider
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.components.NativeSlider
import smallthingz.ui.components.NativeToggleRow

/** Main-thread viewer. Drafts belong to this snapshot. Only activating the action can send them. */
internal class DrawingAppPage(
    private val context: Context,
    private val style: PhoneStyle,
    spec: DrawingAppSpec,
    private val admitted: () -> Boolean,
    private val onSubmit: (Map<String, String>, (Result<String>) -> Unit) -> Closeable,
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private class BoundInput(
        val draftKey: String,
        val read: () -> String,
        val bind: (String) -> Unit,
        val acceptsDraft: (String) -> Boolean = { true },
        val validateSubmit: (String) -> Boolean = { true },
    )
    private val fields = linkedMapOf<String, BoundInput>()
    private class BoundRange(val read: () -> IntRange, val bind: (IntRange) -> Unit)
    private val ranges = linkedMapOf<DrawingAppSpec.Range, BoundRange>()
    private val owned = mutableListOf<AutoCloseable>()
    private var closed = false
    private var enabled = false
    private var generation = 0L
    private var pending: Closeable? = null
    private val result = style.text().apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = View.GONE
    }
    private val action: NativeMaterialButtonView = style.button(spec.submit, primary = true, action = ::submit)
    val view = ScrollView(context).apply {
        filterTouchesWhenObscured = true
        isSaveFromParentEnabled = false
    }

    init {
        val body = column()
        view.addView(body)
        val byGroup = spec.inputs.groupBy { it.group }
        for (group in listOf<String?>(null) + spec.groups.keys) {
            val inputs = byGroup[group] ?: continue
            if (group != null) body.addView(style.text(spec.groups.getValue(group), heading = true))
            val surface = style.settingsGroup()
            for (input in inputs) {
                val range = spec.ranges.firstOrNull { input == it.lower || input == it.upper }
                if (range == null) surface.addRow(control(input))
                else if (range !in ranges) surface.addRow(rangeControl(range))
            }
            body.addView(surface)
        }
        body.addView(action)
        body.addView(result)
        bindAction()
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private fun rangeControl(range: DrawingAppSpec.Range): View {
        val grid = range.grid
        var committed = range.initial
        val slider = NativeRangeSlider(context, style.settingsSelectionPalette, grid.min, grid.max,
            grid.step, committed.first, committed.last,
            "${range.label}, ${range.lower.label} ${range.unit}".trimEnd(),
            "${range.label}, ${range.upper.label} ${range.unit}".trimEnd(), minGap = range.minGap)
        val label = style.text()
        val format = NumberFormat.getIntegerInstance(context.resources.configuration.locales[0])
        fun readout(low: Int, high: Int) {
            label.text = "${range.label}  ${format.format(low)}–${format.format(high)}${range.unit}"
        }
        readout(committed.first, committed.last)
        slider.onRangePreview = ::readout
        slider.onRangeCommitted = { low, high -> committed = low..high }
        ranges[range] = BoundRange({ committed }) { values ->
            committed = values
            slider.setValues(values.first, values.last)
            readout(values.first, values.last)
        }
        owned.add(AutoCloseable {
            slider.onRangePreview = null
            slider.onRangeCommitted = null
            slider.isEnabled = false
        })
        return column().apply { addView(label); addView(slider) }
    }

    private fun control(input: DrawingAppSpec.Input): View = when (val field = input.field) {
        is DrawingAppSpec.Field.Text -> editor(input, field.initial, null)
        is DrawingAppSpec.Field.Numeric -> editor(input, field.initial, field)
        is DrawingAppSpec.Field.Toggle -> {
            var checked = field.initial
            lateinit var row: NativeToggleRow
            fun bind(value: Boolean) {
                checked = value
                style.bindToggle(row, value)
            }
            row = style.toggle(input.label, ::bind)
            bind(field.initial)
            owned.add(row)
            fields[input.id] = BoundInput("toggle/${input.id}", { checked.toString() },
                { bind(it == "true") }, { it == "true" || it == "false" })
            row
        }
        is DrawingAppSpec.Field.Choice -> {
            val options = field.options.map { (value, label) ->
                NativeChoice(value, label, semantics = NativeChoiceSemantics.RADIO)
            }
            var selected = field.initial
            val choice = NativeSegmentedChoice(context, style.settingsSelectionPalette,
                style.appearance.settingsSelectors.segmented.choiceStyle,
                activateOnFocusNavigation = false)
            fun bind(value: String) {
                selected = value
                choice.bind(options, value)
            }
            bind(field.initial)
            choice.onSelectionRequest = { value ->
                bind(value)
                true
            }
            owned.add(choice)
            fields[input.id] = BoundInput("choice/${input.id}", { selected }, ::bind, field.options::containsKey)
            labeled(input.label, choice)
        }
        is DrawingAppSpec.Field.Slider -> {
            val slider = NativeSlider(context, style.settingsSelectionPalette).apply {
                max = field.intervals
                progress = ((field.initial.toLong() - field.min) / field.step).toInt()
                isEnabled = field.intervals != 0
            }
            val label = style.text()
            fun updateLabel() {
                label.text = "${input.label}  ${field.value(slider.progress)}"
            }
            updateLabel()
            slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) = updateLabel()
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
            fields[input.id] = BoundInput("slider/${input.id}", { field.value(slider.progress).toString() },
                { value -> slider.progress = ((value.toLong() - field.min) / field.step).toInt() },
                { value -> field.draftValue(value) != null })
            slider.id = View.generateViewId()
            label.labelFor = slider.id
            column().apply { addView(label); addView(slider) }
        }
    }

    private fun labeled(label: String, field: View): View = column().apply {
        field.id = View.generateViewId()
        addView(style.text(label).also { it.labelFor = field.id })
        addView(field)
    }

    private fun editor(input: DrawingAppSpec.Input, initial: String, number: DrawingAppSpec.Field.Numeric?): View {
        val editor = style.input().apply {
            if (number != null) {
                // Keep signed decimal input and exponent notation usable, including pasted defaults.
                setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                    InputType.TYPE_NUMBER_FLAG_SIGNED)
            }
            filters = arrayOf(InputFilter.LengthFilter(DrawingAppSpec.MAX_TEXT))
            isSaveEnabled = false
            setText(initial)
        }
        val type = if (number == null) "text" else "number"
        fields[input.id] = BoundInput("$type/${input.id}", { editor.text.toString() }, editor::setText,
            validateSubmit = { text ->
                val valid = '\u0000' !in text && (number == null || number.accepts(text))
                if (!valid) {
                    editor.requestFocus()
                    editor.error = context.getString(R.string.rc_diag_invalid_request)
                }
                valid
            })
        return style.labeledInput(input.label, editor)
    }

    /** At most MAX_INPUTS strings, each at most MAX_TEXT UTF-16 units. No action or result is saved. */
    fun snapshotDraft(): Bundle = Bundle().apply {
        if (closed) return@apply
        for (field in fields.values) putString(field.draftKey, field.read())
        for ((range, binding) in ranges) {
            val values = binding.read()
            putString("slider/${range.lower.id}", values.first.toString())
            putString("slider/${range.upper.id}", values.last.toString())
        }
    }

    /** Caller checks the snapshot revision. Accept the whole typed field set before binding any values. */
    fun restoreDraft(draft: Bundle): Boolean {
        if (closed || draft.size() != fields.size + 2 * ranges.size) return false
        val values = fields.values.map { field ->
            val value = draft.getString(field.draftKey) ?: return false
            if (value.length > DrawingAppSpec.MAX_TEXT || !field.acceptsDraft(value)) return false
            field to value
        }
        val pairs = ranges.map { (range, binding) ->
            val low = range.grid.draftValue(draft.getString("slider/${range.lower.id}")) ?: return false
            val high = range.grid.draftValue(draft.getString("slider/${range.upper.id}")) ?: return false
            if (!range.accepts(low, high)) return false
            binding to (low..high)
        }
        for ((field, value) in values) field.bind(value)
        for ((binding, pair) in pairs) binding.bind(pair)
        return true
    }

    /** The owner must disable on admission/lease loss, including suspension of the displayed revision. */
    fun setSubmissionEnabled(value: Boolean) {
        if (closed) return
        enabled = value
        if (!value) cancel()
        bindAction()
    }

    private fun bindAction() = style.bindButton(action, enabled && !closed && pending == null, primary = true)

    private fun submit() {
        if (closed || !enabled || pending != null || !view.isShown || !view.hasWindowFocus() || !admitted()) return
        val values = linkedMapOf<String, String>()
        for ((id, field) in fields) {
            val value = field.read()
            if (!field.validateSubmit(value)) return
            values[id] = value
        }
        for ((range, binding) in ranges) {
            val pair = binding.read()
            values[range.lower.id] = pair.first.toString()
            values[range.upper.id] = pair.last.toString()
        }
        val ticket = ++generation
        result.visibility = View.GONE
        try {
            val request = onSubmit(values) { outcome ->
                main.post {
                    if (ticket == generation && !closed) {
                        pending = null
                        if (enabled && admitted()) showResult(outcome)
                        bindAction()
                    }
                }
            }
            if (ticket == generation) pending = request else request.close()
        } catch (e: Exception) {
            if (ticket == generation) showResult(Result.failure(e))
        }
        bindAction()
    }

    private fun showResult(outcome: Result<String>) {
        result.text = outcome.getOrElse { context.getString(R.string.rc_diag_request_failed) }
        result.visibility = View.VISIBLE
    }

    private fun cancel() {
        generation++
        val request = pending
        pending = null
        request?.close()
    }

    override fun close() {
        if (closed) return
        closed = true
        cancel()
        action.close()
        owned.forEach { it.close() }
    }
}
