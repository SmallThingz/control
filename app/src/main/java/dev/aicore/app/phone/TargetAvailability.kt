package dev.aicore.app.phone

import dev.aicore.app.phone.browser.cdp.OwnedCdpUserService

/** Capabilities observed on this phone, independent of the user's selections. */
internal data class TargetAvailability(val termuxInstalled: Boolean, val shizukuState: String, val shizukuUid: Int? = null) {
    private val hasShizukuService = shizukuState == "granted" || shizukuState == "permission_required" || shizukuState == "denied"

    val canOfferBrowserDebugging: Boolean
        get() = hasShizukuService && shizukuUid == OwnedCdpUserService.SHELL_UID

    val browserDebuggingUnavailableReason: String?
        get() = when {
            !hasShizukuService || canOfferBrowserDebugging -> null
            shizukuUid == 0 -> "Shizuku is running with root. Browser debugging requires Shizuku started through ADB or wireless debugging."
            shizukuUid == null -> "Browser debugging could not verify how Shizuku was started."
            else -> "Browser debugging requires Shizuku running as Android shell."
        }

    fun canUse(target: String): Boolean = when (target) {
        "android" -> true
        "termux" -> termuxInstalled
        "shizuku" -> shizukuState == "granted"
        else -> false
    }

    fun effective(selected: Set<String>): Set<String> = selected.filterTo(linkedSetOf(), ::canUse)
    fun defaults(): Set<String> = effective(linkedSetOf("termux", "android"))
}
