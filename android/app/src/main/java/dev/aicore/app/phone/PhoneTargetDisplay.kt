package dev.aicore.app.phone

internal data class PhoneTargetSelection(val targets: Set<String>, val shizukuUid: Int?)

internal data class PhoneTargetDisplay(val checked: Set<String>, val pending: Set<String>, val shizukuUid: Int?) {
    // The connection status already describes recovery while all selected targets are pending.
    fun showsPendingLabel(target: String): Boolean = target in pending && pending.size < checked.size
}

internal fun displayPhoneTargets(
    eligible: PhoneTargetSelection,
    active: PhoneTargetSelection?,
    retained: PhoneTargetSelection?,
): PhoneTargetDisplay {
    if (active == null && retained == null) return PhoneTargetDisplay(eligible.targets, emptySet(), eligible.shizukuUid)
    val ready = active?.targets.orEmpty()
    val pending = retained?.targets.orEmpty() - ready
    return PhoneTargetDisplay(ready + pending, pending, active?.shizukuUid ?: retained?.shizukuUid ?: eligible.shizukuUid)
}
