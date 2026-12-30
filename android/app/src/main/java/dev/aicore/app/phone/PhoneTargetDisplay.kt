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

/** A foreground refresh withheld by connection restoration or pairing must
 * be reconsidered once those owners really retire, without a polling loop.
 * This carries no target/grant/probe result; callers re-read current settings
 * and eligibility before attempting the unchanged per-target probe admission. */
internal class DeferredRequestedTargetRefresh {
    private var deferred = false

    fun request(foreground: Boolean, paired: Boolean, restoring: Boolean): Boolean {
        if (!foreground) return false
        deferred = paired || restoring
        return !deferred
    }

    fun onEligibilityChanged(foreground: Boolean, paired: Boolean, restoring: Boolean): Boolean {
        if (!deferred || !foreground || paired || restoring) return false
        deferred = false
        return true
    }

    fun retire() { deferred = false }
}

/** A restore check is consumed only by a genuine root observation.
 * Busy/cancelled admission or an executable disappearing before launch must not
 * permanently suppress a later ordinary foreground/package readiness check.
 * Terminal failures still consume the check; do not repeatedly prompt for su. */
internal class RootRestoreProbeAdmission {
    private val owner = TargetProbeAdmission()
    private var checked = false
    val checking get() = owner.checking
    val needsRestoreCheck get() = !checked && !checking

    fun begin(): Long = owner.begin().also { checked = true }

    fun finish(ticket: Long, verification: RootShell.Verification): Boolean {
        if (!owner.finish(ticket)) return false
        checked = verification.consumesRestoreCheck()
        return true
    }

    fun reset() {
        owner.cancel()
        checked = false
    }
}


// Both foreground and background restoration distinguish a genuinely
// observed terminal result from an interrupted/missing executable attempt.
internal fun RootShell.Verification.consumesRestoreCheck(): Boolean =
    failure != RootShell.Failure.CANCELLED && failure != RootShell.Failure.MISSING_EXECUTABLE
