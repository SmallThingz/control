package app.smallthingz.injector

internal fun tileFailureSummary(
    receipt: PluginReceipt,
    current: PluginRuntimeState,
    installationId: String,
    lastReportedKey: String?,
    fallback: String,
    startDenied: String,
    unknown: String,
): String? {
    val latest = current.receipt ?: return null
    if (current.installationId != installationId || latest.key != receipt.key ||
        latest.revision != receipt.revision || receipt.key == lastReportedKey) return null
    if (receipt.status == "unknown") return unknown
    if (receipt.status != "fail") return null

    // Runtime appends hook output after the first newline of the receipt message.
    val summary = receipt.message.lineSequence().first().filterNot(Char::isISOControl)
    if (summary.contains("ForegroundServiceStartNotAllowedException", ignoreCase = true) ||
        summary.contains("mAllowStartForeground", ignoreCase = true) ||
        summary.contains("startForegroundService() not allowed", ignoreCase = true)) return startDenied
    val explanation = if (receipt.id == MIUI_RETENTION_ID)
        pluginIncidentTitle(receipt.id, summary.ifBlank { fallback }, receipt.message.substringAfter('\n', ""))
    else summary
    return uiFailureReason(IllegalStateException(explanation), fallback).take(120)
}

internal enum class TileFailurePresentation { TOAST, DIALOG, NONE }

internal fun tileFailurePresentation(notificationsEnabled: Boolean, canShowDialog: Boolean): TileFailurePresentation =
    when {
        notificationsEnabled -> TileFailurePresentation.TOAST
        canShowDialog -> TileFailurePresentation.DIALOG
        else -> TileFailurePresentation.NONE
    }
