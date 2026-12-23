package app.smallthingz.injector

import android.graphics.Rect
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.SeekBar
import androidx.core.widget.doAfterTextChanged
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import kotlin.math.roundToInt
import smallthingz.ui.common.ToggleRow
import smallthingz.ui.common.ToggleState
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeDividerLayout
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSlider
import smallthingz.ui.components.NativeSliderStyle
import smallthingz.ui.injector.InjectLabeledSliderLayout
import smallthingz.ui.text.NativeTypographyRole.BODY_LARGE
import smallthingz.ui.text.NativeTypographyRole.BODY_SMALL
import smallthingz.ui.text.NativeTypographyRole.LABEL_LARGE
import smallthingz.ui.text.style.TextOverflow

/** Controls retain focus/drafts across receipts; only committed user edits reach the model. */
internal class InlinePluginEditor(
    context: android.content.Context,
    private val ui: InjectorAppearance,
    plugin: InstalledPlugin,
    saved: Map<String, Any>,
    private val values: MutableMap<String, Any?>,
    private val rawDrafts: MutableMap<String, String>,
    rootAuthorized: () -> Boolean,
    showPresentation: Boolean = true,
    embedded: Boolean = false,
    private val onDraftChanged: () -> Unit = {},
    private val onSave: (Map<String, Any>) -> Unit,
) : AutoCloseable {
    private var cpuPanel: CpuPanel? = null
    private val cpuEnableTransition = CpuMonitorEnableTransition(plugin.enabled)
    private var monitorRequested = false
    private val sampleCollapsed = embedded && plugin.manifest.ui?.monitor == "cpu"
    private var monitorVisible = false
    private var monitorRunning = false
    val view: LinearLayout = object : LinearLayout(context) {
        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            monitorVisible = isVisible
            updateMonitor()
            if (isVisible && monitorRunning) {
                cpuPanel?.retryIfFailed()
                cpuPanel?.showLatest()
            }
        }

        override fun onDetachedFromWindow() {
            monitorVisible = false
            updateMonitor()
            super.onDetachedFromWindow()
        }
    }.apply { orientation = LinearLayout.VERTICAL }
    private val owned = mutableListOf<AutoCloseable>()
    private val drafts = mutableListOf<InputDraft>()
    private var deviceRows: CpuDevicePolicyRows? = null
    private val policyRows = mutableListOf<CpuPolicyControls>()
    private val rangeChecks = mutableListOf<() -> Boolean>()
    private val bindRanges = mutableListOf<(Map<String, Any>) -> Unit>()
    private val rangePairs = plugin.manifest.ui?.ranges.orEmpty().map { it.lower to it.upper }
    private val inputSchema = plugin.manifest.ui
    private var savedValues = saved
    private val submitted = mutableMapOf<String, Any>()
    private val pending = mutableMapOf<String, Runnable>()
    val hasPendingValidatedEdits: Boolean get() = pending.isNotEmpty()
    private val fallbackErrors = linkedMapOf<String, String>()
    private val error = ui.paragraph("", BODY_SMALL, ui.scheme.error).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var available = true
    private var closed = false

    init {
        val density = view.resources.displayMetrics.density
        val schema = requireNotNull(plugin.manifest.ui)
        val presentation = plugin.manifest.presentation
        val cpuChoiceIds = if (schema.monitor == "cpu") schema.groups
            .filter { it.cpuMembers.isNotEmpty() }
            .flatMap { listOf(it.id + "_governor", it.id + "_max_khz") }.toSet() else emptySet()
        if (schema.monitor == "cpu") {
            val device = if (schema.cpuPolicies) CpuDevicePolicyRows(context, ui) { input, value ->
                recordDraft(input.id, value)
                changed(input, value)
            } else null
            deviceRows = device
            val panel = CpuPanel(context, ui, plugin, rootAuthorized) { supported ->
                policyRows.forEach { it.setSupportedChoices(supported) }
                device?.update(CpuPolicyProjection.effectiveSchema(plugin), supported, savedValues + values, available)
            }
            cpuPanel = panel
            owned += panel
            view.addView(panel.view, panelItem(density, 12))
            device?.let { owned += it; view.addView(it.view, panelItem(density, 8)) }
        }
        val initial = saved.mapValues { (id, value) -> values[id] ?: value }
        val rangesByInput = schema.ranges.flatMap { range -> listOf(range.lower to range, range.upper to range) }.toMap()
        val consumedRanges = mutableSetOf<String>()
        // A headline replaces slider readouts. Other controls already display their selected values.
        val hero = presentation?.takeIf { spec ->
            showPresentation && spec.headline != null && spec.headline.inputIds.isNotEmpty() &&
                spec.headline.inputIds.none(rangesByInput::containsKey) && spec.headline.inputIds.all { id ->
                schema.inputs.any { it.id == id && it.type == PluginInputType.SLIDER &&
                    checkNotNull(it.max).toLong() - checkNotNull(it.min).toLong() <= Int.MAX_VALUE }
            }
        }?.let { PluginPresentation(view.context, ui,
            it.copy(icon = resolvedPluginIcon(plugin.manifest.id, it.icon)), schema.inputs, initial) }
        hero?.let { view.addView(it.view, panelItem(density, 12)) }
        val standaloneChoice = schema.inputs.singleOrNull()?.let { input ->
            input.type == PluginInputType.CHOICE && !usesChoiceDropdown(input, input.id in cpuChoiceIds)
        } == true
        val grouped = schema.inputs.groupBy { it.group }
        var group: ViewGroup? = null
        var rowCount = 0
        for ((id, label) in listOf(null to null) + schema.groups.map { it.id to it.label }) {
            val inputs = grouped[id] ?: continue
            val visibleLabels = inputs.map { rangesByInput[it.id]?.label ?: it.label }.distinct()
            val heading = label != null && showPluginInputGroup(label, inputs) &&
                visibleLabels.any { !it.trim().equals(label.trim(), ignoreCase = true) }
            val headingView = if (heading) ui.sectionTitle(requireNotNull(label)).apply {
                if (embedded) setPaddingRelative((14 * density).roundToInt(), 0, (14 * density).roundToInt(), 0)
            }.also { view.addView(it, panelItem(density, 8)) } else null
            if (!standaloneChoice && (group == null || heading)) {
                group = (if (embedded) NativeDividerLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setDividerColor(ui.scheme.border)
                } else ui.group()).also { view.addView(it, panelItem(density, if (embedded) 0 else 12)) }
                rowCount = 0
            }
            fun addInputRow(row: View) {
                if (standaloneChoice) {
                    view.addView(row, panelItem(density))
                    return
                }
                val inputGroup = requireNotNull(group)
                val params = NativeGroupLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { dividerTop = rowCount > 0 }
                if (inputGroup is NativeGroupLayout) inputGroup.addRow(row, params) else inputGroup.addView(row, params)
                rowCount++
            }
            val policyInputs = inputs.filter { it.type == PluginInputType.CHOICE && it.id in cpuChoiceIds }
            val policyRow = if (policyInputs.isNotEmpty()) {
                CpuPolicyControls(context, ui, headingView.takeIf { policyInputs.size == inputs.size }).also {
                    policyRows += it
                    owned += it
                }
            } else null
            inputs.forEach { input ->
                val range = rangesByInput[input.id]
                if (range != null) {
                    if (!consumedRanges.add(range.id)) return@forEach
                    val lowerInput = schema.inputs.first { it.id == range.lower }
                    val upperInput = schema.inputs.first { it.id == range.upper }
                    var lowerValue: Any? = initial.getValue(range.lower)
                    var upperValue: Any? = initial.getValue(range.upper)
                    val checkRange = { validateRange(range, lowerInput, upperInput, lowerValue, upperValue) }
                    rangeChecks += checkRange
                    // Rendering may normalize the track; the original model drafts and errors stay intact.
                    val rangeInput = PluginRangeInput(view.context, ui, range, lowerInput, upperInput,
                        runCatching { lowerInput.validate(lowerValue) as Int }.getOrDefault(lowerInput.default as Int),
                        runCatching { upperInput.validate(upperValue) as Int }.getOrDefault(upperInput.default as Int)) { edits ->
                        lowerValue = edits.getValue(range.lower)
                        upperValue = edits.getValue(range.upper)
                        edits.forEach { (id, value) -> recordDraft(id, value) }
                        val lower = validate(lowerInput, lowerValue)
                        val upper = validate(upperInput, upperValue)
                        val validRange = checkRange()
                        if (lower != null && upper != null && validRange)
                            commit(mapOf(range.lower to lower, range.upper to upper))
                    }
                    owned += rangeInput
                    bindRanges += { saved ->
                        val lower = values[range.lower] ?: saved.getValue(range.lower)
                        val upper = values[range.upper] ?: saved.getValue(range.upper)
                        if (lower != lowerValue || upper != upperValue) {
                            lowerValue = lower
                            upperValue = upper
                            val checkedLower = validate(lowerInput, lower) ?: lowerInput.default
                            val checkedUpper = validate(upperInput, upper) ?: upperInput.default
                            rangeInput.setValues(checkedLower as Int, checkedUpper as Int)
                            checkRange()
                        }
                    }
                    drafts += InputDraft(lowerInput, rangeInput.view, { lowerValue }, setEnabled = rangeInput::setEnabled)
                    drafts += InputDraft(upperInput, rangeInput.view, { upperValue }, setEnabled = {})
                    addInputRow(rangeInput.view)
                    validate(lowerInput, lowerValue)
                    validate(upperInput, upperValue)
                    checkRange()
                    return@forEach
                }
                val policy = policyRow.takeIf { input in policyInputs }
                val draft = inputDraft(ui, view, input, initial.getValue(input.id),
                    presentation?.sliderUnits?.get(input.id).orEmpty(), { value ->
                        recordDraft(input.id, value)
                        hero?.update(input, value)
                        changed(input, value)
                    }, owned, rawDrafts, showValue = hero?.observes(input) != true,
                    onPreview = { value -> hero?.update(input, value) },
                    cpuPolicy = policy, standaloneChoice = standaloneChoice, rootAuthorized = rootAuthorized,
                    savedValueForRawCleanup = { savedValues[input.id].takeUnless { input.id in submitted } })
                drafts += draft
                hero?.update(input, draft.read())
                if (policy != null) {
                    if (policy.parent == null) addInputRow(policy)
                } else addInputRow(draft.view)
                // Restored invalid drafts retain their error, without submitting anything on render.
                if (values.containsKey(input.id) || rawDrafts.containsKey(input.id)) validate(input, draft.read())
            }
        }
        if (embedded) error.setPaddingRelative((14 * density).roundToInt(), 0, (14 * density).roundToInt(), 0)
        view.addView(error, panelItem(density, 8))
    }

    private fun validate(input: PluginInput, value: Any?): Any? = try {
        input.validate(value).also {
            drafts.firstOrNull { it.input.id == input.id }?.showError?.invoke(null)
            fallbackErrors.remove(input.id)
            renderFallbackErrors()
        }
    } catch (failure: PluginInputValidationException) {
        val message = failure.message?.removePrefix("${input.label}: ") ?: "Check this value."
        val field = drafts.firstOrNull { it.input.id == input.id }
        if (field?.showError != null) field.showError.invoke(message)
        else fallbackErrors[input.id] = message
        renderFallbackErrors()
        null
    }

    private fun validateRange(range: PluginInputRange, lowerInput: PluginInput, upperInput: PluginInput,
        lowerValue: Any?, upperValue: Any?): Boolean {
        val key = "range:${range.id}"
        val lower = runCatching { lowerInput.validate(lowerValue) as Int }.getOrNull()
        val upper = runCatching { upperInput.validate(upperValue) as Int }.getOrNull()
        // Endpoint errors already have their own owner; do not add a derived range error.
        val valid = lower != null && upper != null && upper.toLong() - lower >= range.minGap
        if (lower != null && upper != null && !valid) {
            fallbackErrors[key] = if (range.minGap == 0) "Lower value must not exceed upper value."
                else "Keep at least ${NumberFormat.getIntegerInstance(view.resources.configuration.locales[0]).format(range.minGap)}${range.unit} between limits."
        } else fallbackErrors.remove(key)
        renderFallbackErrors()
        return valid
    }

    private fun renderFallbackErrors() {
        error.setText(fallbackErrors.values.distinct().joinToString("\n"))
        error.visibility = if (fallbackErrors.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun recordDraft(id: String, value: Any?) {
        onDraftChanged()
        if (value == CpuPolicyProjection.savedChoice(inputSchema, savedValues, id) && id !in submitted) values.remove(id)
        else values[id] = value
    }

    private fun changed(input: PluginInput, value: Any?) {
        pending.remove(input.id)?.let(view::removeCallbacks)
        val checked = validate(input, value) ?: return
        if (input.type == PluginInputType.TEXT || input.type == PluginInputType.NUMBER) {
            val commit = Runnable { pending.remove(input.id); commit(input.id, checked) }
            pending[input.id] = commit
            view.postDelayed(commit, 600)
        } else commit(input.id, checked)
    }

    private fun commit(id: String, value: Any) = commit(mapOf(id to value))

    private fun commit(edits: Map<String, Any>) {
        if (closed || !available || edits.all { (id, value) -> value == (submitted[id] ?: CpuPolicyProjection.savedChoice(inputSchema, savedValues, id)) }) return
        submitted.putAll(edits)
        onSave(edits)
    }

    fun flush() {
        val edits = pending.values.toList()
        pending.clear()
        edits.forEach { view.removeCallbacks(it); it.run() }
    }

    fun submit(onValid: (Map<String, Any>) -> Unit) {
        if (!available) return
        error.visibility = View.GONE
        val edits = linkedMapOf<String, Any>()
        val validated = linkedMapOf<String, Any>()
        var invalid = false
        drafts.forEach { draft ->
            val checked = validate(draft.input, draft.read())
            if (checked == null) invalid = true else {
                validated[draft.input.id] = checked
                if (checked != savedValues[draft.input.id] && draft.acceptsChoice?.invoke(checked) != false)
                    edits[draft.input.id] = checked
            }
        }
        rangeChecks.forEach { if (!it()) invalid = true }
        if (!invalid) {
            rangePairs.forEach { (lower, upper) ->
                if (lower in edits || upper in edits) {
                    edits[lower] = validated.getValue(lower)
                    edits[upper] = validated.getValue(upper)
                }
            }
            pending.values.forEach(view::removeCallbacks); pending.clear()
            onValid(edits)
        }
    }

    fun bind(available: Boolean, saved: Map<String, Any>?, failed: Boolean) {
        this.available = available
        if (saved != null) {
            submitted.entries.removeAll { (id, value) ->
                id !in values || saved[id] != savedValues[id] && CpuPolicyProjection.savedChoice(inputSchema, saved, id) == value
            }
            savedValues = saved
            val retired = pending.keys.filter { it !in values && it !in rawDrafts }
            retired.forEach { pending.remove(it)?.let(view::removeCallbacks) }
        }
        deviceRows?.bind(savedValues + values, available)
        if (failed) submitted.clear() // A future deliberate edit may retry; rendering never submits.
        drafts.forEach { draft ->
            draft.setEnabled(available)
            val id = draft.input.id
            if (id !in rawDrafts) saved?.get(id)?.let { value ->
                draft.bindValue?.invoke(values[id] ?: value)
                if (id !in values && id in fallbackErrors) validate(draft.input, value)
            }
        }
        if (saved != null) bindRanges.forEach { it(saved) }
    }

    fun bindMonitorExecution(enabled: Boolean, receipt: PluginReceipt?) {
        val panel = cpuPanel ?: return
        if (cpuEnableTransition.update(enabled, receipt) && monitorRunning) panel.restart()
    }

    fun setMonitorActive(active: Boolean) {
        monitorRequested = active
        updateMonitor()
    }

    private fun updateMonitor() {
        val panel = cpuPanel ?: return
        val running = cpuSamplingRequested(monitorRequested, monitorVisible, sampleCollapsed, closed)
        if (running == monitorRunning) return
        monitorRunning = running
        panel.setActive(running)
    }

    override fun close() {
        if (closed) return
        setMonitorActive(false)
        flush()
        closed = true
        pending.values.forEach(view::removeCallbacks); pending.clear()
        owned.asReversed().forEach { it.close() }
    }
}

private class InputDraft(
    val input: PluginInput,
    val view: View,
    val read: () -> Any?,
    val focusTarget: View = view,
    val showError: ((String?) -> Unit)? = null,
    val setEnabled: (Boolean) -> Unit = { view.isEnabled = it },
    val acceptsChoice: ((Any) -> Boolean)? = null,
    val bindValue: ((Any) -> Unit)? = null,
)

private fun usesChoiceDropdown(input: PluginInput, cpuChoice: Boolean) =
    cpuChoice || input.choiceLayout == "auto" && input.options.size > 5

private fun inputDraft(
    ui: InjectorAppearance,
    column: LinearLayout,
    input: PluginInput,
    initial: Any,
    unit: String,
    onValueChanged: ((Any?) -> Unit)?,
    owned: MutableList<AutoCloseable>,
    rawDrafts: MutableMap<String, String>? = null,
    showValue: Boolean = true,
    onPreview: ((Any?) -> Unit)? = null,
    cpuPolicy: CpuPolicyControls? = null,
    standaloneChoice: Boolean = false,
    rootAuthorized: () -> Boolean = { false },
    savedValueForRawCleanup: () -> Any?,
): InputDraft {
    val context = column.context
    val density = column.resources.displayMetrics.density
    val palette = ui.scheme
    return when (input.type) {
        PluginInputType.APPLICATIONS -> {
            val picker = PluginApplicationInput(context, ui, input.label, requireNotNull(input.applicationFilter),
                initial as String, rootAuthorized) { onValueChanged?.invoke(it) }
            owned += picker
            InputDraft(input, picker.view, { picker.value }, setEnabled = picker::setEnabled,
                bindValue = { picker.bindValue(it as String) })
        }
        PluginInputType.ACTIVITIES -> {
            val picker = PluginActivityInput(context, ui, input.label, initial as String) { onValueChanged?.invoke(it) }
            owned += picker
            InputDraft(input, picker.view, { picker.value }, setEnabled = picker::setEnabled,
                bindValue = { picker.bindValue(it as String) })
        }
        PluginInputType.TEXT, PluginInputType.NUMBER -> editableDraft(ui, column, input, initial, unit, onValueChanged, rawDrafts, savedValueForRawCleanup)
        PluginInputType.TOGGLE -> {
            var checked = initial as Boolean
            var enabled = true
            lateinit var row: ToggleRow
            fun render() = row.bind(ToggleState(input.label, checked, enabled), ui.controlTheme)
            row = ToggleRow(context, ToggleState(input.label, checked, enabled), ui.controlTheme) {
                checked = it
                render()
                onValueChanged?.invoke(checked)
            }
            owned += row
            InputDraft(input, row.view, { checked }, setEnabled = {
                if (enabled != it) {
                    enabled = it
                    render()
                }
            }, bindValue = {
                if (checked != it) {
                    checked = it as Boolean
                    render()
                }
            })
        }
        PluginInputType.SLIDER -> sliderDraft(ui, column, input, initial as Int, unit, onValueChanged, rawDrafts, showValue, onPreview, savedValueForRawCleanup)
        PluginInputType.CHOICE -> if (usesChoiceDropdown(input, cpuPolicy != null)) {
            val choice = if (cpuPolicy == null) {
                PluginChoiceInput(context, ui, input, initial, onValueChanged).also { owned += it }
            } else {
                cpuPolicy.addChoice(input, initial) { onValueChanged?.invoke(it) }
            }
            InputDraft(input, choice.fieldView, { choice.value }, focusTarget = choice.view,
                setEnabled = cpuPolicy?.let { it::setAvailable } ?: choice::setEnabled,
                acceptsChoice = if (cpuPolicy != null) choice::accepts else null, bindValue = {
                    choice.bindValue(it)
                    cpuPolicy?.refreshSelection()
                })
        } else {
            val content = inputBlock(column)
            val label = (if (standaloneChoice) ui.sectionTitle(input.label) else ui.inputLabel(input.label))
                .apply { id = View.generateViewId() }
            var selected = initial
            var enabled = true
            val choices = ui.defaults.settingsSelectors.createSegmentedControl(context, palette.settingsControls).apply {
                id = View.generateViewId()
                label.labelFor = id
            }
            fun render() {
                val options = input.options.mapIndexed { index, option ->
                    NativeChoice(index.toString(), option.label, enabled = enabled,
                        contentDescription = option.label)
                }
                val selectedId = input.options.indexOfFirst { it.value == selected }.toString()
                choices.bind(options, selectedId, palette.settingsControls)
                choices.isEnabled = enabled
            }
            fun bindValue(value: Any) {
                if (selected == value) return
                selected = value
                render()
            }
            choices.onSelectionRequest = { optionId ->
                val option = optionId.toIntOrNull()?.let(input.options::getOrNull)
                if (!enabled || option == null) false else {
                    // The shared control requests selection. The owner binds the selected option.
                    bindValue(option.value)
                    onValueChanged?.invoke(option.value)
                    true
                }
            }
            render()
            content.addView(label, panelItem(density, 4))
            content.addView(choices, panelItem(density))
            owned += choices
            InputDraft(input, content, { selected }, setEnabled = {
                if (enabled != it) {
                    enabled = it
                    render()
                }
            }, bindValue = ::bindValue)
        }
    }
}

private fun sliderDraft(
    ui: InjectorAppearance,
    column: LinearLayout,
    input: PluginInput,
    initial: Int,
    unit: String,
    onValueChanged: ((Any?) -> Unit)?,
    rawDrafts: MutableMap<String, String>? = null,
    showValue: Boolean = true,
    onPreview: ((Any?) -> Unit)? = null,
    savedValueForRawCleanup: () -> Any?,
): InputDraft {
    val min = checkNotNull(input.min).toInt()
    val step = checkNotNull(input.step)
    val intervals = (checkNotNull(input.max).toLong() - min) / step
    val max = min + intervals * step
    // Android's native progress geometry requires the range length to fit in an Int.
    if (max - min > Int.MAX_VALUE) return editableDraft(ui, column, input, initial, unit, onValueChanged, rawDrafts, savedValueForRawCleanup)
    val context = column.context
    val numberFormat = NumberFormat.getIntegerInstance(column.resources.configuration.locales[0])
    val palette = ui.scheme
    val twoValues = intervals == 1L && step > 1
    var value = initial
    var deferredBinding = false
    fun logicalValue(progress: Int) = if (twoValues) min + progress * step else progress
    fun nativeValue(logical: Int) = if (twoValues) (logical - min) / step else logical
    val slider = NativeSlider(context, palette.settingsControls,
        NativeSliderStyle(steps = (intervals - 1).coerceAtLeast(0).toInt(),
            tickSizeDp = if (intervals <= 20) 4f else 0f)).apply {
        val lower = if (twoValues) 0 else min
        val upper = if (twoValues) 1 else max.toInt()
        if (upper < this.min) this.min = lower
        this.max = upper
        this.min = lower
        progress = nativeValue(value)
    }
    val content = InjectLabeledSliderLayout(context, ui, input.label, slider, showValue = showValue)
    fun display(progress: Int) {
        val shown = numberFormat.format(logicalValue(progress)) + unit
        content.bindReadout(shown)
    }
    display(slider.progress)
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
            display(progress)
            onPreview?.invoke(logicalValue(progress)) // Readout only; durable edits remain onValueCommitted.
        }
    })
    slider.onValueCommitted = {
        value = logicalValue(it)
        onValueChanged?.invoke(value)
    }
    fun renderBoundProgress() {
        deferredBinding = slider.isUserInteractionActive
        if (!deferredBinding) slider.progress = nativeValue(value)
    }
    slider.onInteractionFinished = { _, cancelled ->
        if (cancelled) renderBoundProgress()
        else if (deferredBinding) {
            // Finish the native release first so its commit can replace the deferred value.
            slider.post(::renderBoundProgress)
        }
    }
    slider.isEnabled = intervals > 0
    return InputDraft(input, content, { value }, setEnabled = { slider.isEnabled = it && intervals > 0 },
        bindValue = {
            if (value != it) {
                value = it as Int
                renderBoundProgress()
            }
        })
}

