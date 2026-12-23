package app.smallthingz.injector

import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale

/** Display only declared meaning: zero is not assumed to mean indefinitely. */
internal fun pluginInputText(input: PluginInput, value: Any?, locale: Locale): String? = runCatching {
    when (val checked = input.validate(value)) {
        is Boolean -> if (checked) "On" else "Off"
        is Int -> NumberFormat.getIntegerInstance(locale).format(checked)
        is Double -> BigDecimal.valueOf(checked).stripTrailingZeros().toPlainString()
        is String -> when (input.type) {
            PluginInputType.ACTIVITIES -> ActivitySelection.countLabel(checked)
            PluginInputType.APPLICATIONS -> ApplicationSelection.countLabel(checked)
            PluginInputType.CHOICE -> input.options.first { it.value == checked }.label
            else -> checked
        }
        else -> null
    }
}.getOrNull()

internal fun pluginHeadline(manifest: PluginManifest, values: Map<String, Any?>, locale: Locale): String? {
    val formatted = manifest.ui?.inputs.orEmpty().mapNotNull { input ->
        pluginInputText(input, values[input.id], locale)?.let { input.id to it }
    }.toMap()
    return manifest.presentation?.headline?.render(formatted)
}

internal fun pluginCardSummary(manifest: PluginManifest, values: Map<String, Any>?, locale: Locale): String {
    if (values == null && !manifest.ui?.inputs.isNullOrEmpty()) return "Settings unavailable"
    val settings = values.orEmpty()
    pluginHeadline(manifest, settings, locale)?.let { return it }
    manifest.ui?.takeIf { it.monitor == "cpu" }?.let { schema ->
        val choices = schema.inputs.filter { it.type == PluginInputType.CHOICE }
        if (choices.isEmpty() || choices.any { pluginInputText(it, settings[it.id], locale) == null }) return ""
        return if (choices.all { settings[it.id] == it.default }) "Defaults" else "Custom"
    }
    val summaries = manifest.ui?.inputs.orEmpty().filter { it.type != PluginInputType.TEXT }.mapNotNull { input ->
        pluginInputText(input, settings[input.id], locale)?.let {
            val unit = manifest.presentation?.sliderUnits?.get(input.id).orEmpty()
            "${input.label}: $it$unit"
        }
    }
    return if (summaries.isNotEmpty()) summaries.take(2).joinToString(" · ")
    else pluginInfoDescriptions(manifest).firstOrNull().orEmpty().lineSequence().firstOrNull().orEmpty().take(160)
}

/** The shared row keeps the entire subtitle beside the title when its toggle reflows. */
internal fun installedCardSubtitle(version: String, updateAvailable: Boolean, summary: String?): String =
    listOfNotNull("v$version", "Update available".takeIf { updateAvailable }, summary?.takeIf(String::isNotBlank))
        .joinToString(" · ")

/** Operational feedback only. Applied enablement already has a switch; logs have their own page. */
internal fun pluginLiveStatus(loading: String?, error: Boolean, receipt: PluginReceipt?, message: String? = null): String? = when {
    loading != null -> loading
    error -> message?.lineSequence()?.firstOrNull()?.takeIf(String::isNotBlank)?.take(180)
        ?: receipt?.let(::pluginReceiptFailureSummary)
        ?: receipt?.message?.lineSequence()?.firstOrNull()?.take(180) ?: "Action failed"
    receipt?.status == "unknown" -> pluginReceiptFailureSummary(receipt)
        ?: "Outcome unknown; inspect logs before trying again"
    receipt?.status == "fail" -> pluginReceiptFailureSummary(receipt) ?: "Action failed"
    else -> pluginActionProgress(null, receipt)
}

private fun pluginReceiptFailureSummary(receipt: PluginReceipt): String? {
    if (receipt.status !in setOf("fail", "unknown")) return null
    // UI receipts append the stored log after the summary. Render the same explanation as
    // Incidents without replacing the complete receipt message used by Logs and recovery.
    val summary = receipt.message.lineSequence().firstOrNull().orEmpty()
    val explanation = pluginIncidentTitle(receipt.id, summary, receipt.message.substringAfter('\n', ""))
    // Keep each caller's existing empty-message fallback when there is no specific explanation.
    return explanation.takeUnless { summary.isBlank() && it == "Operation failed" }?.take(180)
}

internal fun pluginActionProgress(loading: String?, receipt: PluginReceipt?): String? = when {
    loading != null -> loading
    receipt?.status == "waiting" -> "Waiting for root"
    receipt?.status == "running" -> when (receipt.event) {
        "enable" -> "Enabling…"
        "disable" -> "Disabling…"
        VERIFY_RESTORATION -> "Verifying restoration…"
        else -> "Applying…"
    }
    else -> null
}

/** One reason per page, with source names only when failures span multiple configured catalogs. */
internal fun catalogErrorText(errors: List<Pair<String?, String>>): String {
    val multipleSources = errors.mapNotNull { it.first }.distinct().size > 1
    return errors.groupBy({ it.second }, { it.first }).entries.joinToString("\n") { (reason, sources) ->
        if (!multipleSources) reason else "$reason · ${sources.filterNotNull().distinct().joinToString(", ")}"
    }
}

private fun normalizedPluginFact(text: String) = text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

internal fun pluginDescription(name: String, description: String): String? = description.trim().takeIf {
    it.isNotEmpty() && normalizedPluginFact(it) != normalizedPluginFact(name)
}

internal fun pluginInfoDescriptions(manifest: PluginManifest): List<String> {
    val descriptions = listOfNotNull(pluginDescription(manifest.name, manifest.description),
        manifest.presentation?.description?.let { pluginDescription(manifest.name, it) })
        .distinctBy(::normalizedPluginFact)
    val paragraphs = descriptions.filter { description -> descriptions.none { other ->
        other != description && normalizedPluginFact(other).contains(normalizedPluginFact(description))
    } }
    val seen = mutableSetOf<String>()
    return paragraphs.mapNotNull { paragraph ->
        // Compare complete punctuation-delimited sentences exactly, without synonym/case guessing.
        paragraph.split(Regex("(?<=[.!?])\\s+"))
            .filter { seen.add(it) }.joinToString(" ").takeIf(String::isNotBlank)
    }
}

internal fun showPluginInputGroup(label: String, inputs: List<PluginInput>): Boolean {
    val group = normalizedPluginFact(label)
    return inputs.isNotEmpty() && !inputs.all { " ${normalizedPluginFact(it.label)} ".contains(" $group ") }
}
