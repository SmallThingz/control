package dev.aicore.app.phone

/** Capabilities observed on this phone, independent of the user's selections. */
internal data class TargetAvailability(val termuxInstalled: Boolean, val shizukuState: String) {
    val canOfferBrowserDebugging: Boolean
        get() = shizukuState == "granted" || shizukuState == "permission_required" || shizukuState == "denied"

    fun canUse(target: String): Boolean = when (target) {
        "android" -> true
        "termux" -> termuxInstalled
        "shizuku" -> shizukuState == "granted"
        else -> false
    }

    fun effective(selected: Set<String>): Set<String> = selected.filterTo(linkedSetOf(), ::canUse)
    fun defaults(): Set<String> = effective(linkedSetOf("termux", "android"))
}
