package dev.aicore.app.phone

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import dev.aicore.app.R
import dev.aicore.app.phone.browser.InstalledBrowser
import smallthingz.ui.components.NativeClickableRow
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.text.NativeTypographyRole

/** A normal anchored dropdown. Package identity, not the translated app label, owns selection. */
internal fun showPhoneChromiumPicker(
    anchor: View,
    browsers: List<InstalledBrowser>,
    selected: String?,
    canSelect: () -> Boolean = { true },
    onSelect: (String) -> Unit,
) {
    if (!anchor.isAttachedToWindow || !anchor.isShown || !anchor.hasWindowFocus() ||
        browsers.isEmpty() || !canSelect()) return
    val style = PhoneStyle(anchor.context)
    val title = anchor.resources.getString(R.string.rc_settings_browser_choose)
    var popup: PopupWindow? = null
    var picked = false
    var inputRoot: View? = null
    val rows = browsers.map { browser ->
        ChromiumPickerRow(anchor.context, style, browser, browser.packageName == selected, { inputRoot }) {
            if (!picked) {
                val allowed = canSelect()
                picked = true
                popup?.dismiss()
                if (allowed) onSelect(browser.packageName)
            }
        }
    }
    val choices = style.settingsGroup().apply {
        setPaletteImmediately(Color.TRANSPARENT, Color.TRANSPARENT)
        rows.forEach { row -> addRow(row, NativeGroupLayout.LayoutParams(-1, -2)) }
    }
    val scroll = ScrollView(anchor.context).apply {
        isFillViewport = false
        addView(choices, FrameLayout.LayoutParams(-1, -2))
        ViewCompat.setAccessibilityPaneTitle(this, title)
    }
    val content = style.appearance.modals.anchoredPanel.createPanel(scroll, style.textDensity, style.colors)
    inputRoot = content
    val visible = Rect().also(anchor::getWindowVisibleDisplayFrame)
    if (visible.width() <= style.dp(16)) {
        rows.forEach { it.close() }
        return
    }
    val availableWidth = visible.width() - style.dp(16)
    val width = minOf(maxOf(anchor.width, style.dp(280)), availableWidth)
    val window = PopupWindow(content, width, -2, true).apply {
        content.applyWindowStyle(this)
        isOutsideTouchable = true
        inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
    }
    popup = window
    val heightLimit = minOf(style.dp(400), window.getMaxAvailableHeight(anchor, style.dp(4))).coerceAtLeast(1)
    content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(heightLimit, View.MeasureSpec.AT_MOST))
    window.height = content.measuredHeight.coerceAtMost(heightLimit)
    val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = window.dismiss()
    }
    window.setOnDismissListener {
        popup = null
        anchor.removeOnAttachStateChangeListener(detach)
        rows.forEach { it.close() }
        if (anchor.isAttachedToWindow && anchor.isShown && anchor.hasWindowFocus()) anchor.requestFocus()
    }
    anchor.addOnAttachStateChangeListener(detach)
    try {
        window.showAsDropDown(anchor, 0, style.dp(4), Gravity.START)
        content.setAnimationPivot(if (anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL) 1f else 0f,
            if (window.isAboveAnchor) 1f else 0f)
        content.expanded(true)
        scroll.doOnLayout {
            if (window.isShowing) {
                val row = rows.firstOrNull { it.isSelected } ?: rows.first()
                row.requestFocus()
                row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
            }
        }
    } catch (_: WindowManager.BadTokenException) {
        anchor.removeOnAttachStateChangeListener(detach)
        window.dismiss()
        rows.forEach { it.close() }
    }
}

/** Native row input and text styling with the package's original, untinted launcher icon. */
private class ChromiumPickerRow(
    context: Context,
    style: PhoneStyle,
    browser: InstalledBrowser,
    selected: Boolean,
    inputRoot: () -> View?,
    private val select: () -> Unit,
) : NativeClickableRow(context, inputRoot) {
    private val content = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(style.dp(16), style.dp(10), style.dp(16), style.dp(10))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(ImageView(context).apply {
            setImageDrawable(browser.icon(context))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(style.dp(36), style.dp(36)).apply { marginEnd = style.dp(12) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(style.text(browser.label, role = NativeTypographyRole.BODY_MEDIUM).apply {
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2))
            addView(style.text(browser.packageName, secondary = true).apply {
                textDirection = View.TEXT_DIRECTION_LTR
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (selected) {
            addView(ImageView(context).apply {
                setImageResource(R.drawable.rc_material_check)
                imageTintList = android.content.res.ColorStateList.valueOf(style.colors.ink)
            }, LinearLayout.LayoutParams(style.dp(24), style.dp(24)).apply { marginStart = style.dp(12) })
        }
    }

    init {
        addView(content, LayoutParams(-1, -2))
        contentDescription = context.getString(R.string.rc_settings_browser_package_label,
            browser.label, browser.packageName)
        isSelected = selected
        minimumHeight = style.dp(64)
        filterTouchesWhenObscured = true
        bindAction(enabled = true, ink = style.colors.ink)
    }

    override val hasRowAction: Boolean get() = true
    override fun activateRow() = select()
    fun close() = retireRow()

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
