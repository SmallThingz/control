package dev.aicore.app.phone

import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.browser.InstalledBrowser
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeGroupLayout

internal fun showPhoneChromiumPicker(
    anchor: View,
    browsers: List<InstalledBrowser>,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    val style = PhoneStyle(anchor.context)
    val title = anchor.resources.getString(R.string.rc_settings_browser_choose)
    lateinit var dialog: NativeFloatingDialog
    dialog = NativeFloatingDialog(
        anchor,
        style.textDensity.density,
        { dialog.dismiss() },
        entryEdge = NativeDialogEdge.fromTrigger(anchor),
        statusBarProtection = style.appearance.modals.statusBar.copy(darkIcons = !style.dark).create(style.colors),
        shadowDp = style.appearance.modals.floating.shadowDp,
    ) { context, _, dismiss ->
        val dialogStyle = PhoneStyle(context)
        val panel = dialogStyle.appearance.modals.floating
        val duplicateLabels = browsers.groupingBy { it.label }.eachCount()
        val buttons = browsers.map { browser ->
            val label = if ((duplicateLabels[browser.label] ?: 0) > 1) {
                context.getString(R.string.rc_settings_browser_package_label, browser.label, browser.packageName)
            } else browser.label
            dialogStyle.button(label, primary = browser.packageName == selected) {
                onSelect(browser.packageName)
                dismiss()
            }.apply {
                isSelected = browser.packageName == selected
                filterTouchesWhenObscured = true
            }
        }
        val choices = dialogStyle.settingsGroup().apply {
            buttons.forEachIndexed { index, button ->
                addRow(button, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = index > 0 })
            }
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val horizontal = dialogStyle.dp(panel.horizontalPaddingDp)
            setPaddingRelative(horizontal, dialogStyle.dp(panel.topPaddingDp), horizontal, dialogStyle.dp(panel.bottomPaddingDp))
            addView(dialogStyle.text(title, heading = true, role = panel.titleRole))
            addView(choices, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dialogStyle.dp(panel.summaryGapDp) })
        }
        val surface = dialogStyle.floatingPanel(body)
        NativeFloatingDialogContent(surface, surface, { ViewCompat.setAccessibilityPaneTitle(surface, title) }, {
            buttons.forEach { it.close() }
        })
    }
    val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = dialog.dismiss()
    }
    dialog.setTitle(title)
    dialog.setOnDismissListener { anchor.removeOnAttachStateChangeListener(detach) }
    anchor.addOnAttachStateChangeListener(detach)
    try {
        dialog.show()
    } catch (_: WindowManager.BadTokenException) {
        anchor.removeOnAttachStateChangeListener(detach)
    }
}
