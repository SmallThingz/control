package app.smallthingz.injector

import android.content.Context
import smallthingz.ui.injector.InjectHeadlineKind
import smallthingz.ui.injector.InjectPresentationHero
import java.math.BigDecimal
import java.text.NumberFormat

/** Native summary of draft settings, using only the values declared by the input schema. */
internal class PluginPresentation(
    context: Context,
    ui: InjectorAppearance,
    spec: PluginPresentationSpec,
    inputs: List<PluginInput>,
    saved: Map<String, Any>,
) {
    private val template = spec.headline
    private val values = mutableMapOf<String, String>()
    private val integerFormat = NumberFormat.getIntegerInstance(context.resources.configuration.locales[0])
    private val hero = InjectPresentationHero(context, ui.theme, pluginIcon(spec.icon),
        headlineKind = template?.let {
            if (it.inputIds.size == 1) InjectHeadlineKind.VALUE else InjectHeadlineKind.SUMMARY
        },
        // Description belongs to Info when the headline is the single slider readout.
        description = spec.description.takeIf { template == null })
    val view = hero.view

    init {
        inputs.forEach { updateValue(it, saved[it.id]) }
        showHeadline()
    }

    fun observes(input: PluginInput): Boolean = template?.inputIds?.contains(input.id) == true

    fun update(input: PluginInput, value: Any?) {
        updateValue(input, value)
        showHeadline()
    }

    private fun updateValue(input: PluginInput, value: Any?) {
        if (!observes(input)) return
        val formatted = try {
            when (val checked = input.validate(value)) {
                is Int -> integerFormat.format(checked)
                is Double -> {
                    val decimal = BigDecimal.valueOf(checked).stripTrailingZeros()
                    val exponent = decimal.precision() - decimal.scale() - 1
                    if (exponent in -6..11) decimal.toPlainString() else decimal.toString()
                }
                is Boolean -> if (checked) "On" else "Off"
                is String -> input.options.firstOrNull { it.value == checked }?.label
                else -> null
            }
        } catch (_: PluginInputValidationException) {
            null
        }
        if (formatted == null) values.remove(input.id) else values[input.id] = formatted
    }

    private fun showHeadline() {
        val text = template?.render(values)
        hero.bindHeadline(text ?: "—", if (text == null) "Value unavailable" else null)
    }
}
