package dev.aicore.app.phone

import android.content.Context
import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.doOnLayout
import androidx.core.view.doOnPreDraw
import dev.aicore.app.R
import dev.aicore.app.phone.browser.InstalledBrowser
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownDismissPolicy
import smallthingz.ui.common.DropdownGroup
import smallthingz.ui.common.DropdownSelectionPolicy
import smallthingz.ui.components.NativeSettingsRow

/** The library field owns keyboard, pointer, accessibility and anchored dropdown presentation. */
internal class PhoneChromiumChoice(
    context: Context,
    private val style: PhoneStyle,
    private val inputAllowed: () -> Boolean,
    private val candidatesForOpen: () -> List<InstalledBrowser>?,
    onSelect: (String) -> Unit,
) : FrameLayout(context), AutoCloseable {
    private var closed = false
    private var generation = 0L
    private var preparedOpen = false
    private var browsers = emptyList<InstalledBrowser>()
    private var selectedPackage: String? = null
    private var accessAvailable = false
    private val group = DropdownGroup(style.reverbTheme.controls, ::overlayForOpen, ::canUse,
        DropdownSelectionPolicy.EXPLICIT, DropdownDismissPolicy.CANCEL)
    private val field = group.field(context, content(), { this }) { value ->
        if (value != null && canUse()) onSelect(value)
    }
    private val summary = NativeSettingsRow(context, style.settingsSelectionPalette)

    init {
        filterTouchesWhenObscured = true
        field.view.tag = "installed-browser-dropdown"
        field.view.filterTouchesWhenObscured = true
        summary.tag = "installed-browser-summary"
        summary.filterTouchesWhenObscured = true
        addView(field.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(summary, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun canUse() = !closed && isEnabled && isAttachedToWindow && isShown && inputAllowed()

    private fun content(): DropdownContent<String?> {
        val bidi = BidiFormatter.getInstance(resources.configuration.locales[0])
        val labels = browsers.associate { browser ->
            val id = bidi.unicodeWrap(browser.packageName, TextDirectionHeuristics.LTR)
            browser.packageName to context.getString(R.string.rc_settings_browser_package_label, browser.label, id)
        }
        return DropdownContent(context.getString(R.string.rc_settings_browser_chromium), selectedPackage,
            labels.keys.toList()) { id ->
            if (id != null) labels[id] ?: context.getString(R.string.rc_settings_browser_unavailable,
                bidi.unicodeWrap(id, TextDirectionHeuristics.LTR))
            else context.getString(if (labels.isEmpty()) R.string.rc_settings_browser_empty else R.string.rc_settings_browser_choose)
        }
    }

    @JvmOverloads
    fun bind(browsers: List<InstalledBrowser>, selectedPackage: String?, enabled: Boolean, accessAvailable: Boolean = true) {
        if (closed) return
        val previous = if (field.view.visibility == View.VISIBLE) field.view else summary
        val restoreFocus = !isInTouchMode && (previous.hasFocus() || group.isExpanded)
        if (this.browsers != browsers || this.selectedPackage != selectedPackage ||
            isEnabled != enabled || this.accessAvailable != accessAvailable) generation++
        this.browsers = browsers
        this.selectedPackage = selectedPackage
        this.accessAvailable = accessAvailable
        isEnabled = enabled
        if (!enabled || !accessAvailable) group.dismiss()
        group.bindTheme(style.reverbTheme.controls)
        val model = content()
        field.bind(model)
        field.view.isEnabled = enabled
        field.view.isFocusable = enabled && field.view.visibility == View.VISIBLE
        // The library hides its field when there is no alternative to select.
        val visible = if (field.view.visibility == View.VISIBLE) field.view else summary
        summary.visibility = if (visible === summary) View.VISIBLE else View.GONE
        summary.applyPalette(style.settingsSelectionPalette)
        val title = model.optionLabel(selectedPackage)
        val actionable = enabled && (browsers.isEmpty() || !accessAvailable)
        if (summary.titleView.text != title || summary.isClickable != actionable) {
            summary.bind(title = title, onClick = if (actionable) ::activateSummary else null)
        }
        summary.isEnabled = enabled
        summary.isFocusable = enabled && visible === summary
        if (visible === summary && group.isExpanded) group.dismiss()
        if (enabled && restoreFocus && !group.isExpanded && !visible.hasFocus()) {
            val revision = generation
            visible.doOnLayout { if (revision == generation && canUse() && it.isShown && !isInTouchMode) it.requestFocus() }
        }
    }

    // DropdownGroup asks for its overlay host once, on activation, before it captures options.
    // Admission checks during navigation, rendering and long presses are side-effect free.
    private fun overlayForOpen(): FrameLayout? {
        if (!canUse()) return null
        if (!preparedOpen) {
            val fresh = candidatesForOpen() ?: return null
            if (fresh != browsers || !accessAvailable) {
                bind(fresh, selectedPackage, isEnabled, accessAvailable = true)
                openAfterLayout()
                return null
            }
            if (!field.view.isLaidOut || field.view.isLayoutRequested) {
                openAfterLayout()
                return null
            }
        }
        return rootView.findViewById<View>(android.R.id.content) as? FrameLayout
    }

    private fun activateSummary() {
        if (!canUse()) return
        val fresh = candidatesForOpen() ?: return
        bind(fresh, selectedPackage, isEnabled, accessAvailable = true)
        openAfterLayout()
    }

    private fun openAfterLayout() {
        if (!field.view.isShown) return
        // Rebinding a longer app label can change anchor height. Open against its new geometry.
        val revision = ++generation
        field.view.doOnPreDraw { anchor ->
            if (revision != generation || !canUse() || !accessAvailable || !anchor.isShown) return@doOnPreDraw
            if (!isInTouchMode) anchor.requestFocus()
            preparedOpen = true
            try { anchor.performClick() } finally { preparedOpen = false }
        }
    }

    fun dismiss(): Boolean {
        generation++
        val expanded = group.isExpanded
        group.dismiss()
        return expanded
    }

    override fun onDetachedFromWindow() {
        generation++
        // The library retires its anchored overlay after detach dispatch.
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        generation++
        group.close()
        field.close()
        summary.bind(title = "")
        summary.isEnabled = false
    }
}
