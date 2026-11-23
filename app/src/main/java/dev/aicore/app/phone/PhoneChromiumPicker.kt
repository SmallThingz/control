package dev.aicore.app.phone

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.browser.InstalledBrowser
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeClickableRow
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.input.phase.NativeClickPhaseNode

internal fun showPhoneChromiumPicker(
    anchor: View,
    browsers: List<InstalledBrowser>,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    if (!anchor.isAttachedToWindow || !anchor.isShown || !anchor.hasWindowFocus()) return
    val style = PhoneStyle(anchor.context)
    val title = anchor.resources.getString(R.string.rc_settings_browser_choose)
    val modals = style.appearance.modals
    val sheetStyle = modals.actionSheetStyle(style.textDensity, style.fontResolver, style.colors).let {
        it.copy(recipe = it.recipe.copy(actionsGapDp = 0f))
    }
    lateinit var sheet: NativeActionSheet
    sheet = NativeActionSheet(
        anchor = anchor,
        initialStyle = sheetStyle,
        title = title,
        onDismiss = { sheet.dismiss() },
        statusBarProtection = modals.statusBar.copy(darkIcons = !style.dark).create(style.colors),
    )
    val sheetStyleContext = PhoneStyle(sheet.context)
    val input = sheet.contentContext
    val duplicateLabels = browsers.groupingBy { it.label }.eachCount()
    var picked = false
    val rows = browsers.map { browser ->
        val label = if (duplicateLabels.getValue(browser.label) > 1) {
            sheet.context.getString(R.string.rc_settings_browser_package_label, browser.label, browser.packageName)
        } else browser.label
        ChromiumPickerRow(sheet.context, sheetStyleContext, label, browser.packageName == selected, { input.inputRoot }) {
            if (!picked) {
                picked = true
                onSelect(browser.packageName)
                sheet.dismiss()
            }
        }
    }
    val choices = sheetStyleContext.settingsGroup().apply {
        rows.forEachIndexed { index, row ->
            addRow(row, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = index > 0 })
        }
    }
    val hits = rows.map { row ->
        input.hit(row, listOf(NativeClickPhaseNode(row, row.nativeClickEndpoint, input.interestedParent)))
    }
    sheet.setContent(choices, View(sheet.context), hits, scrollable = true)
    ViewCompat.setAccessibilityPaneTitle(sheet.contentView, title)
    val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = sheet.dismiss()
    }
    sheet.setTitle(title)
    sheet.setOnDismissListener { anchor.removeOnAttachStateChangeListener(detach) }
    anchor.addOnAttachStateChangeListener(detach)
    try {
        sheet.show()
    } catch (_: WindowManager.BadTokenException) {
        anchor.removeOnAttachStateChangeListener(detach)
        sheet.dismiss()
    }
}

private class ChromiumPickerRow(
    context: Context,
    style: PhoneStyle,
    label: String,
    selected: Boolean,
    inputRoot: () -> View?,
    private val select: () -> Unit,
) : NativeClickableRow(context, inputRoot) {
    private val content = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(style.dp(16), style.dp(8), style.dp(16), style.dp(8))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(style.text(label), LinearLayout.LayoutParams(0, -2, 1f))
        if (selected) {
            val check = style.text("✓").apply { setTextColor(style.colors.primary) }
            addView(check, LinearLayout.LayoutParams(-2, -2).apply { marginStart = style.dp(12) })
        }
    }

    init {
        addView(content, LayoutParams(-1, -2))
        contentDescription = label
        isSelected = selected
        minimumHeight = style.dp(48)
        filterTouchesWhenObscured = true
        bindAction(enabled = true, ink = style.colors.ink)
    }

    override val hasRowAction: Boolean get() = true
    override fun activateRow() = select()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureChild(content, widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(resolveSize(content.measuredWidth, widthMeasureSpec),
            resolveSize(maxOf(content.measuredHeight, suggestedMinimumHeight), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val contentTop = (height - content.measuredHeight) / 2
        content.layout(0, contentTop, width, contentTop + content.measuredHeight)
        layoutRowIndication()
    }
}
