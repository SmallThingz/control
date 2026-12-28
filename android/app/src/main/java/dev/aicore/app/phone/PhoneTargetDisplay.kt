package dev.aicore.app.phone

internal data class PhoneTargetSelection(val targets: Set<String>, val shizukuUid: Int?)

internal data class PhoneTargetDisplay(val checked: Set<String>, val pending: Set<String>, val shizukuUid: Int?,
    val unavailable: Set<String> = emptySet(), private val idle: Boolean = false) {
    // The connection status already describes recovery while all selected targets are pending.
    fun showsPendingLabel(target: String): Boolean = target in pending && (idle || pending.size < checked.size)
}

internal fun displayPhoneTargets(
    eligible: PhoneTargetSelection,
    active: PhoneTargetSelection?,
    retained: PhoneTargetSelection?,
    requested: PhoneTargetSelection = eligible,
    unavailable: Set<String> = emptySet(),
): PhoneTargetDisplay {
    if (active == null && retained == null) {
        val unready = requested.targets - eligible.targets
        val missing = unready.intersect(unavailable)
        return PhoneTargetDisplay(requested.targets, unready - missing, requested.shizukuUid, missing, idle = true)
    }
    val ready = active?.targets.orEmpty()
    val pending = retained?.targets.orEmpty() - ready
    return PhoneTargetDisplay(ready + pending, pending, active?.shizukuUid ?: retained?.shizukuUid ?: eligible.shizukuUid)
}

/** The requested toggle is durable; the legacy rootSelected flag is a prior successful opt-in.
 * Neither is proof of current root identity; the session still requires a fresh live check. */
internal const val ROOT_REQUESTED_PREFERENCE = "rc.rootRequested"
internal data class RootTargetPreference(val requested: Boolean, val previouslyVerified: Boolean) {
    init { require(requested || !previouslyVerified) }
    fun request(enabled: Boolean) = RootTargetPreference(enabled, enabled && previouslyVerified)
    fun verified() = if (requested) copy(previouslyVerified = true) else this
    companion object {
        fun restore(requested: Boolean?, previouslyVerified: Boolean): RootTargetPreference {
            val selected = requested ?: previouslyVerified
            return RootTargetPreference(selected, selected && previouslyVerified)
        }
    }
}

/** Single-owner probe completion: cancel/reselect never admits the previous asynchronous answer. */
internal class TargetProbeAdmission {
    private var sequence = 0L
    private var active: Long? = null
    val checking get() = active != null
    fun begin(): Long {
        check(active == null)
        return (++sequence).also { active = it }
    }
    fun cancel() { active = null }
    fun finish(ticket: Long): Boolean {
        if (active != ticket) return false
        active = null
        return true
    }
}