private fun editableDraft(
    ui: InjectorAppearance,
    column: LinearLayout,
    input: PluginInput,
    initial: Any,
    unit: String,
    onValueChanged: ((Any?) -> Unit)?,
    rawDrafts: MutableMap<String, String>? = null,
    savedValueForRawCleanup: () -> Any?,
): InputDraft {
    val recipe = ui.defaults.joinedFields
    val field = recipe.copy(fieldStyle = recipe.fieldStyle.copy(labelMaxLines = 2))
        .createField(column.context, ui.scheme, input.label)
    if (unit.isNotEmpty()) field.setTrailingContent(ui.paragraph(unit.trim(), LABEL_LARGE, ui.scheme.muted))
    val editor = field.editor
    // Supporting text is the last child of a rounded group row. Reserve the shared
    // field recipe's vertical inset below errors so the group clip cannot cut glyphs.
    val errorBottomInset = (recipe.fieldStyle.editorStyle.verticalPaddingDp * column.resources.displayMetrics.density).roundToInt()
    fun showError(message: String?) {
        field.setPaddingRelative(field.paddingStart, field.paddingTop, field.paddingEnd,
            if (message.isNullOrEmpty()) 0 else errorBottomInset)
        field.setError(message)
    }
    val locale = column.resources.configuration.locales[0]
    val symbols = DecimalFormatSymbols.getInstance(locale)
    if (input.type == PluginInputType.TEXT) {
        editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        editor.maxLines = 3
    } else {
        editor.setSingleLine(true)
        val decimal = input.type == PluginInputType.NUMBER
        editor.keyListener = DigitsKeyListener.getInstance(locale, true, decimal)
        editor.setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or
            if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
        editor.imeOptions = EditorInfo.IME_ACTION_DONE
        editor.setOnEditorActionListener { _, action, event ->
            if (action != EditorInfo.IME_ACTION_DONE && event?.keyCode != KeyEvent.KEYCODE_ENTER) {
                return@setOnEditorActionListener false
            }
            if (event == null || event.action == KeyEvent.ACTION_UP) hideInputKeyboard(editor)
            true
        }
    }
    fun format(value: Any) = when (value) {
        is Double -> BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
        else -> value.toString()
    }.let { text ->
        if (input.type == PluginInputType.TEXT) text else buildString(text.length) {
            for (character in text) append(when (character) {
                in '0'..'9' -> symbols.zeroDigit + (character - '0')
                '-' -> symbols.minusSign
                '.' -> symbols.decimalSeparator
                else -> character
            })
        }
    }
    var bound = initial
    var boundText = format(initial)
    var rebinding = false
    editor.setText(rawDrafts?.get(input.id) ?: boundText)
    fun read(): Any? {
        val text = editor.text.toString()
        return when {
            text == boundText -> bound
            input.type == PluginInputType.SLIDER -> normalizeNumber(text, symbols).toIntOrNull()
            input.type == PluginInputType.NUMBER -> normalizeNumber(text, symbols).toDoubleOrNull()
            else -> text
        }
    }
    editor.doAfterTextChanged {
        if (rebinding) return@doAfterTextChanged
        showError(null)
        rawDrafts?.let { drafts ->
            val savedText = savedValueForRawCleanup()?.let(::format)
            val draft = pluginRawDraft(editor.text.toString(), savedText)
            if (draft == null) drafts.remove(input.id) else drafts[input.id] = draft
        }
        onValueChanged?.invoke(read())
    }
    return InputDraft(input, field, ::read, editor, ::showError, bindValue = { value ->
        bound = value
        boundText = format(value)
        if (editor.text.toString() != boundText) {
            rebinding = true
            try { editor.setTextKeepState(boundText) } finally { rebinding = false }
        }
        showError(null)
    })
}

