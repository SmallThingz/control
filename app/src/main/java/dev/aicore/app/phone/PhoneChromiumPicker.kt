package dev.aicore.app.phone

import dev.aicore.app.R
import dev.aicore.app.phone.browser.InstalledBrowser
import smallthingz.ui.reverb.ReverbAppChoice

internal enum class PhoneChromiumFeedback { ACCESS_REQUIRED, CHECKING, NO_BROWSER }

/** An unavailable choice explains itself without changing the owner's draft or requesting access. */
internal fun <T> requestPhoneChromiumCandidates(
    inputAllowed: Boolean,
    accessAvailable: Boolean,
    accessChecking: Boolean,
    candidates: () -> List<T>,
    unavailable: (PhoneChromiumFeedback) -> Unit,
    available: (List<T>) -> Unit,
): Boolean {
    if (!inputAllowed) return false
    if (!accessAvailable) {
        unavailable(if (accessChecking) PhoneChromiumFeedback.CHECKING else PhoneChromiumFeedback.ACCESS_REQUIRED)
        return false
    }
    val installed = candidates()
    if (installed.isEmpty()) {
        unavailable(PhoneChromiumFeedback.NO_BROWSER)
        return false
    }
    available(installed)
    return true
}

/** Package IDs select a staged draft; the owner revalidates committed authorization and candidates. */
internal fun showPhoneChromiumPicker(
    anchor: PhoneChromiumChoice,
    browsers: List<InstalledBrowser>,
    selected: String?,
    canSelect: () -> Boolean = { true },
    onSelect: (String) -> Unit,
) {
    anchor.showChoices(
        title = anchor.resources.getString(R.string.rc_settings_browser_choose),
        choices = browsers.map { browser ->
            ReverbAppChoice(browser.packageName, browser.label, browser.packageName, browser.icon(anchor.context))
        },
        selectedId = selected,
        canSelect = canSelect,
        onSelect = onSelect,
    )
}
