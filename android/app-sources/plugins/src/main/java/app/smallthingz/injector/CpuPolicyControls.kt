package app.smallthingz.injector

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import smallthingz.ui.injector.InjectResponsiveChoiceGroup

/** App-owned CPU labels, driver admission and expansion binding around shared presentation. */
internal class CpuPolicyControls(
    context: Context,
    private val ui: InjectorAppearance,
    heading: View? = null,
) : InjectResponsiveChoiceGroup(context, ui.controlTheme, "CPU controls",
    "Expand CPU controls", "Collapse CPU controls", heading) {
    private class Field(
        val input: PluginInput,
        val choice: PluginChoiceInput,
        val caption: String,
    ) {
        fun summary(): String? {
            val selected = choice.value as? String ?: return null
            val label = if (selected == "system") "System" else input.options.firstOrNull { it.value == selected }?.label
            return label?.let { "$caption · $it" }
        }
    }

    private val fields = mutableListOf<Field>()
    override var choicesExpanded = false
    private var available = true
    private var closed = false
    override val summaryEnabled: Boolean
        get() = available && fields.any { it.choice.fieldView.visibility != GONE && it.choice.accepts("system") }

    override fun selectionSummary(): String = fields.filter { it.choice.fieldView.visibility != GONE }
        .mapNotNull(Field::summary).joinToString("\n")

    fun addChoice(input: PluginInput, initial: Any, onChanged: (Any?) -> Unit): PluginChoiceInput {
        val choice = PluginChoiceInput(context, ui, input, initial, { value ->
            refreshSelection()
            onChanged(value)
        }, restrictToDriver = true)
        val caption = if (input.id.endsWith("_governor")) "Governor" else "Max. freq."
        fields += Field(input, choice, caption)
        addChoiceView(choice.fieldView, choice.view, caption,
            input.options.map { if (it.value == "system") "System" else it.label },
            popupOpen = { choice.isPopupOpen },
            bindPresentationEnabled = { shown -> choice.setEnabled(available && shown) })
        return choice
    }

    fun setSupportedChoices(supported: Map<String, Set<String>>) {
        fields.forEach { it.choice.setSupportedChoices(supported[it.input.id]) }
        refreshPresentation()
    }

    fun setAvailable(value: Boolean) {
        if (available == value) return
        available = value
        refreshPresentation()
    }

    fun refreshSelection() = refreshPresentation()

    override fun close() {
        if (closed) return
        closed = true
        super.close()
        fields.forEach { it.choice.close() }
    }
}

/** Rebuild only on a change to the driver choices or policy membership, never on a frequency sample. */
internal class CpuDevicePolicyRows(
    private val context: Context,
    private val ui: InjectorAppearance,
    private val changed: (PluginInput, Any?) -> Unit,
) : AutoCloseable {
    val view = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val rows = mutableListOf<CpuPolicyControls>()
    private val choices = mutableMapOf<String, PluginChoiceInput>()
    private var schema: PluginInputs? = null

    fun update(next: PluginInputs?, supported: Map<String, Set<String>>, values: Map<String, Any?>, available: Boolean) {
        if (next != schema) {
            close()
            schema = next
            for (group in next?.groups.orEmpty()) {
                val inputs = next?.inputs.orEmpty().filter { it.group == group.id && CpuPolicyProjection.reserved(it.id) }
                if (inputs.isEmpty()) continue
                val heading = ui.sectionTitle(group.label)
                view.addView(heading)
                val row = CpuPolicyControls(context, ui, heading)
                rows += row
                view.addView(row)
                for (input in inputs) {
                    choices[input.id] = row.addChoice(input, values[input.id] ?: input.default) { changed(input, it) }
                }
            }
        }
        rows.forEach { it.setSupportedChoices(supported) }
        bind(values, available)
    }

    fun bind(values: Map<String, Any?>, available: Boolean) {
        choices.forEach { (id, choice) -> choice.bindValue(values[id] ?: "system") }
        rows.forEach { it.setAvailable(available); it.refreshSelection() }
    }

    override fun close() {
        rows.forEach { it.close() }
        rows.clear()
        choices.clear()
        view.removeAllViews()
        schema = null
    }
}
