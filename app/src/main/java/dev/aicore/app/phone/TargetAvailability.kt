package dev.aicore.app.phone

import dev.aicore.app.phone.browser.cdp.OwnedCdpUserService

internal const val ROOT_UID = 0
internal const val ANDROID_SHELL_UID = OwnedCdpUserService.SHELL_UID

internal enum class TermuxInstallation {
    NOT_FOUND, DISABLED, NO_LAUNCH_ACTIVITY, READY;

    val installed: Boolean get() = this != NOT_FOUND
}

/** Capabilities observed on this phone, independent of the user's selections. */
internal data class TargetAvailability(val termuxInstallation: TermuxInstallation, val shizukuState: String, val shizukuUid: Int? = null,
    val termuxVerified: Boolean = false, val rootVerified: Boolean = false) {
    private val hasShizukuService = shizukuState == "granted" || shizukuState == "permission_required" || shizukuState == "denied"

    val canOfferShizukuCommands: Boolean
        get() = hasShizukuService && shizukuUid == ANDROID_SHELL_UID

    val canOfferBrowserDebugging: Boolean get() = canOfferShizukuCommands

    fun shizukuCommandUid(): Int? =
        shizukuUid?.takeIf {
            shizukuState == "granted" && it == ANDROID_SHELL_UID
        }

    val browserDebuggingUnavailableReason: String?
        get() = when {
            !hasShizukuService || canOfferBrowserDebugging -> null
            shizukuUid == 0 -> "Shizuku is running with root. Browser debugging requires Shizuku started through ADB or wireless debugging."
            shizukuUid == null -> "Browser debugging could not verify how Shizuku was started."
            else -> "Browser debugging requires Shizuku running as Android shell."
        }

    fun canUse(target: String): Boolean = when (target) {
        "android" -> true
        "termux" -> termuxInstallation == TermuxInstallation.READY && termuxVerified
        "shizuku" -> shizukuCommandUid() != null
        "root" -> rootVerified
        else -> false
    }

    fun effective(selected: Set<String>): Set<String> = selected.filterTo(linkedSetOf(), ::canUse)

    fun sessionTargets(selected: Set<String>, rootOptIn: Boolean): Set<String> {
        val usable = effective(selected) - "root"
        return if (rootOptIn && rootVerified) usable + "root" else usable
    }

    fun initialSelection(restored: List<String>? = null): Set<String> =
        effective(restored?.toSet() ?: linkedSetOf("termux", "android"))
}
