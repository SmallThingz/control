package dev.aicore.app.phone

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.descendants
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.doOnPreDraw
import dev.aicore.app.R
import smallthingz.ui.components.NativeMergedActionLayout
import smallthingz.ui.components.NativeToolbarBackground
import smallthingz.ui.reverb.ReverbAboutDialog
import smallthingz.ui.reverb.ReverbDesign
import smallthingz.ui.reverb.ReverbIcon
import smallthingz.ui.reverb.ReverbIconDrawable
import smallthingz.ui.reverb.ReverbProductIdentity
import smallthingz.ui.reverb.ReverbTopBar
import smallthingz.ui.reverb.ReverbTitledTopBarLayout
import smallthingz.ui.reverb.ReverbTopBarCenterContent
import smallthingz.ui.reverb.ReverbToolbarContentActionView

internal class PhoneHomeHeader(
    context: Context,
    private val style: PhoneStyle,
    onAbout: () -> Unit,
    onApps: () -> Unit,
    onBrowser: () -> Unit,
    private val onIntegrations: (accessibilityFocused: Boolean) -> Unit,
    onSettings: () -> Unit,
) : FrameLayout(context) {
    private val theme = style.reverbTheme
    private val bar = ReverbTopBar(context, theme)
    private val identity = ReverbProductIdentity.Launcher(R.mipmap.ic_launcher, circularOutline = true)
    private val badge = ReverbTopBarCenterContent.Product(identity, context.getString(R.string.rc_about_control), onAbout)
    private val apps = style.icon(R.drawable.rc_browser_apps, context.getString(R.string.browser_apps_title), onApps)
    private val browser = style.icon(
        ReverbIconDrawable(ReverbIcon.Browser, theme.density.density, theme.palette.muted),
        context.getString(R.string.rc_open_browser), onBrowser)
    private val navigation = LinearLayout(context)
    private val integrations = style.icon(R.drawable.rc_material_power, context.getString(R.string.rc_settings_integrations), ::openIntegrations)
    private val settings = style.icon(ReverbIconDrawable(ReverbIcon.Settings, theme.density.density, theme.palette.muted),
        context.getString(R.string.rc_settings_title), onSettings)
    private val actions = NativeMergedActionLayout(context, listOf(integrations, settings), theme.palette)
    private val edge = style.dp(ReverbDesign.appearance.toolbars.compactEdgeInsetDp)
    private val actionWidth = style.dp(style.appearance.buttons.raisedIcon.surface.minimumWidthDp)
    private val barHeight = style.dp(ReverbDesign.appearance.toolbars.compactHeightDp)
    private var about: ReverbAboutDialog? = null
    private var returnAboutFocus: (() -> Unit)? = null

    init {
        tag = "control-product-header"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        NativeToolbarBackground(this, style.appearance.toolbars, theme.palette)
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bar.bind(theme, center = badge)
        navigation.addView(apps, actionWidth, actionWidth)
        navigation.addView(browser, actionWidth, actionWidth)
        addView(navigation, LayoutParams(LayoutParams.WRAP_CONTENT, actionWidth, Gravity.START).apply {
            marginStart = edge
        })
        addView(actions, LayoutParams(2 * actionWidth, LayoutParams.WRAP_CONTENT, Gravity.END).apply {
            marginEnd = edge
        })
    }

    fun showApps(enabled: Boolean) {
        apps.visibility = if (enabled) VISIBLE else GONE
    }

    fun showBrowser(available: Boolean) {
        browser.visibility = if (available) VISIBLE else GONE
    }

    fun openAbout(): Boolean {
        if (about != null) return true
        val anchor = bar.descendants.filterIsInstance<ReverbToolbarContentActionView>().singleOrNull() ?: return false
        if (!anchor.isShown || !anchor.hasWindowFocus()) return false
        returnAboutFocus = null
        val accessibilityFocused = anchor.isAccessibilityFocused
        lateinit var dialog: ReverbAboutDialog
        dialog = anchor.phoneAboutDialog(theme, identity) {
            if (about === dialog) {
                about = null
                returnAboutFocus = {
                    if (anchor.isAttachedToWindow && anchor.isShown && anchor.isEnabled) {
                        if (accessibilityFocused) anchor.performAccessibilityAction(
                            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
                        else anchor.requestFocus()
                    }
                }
                dialog.dismiss()
                restoreAboutFocus()
            }
        }
        about = dialog
        return try {
            dialog.window?.decorView?.apply {
                filterTouchesWhenObscured = true
                doOnAttach { decor -> decor.doOnDetach { if (about === dialog) about = null } }
            }
            dialog.show()
            true
        } catch (_: android.view.WindowManager.BadTokenException) {
            closeAbout()
            false
        }
    }

    fun closeAbout() {
        returnAboutFocus = null
        val dialog = about
        about = null
        dialog?.dismiss()
    }

    private fun restoreAboutFocus() {
        if (!hasWindowFocus()) return
        val restore = returnAboutFocus
        returnAboutFocus = null
        restore?.invoke()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) restoreAboutFocus()
    }

    override fun onDetachedFromWindow() {
        closeAbout()
        super.onDetachedFromWindow()
    }

    fun requestSettingsFocus() = settings.requestFocus()
    private fun openIntegrations() {
        onIntegrations(integrations.isAccessibilityFocused)
    }

    fun restoreIntegrationsFocus(accessibilityFocused: Boolean) {
        if (accessibilityFocused) {
            integrations.doOnPreDraw { target ->
                if (target.isShown && target.isEnabled && target.hasWindowFocus()) {
                    target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
                }
            }
        } else if (!isInTouchMode) {
            integrations.requestFocus()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // A floating window can be narrower than two segments plus the centered launcher.
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val stacked = width < 2 * (edge + 2 * actionWidth) + style.dp(48)
        val params = actions.layoutParams as LayoutParams
        val navigationWidth = (if (apps.visibility == GONE) 0 else actionWidth) +
            (if (browser.visibility == GONE) 0 else actionWidth)
        val rowTop = if (stacked) barHeight else (barHeight - actionWidth) / 2
        val navigationFitsBesideBadge = width >= 2 * (edge + navigationWidth) + style.dp(48)
        (navigation.layoutParams as LayoutParams).topMargin =
            if (navigationFitsBesideBadge) (barHeight - actionWidth) / 2 else rowTop
        params.topMargin = if (!navigationFitsBesideBadge && navigationWidth > 0 && width < 2 * edge + navigationWidth + 2 * actionWidth) {
            rowTop + actionWidth
        } else rowTop
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

internal fun integrationsHeader(context: Context, style: PhoneStyle, back: () -> Unit): View {
    val theme = style.reverbTheme
    val title = theme.paragraph(context, context.getString(R.string.rc_settings_integrations),
        style.appearance.toolbars.centeredTitleRole).apply { isAccessibilityHeading = true }
    return ReverbTitledTopBarLayout(context, style.textDensity.density, theme.palette,
        style.toolbarIcon(R.drawable.rc_back, context.getString(R.string.rc_back_to_control), back),
        title, View(context).apply { visibility = View.INVISIBLE })
}
