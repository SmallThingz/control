package dev.aicore.app.phone

internal enum class PhoneChromiumFeedback { ACCESS_REQUIRED, CHECKING, NO_BROWSER }

/** Return null for denied access and an empty list for an admitted but empty inventory. */
internal fun <T> phoneChromiumCandidatesForOpen(
    inputAllowed: Boolean,
    accessAvailable: Boolean,
    accessChecking: Boolean,
    candidates: () -> List<T>,
    unavailable: (PhoneChromiumFeedback) -> Unit,
): List<T>? {
    if (!inputAllowed) return null
    if (!accessAvailable) {
        unavailable(if (accessChecking) PhoneChromiumFeedback.CHECKING else PhoneChromiumFeedback.ACCESS_REQUIRED)
        return null
    }
    return candidates().also { if (it.isEmpty()) unavailable(PhoneChromiumFeedback.NO_BROWSER) }
}

internal fun <T> requestPhoneChromiumCandidates(
    inputAllowed: Boolean,
    accessAvailable: Boolean,
    accessChecking: Boolean,
    candidates: () -> List<T>,
    unavailable: (PhoneChromiumFeedback) -> Unit,
    available: (List<T>) -> Unit,
): Boolean {
    val installed = phoneChromiumCandidatesForOpen(inputAllowed, accessAvailable, accessChecking, candidates, unavailable)
    if (installed.isNullOrEmpty()) return false
    available(installed)
    return true
}
