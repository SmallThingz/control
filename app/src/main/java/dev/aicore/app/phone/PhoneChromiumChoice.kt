package dev.aicore.app.phone

import android.content.Context
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import dev.aicore.app.R
import dev.aicore.app.phone.browser.InstalledBrowser
import smallthingz.ui.components.NativeClickableRow
import smallthingz.ui.text.NativeTypographyRole

/** Shared NativeUI input and typography; the owner retains the selected package and settings draft. */
internal class PhoneChromiumChoice(
    context: Context,
    private val style: PhoneStyle,
    private var action: (() -> Unit)?,
) : NativeClickableRow(context, { null }), AutoCloseable {
    private val content = PhoneChromiumRowContent(context, style)

    init {
        minimumHeight = style.dp(64)
        filterTouchesWhenObscured = true
        addView(content, LayoutParams(-1, -2))
    }

    fun bind(browser: InstalledBrowser?, selectedPackage: String?, hasCandidates: Boolean, enabled: Boolean) {
        val title = when {
            browser != null -> browser.label
            !selectedPackage.isNullOrEmpty() -> context.getString(R.string.rc_settings_browser_unavailable, selectedPackage)
            hasCandidates -> context.getString(R.string.rc_settings_browser_choose)
            else -> context.getString(R.string.rc_settings_browser_empty)
        }
        val detail = browser?.packageName
        content.bind(browser, title, detail, R.drawable.rc_material_expand_more)
        contentDescription = if (detail == null) title else context.getString(
            R.string.rc_settings_browser_package_label, title, detail)
        bindAction(enabled && hasCandidates && action != null, style.colors.ink)
        requestLayout()
    }

    override val hasRowAction: Boolean get() = action != null
    override fun activateRow() { action?.invoke() }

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

    override fun close() {
        action = null
        retireRow()
    }
}

/** One visual composition for the collapsed choice and popup rows, without recoloring app icons. */
internal class PhoneChromiumRowContent(context: Context, private val style: PhoneStyle) : LinearLayout(context) {
    private val icon = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val title = style.text(role = NativeTypographyRole.BODY_MEDIUM).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val detail = style.text(secondary = true).apply {
        textDirection = View.TEXT_DIRECTION_LTR
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val trailing = ImageView(context).apply {
        imageTintList = ColorStateList.valueOf(style.colors.ink)
    }
    private var iconPackage: String? = null

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPaddingRelative(style.dp(16), style.dp(10), style.dp(16), style.dp(10))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(icon, LayoutParams(style.dp(36), style.dp(36)).apply { marginEnd = style.dp(12) })
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(title, LayoutParams(-1, -2))
            addView(detail, LayoutParams(-1, -2))
        }, LayoutParams(0, -2, 1f))
        addView(trailing, LayoutParams(style.dp(24), style.dp(24)).apply { marginStart = style.dp(12) })
    }

    fun bind(browser: InstalledBrowser?, title: String, detail: String?, trailingIcon: Int?) {
        this.title.text = title
        this.detail.text = detail.orEmpty()
        this.detail.visibility = if (detail.isNullOrEmpty()) GONE else VISIBLE
        if (iconPackage != browser?.packageName || icon.drawable == null) {
            val drawable = browser?.icon(context)
            icon.imageTintList = if (drawable == null) ColorStateList.valueOf(style.colors.ink) else null
            icon.setImageDrawable(drawable ?: context.getDrawable(R.drawable.rc_material_language))
            iconPackage = browser?.packageName
        }
        trailing.visibility = if (trailingIcon == null) GONE else VISIBLE
        if (trailingIcon != null) trailing.setImageResource(trailingIcon)
    }
}