private fun InjectorAppearance.inputLabel(text: String) = paragraph(text, BODY_LARGE).apply {
    setTextLayout(maxLines = 2, overflow = TextOverflow.Ellipsis)
}

private fun scrollTo(view: View) {
    view.post {
        if (view.isAttachedToWindow) view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height))
    }
}

private fun normalizeNumber(text: String, symbols: DecimalFormatSymbols) = buildString(text.length) {
    for (character in text) {
        val digit = character.digitToIntOrNull()
        append(when {
            digit != null -> digit.digitToChar()
            character == symbols.decimalSeparator -> '.'
            character == symbols.minusSign -> '-'
            else -> character
        })
    }
}

private fun hideInputKeyboard(view: View) {
    view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
}

private fun inputBlock(parent: LinearLayout) = LinearLayout(parent.context).apply {
    orientation = LinearLayout.VERTICAL
    val density = resources.displayMetrics.density
    val horizontal = (14 * density).roundToInt()
    val vertical = (10 * density).roundToInt()
    setPaddingRelative(horizontal, vertical, horizontal, vertical)
}

private fun panelItem(density: Float, bottom: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
    bottomMargin = (bottom * density).roundToInt()
}


/** A null baseline means the saved value is unavailable or an edit is still in flight. */
internal fun pluginRawDraft(text: String, savedDisplayText: String?): String? =
    text.takeUnless { it == savedDisplayText }
