package dev.aicore.app.phone

import android.content.Context
import android.graphics.drawable.Drawable
import dev.aicore.app.R
import dev.aicore.app.phone.browser.InstalledBrowser
import smallthingz.ui.reverb.ReverbAppChoice
import smallthingz.ui.reverb.ReverbAppChoiceTrigger

/** Product identity and draft content only; shared Reverb owns the trigger and picker presentation. */
internal class PhoneChromiumChoice(
    context: Context,
    private val style: PhoneStyle,
    action: (() -> Unit)?,
) : ReverbAppChoiceTrigger(context, style.reverbTheme, { action?.invoke() }) {
    private val hasAction = action != null
    private var iconPackage: String? = null
    private var icon: Drawable? = null

    fun bind(browser: InstalledBrowser?, selectedPackage: String?, hasCandidates: Boolean, enabled: Boolean,
        disabledReason: String? = null) {
        val title = when {
            browser != null -> browser.label
            !selectedPackage.isNullOrEmpty() -> context.getString(R.string.rc_settings_browser_unavailable, selectedPackage)
            hasCandidates -> context.getString(R.string.rc_settings_browser_choose)
            else -> context.getString(R.string.rc_settings_browser_empty)
        }
        if (iconPackage != browser?.packageName || icon == null) {
            icon = browser?.icon(context)
            iconPackage = browser?.packageName
        }
        bind(ReverbAppChoice(
            id = selectedPackage.orEmpty(),
            label = title,
            packageName = browser?.packageName,
            icon = icon,
            // Keep admitted taps available for missing-access/empty-inventory feedback.
            // The Activity independently checks capability before opening or selecting.
            enabled = enabled && hasAction,
            disabledReason = disabledReason,
        ), style.reverbTheme)
    }
}
