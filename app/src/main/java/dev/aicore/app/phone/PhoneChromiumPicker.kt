package dev.aicore.app.phone

import dev.aicore.app.R
import dev.aicore.app.phone.browser.InstalledBrowser
import smallthingz.ui.reverb.ReverbAppChoice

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
