package app.smallthingz.injector

/** A retained edit is a draft until acknowledged; an unknown receipt proves neither outcome. */
internal fun pluginSettingsFeedback(state: PluginDetailState, hasDrafts: Boolean): String? {
    val installed = state.installed
    val historicalFailure = state.receipt?.let { receipt ->
        receipt.status == "fail" && installed != null && receipt.id == installed.manifest.id &&
            !receipt.generation.isNullOrBlank() && installed.installationId.isNotBlank() &&
            receipt.generation != installed.installationId
    } == true
    // Keep the model/receipt intact for admission, recovery and Logs. Only the current
    // page feedback omits a settled failure positively attributed to another installation.
    val receipt = state.receipt.takeUnless { historicalFailure }
    val reason = pluginActionProgress(state.loading, receipt)
        ?: state.inputError?.lineSequence()?.firstOrNull()?.take(180)
        ?: state.refreshIssue?.takeIf { state.message == null &&
            !(receipt?.event in setOf("configure", "enable", "disable") &&
                receipt?.status in setOf("fail", "unknown")) }
        ?: pluginLiveStatus(state.loading, state.error && (!historicalFailure || state.message != null),
            receipt, state.message)
    val failedSubmission = receipt?.event == "configure" &&
        receipt.status in setOf("fail", "unknown", "cancelled")
    if (!hasDrafts || !failedSubmission || reason.isNullOrBlank() ||
        pluginActionProgress(state.loading, state.receipt) != null) return reason
    return "$reason\nDraft changes retained."
}
