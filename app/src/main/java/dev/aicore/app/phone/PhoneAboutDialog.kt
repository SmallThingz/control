package dev.aicore.app.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.BuildConfig
import dev.aicore.app.R

import smallthingz.ui.components.*

internal class PhoneAboutDialog(
    anchor: View,
    onUserDismiss: () -> Unit,
    onWindowDismissed: () -> Unit,
) : AutoCloseable {
    private val style = PhoneStyle(anchor.context)
    private val dialog = NativeFloatingDialog(
        anchor,
        style.textDensity.density,
        onUserDismiss,
        statusBarProtection = style.appearance.modals.statusBar.copy(darkIcons = !style.dark).create(style.colors),
        shadowDp = style.appearance.modals.floating.shadowDp,
        entryEdge = NativeDialogEdge.fromTrigger(anchor),
    ) { context, _, requestDismiss -> content(context, requestDismiss) }.apply {
        setTitle(anchor.resources.getString(R.string.rc_about_control))
        setOnDismissListener { onWindowDismissed() }
    }

    fun show() = dialog.show()

    override fun close() = dialog.dismiss()

    private fun content(context: Context, requestDismiss: () -> Unit): NativeFloatingDialogContent {
        val style = PhoneStyle(context)
        val colors = style.colors
        val panel = style.appearance.modals.floating
        val close = style.icon(R.drawable.rc_material_close, context.getString(R.string.rc_about_close), requestDismiss)
        val header = FrameLayout(context).apply {
            val brandSize = style.dp(panel.brandSizeDp)
            val actionSize = style.dp(panel.actionSizeDp)
            addView(style.brandMark(), FrameLayout.LayoutParams(brandSize, brandSize, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            addView(close, FrameLayout.LayoutParams(actionSize, actionSize, Gravity.TOP or Gravity.END))
        }
        val title = style.text(context.getString(R.string.app_name), heading = true, role = panel.headlineRole).apply {
            gravity = Gravity.CENTER
        }
        val version = style.text(context.getString(R.string.rc_about_version, BuildConfig.VERSION_NAME),
            secondary = true, role = panel.summaryRole).apply {
            gravity = Gravity.CENTER
        }
        val errorText = style.text(context.getString(R.string.rc_control_source_unavailable), role = panel.summaryRole).apply {
            setTextColor(colors.onErrorContainer)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            val recipe = panel.error
            setPaddingRelative(style.dp(recipe.startPaddingDp), style.dp(recipe.verticalPaddingDp),
                style.dp(recipe.endPaddingDp), style.dp(recipe.verticalPaddingDp))
        }
        val error = NativeGroupLayout(context, panel.error.radiusDp).apply {
            setPaletteImmediately(panel.error.fill(colors), android.graphics.Color.TRANSPARENT)
            addRow(errorText, NativeGroupLayout.LayoutParams(-1, -2))
            visibility = View.GONE
        }
        val linkStyle = panel.link
        val linkFill = linkStyle.fill(colors)
        val linkInk = linkStyle.titleColor(colors, style.appearance.typography[panel.titleRole])
        val repository = NativeSettingsRow(context, colors.pageControls.copy(surface = linkFill, content = linkInk),
            NativeSettingsRowStyle(minHeightDp = linkStyle.minimumHeightDp,
                horizontalPaddingDp = linkStyle.horizontalPaddingDp, verticalPaddingDp = linkStyle.verticalPaddingDp,
                iconSizeDp = linkStyle.glyphSizeDp, gapDp = linkStyle.textGapDp, iconRole = NativeTextRole.CONTENT,
                titleTextStyle = style.nativeTextStyle(panel.titleRole), detailTextStyle = style.nativeTextStyle(panel.detailRole),
            )).apply {
            filterTouchesWhenObscured = true
            bind(context.getString(R.string.rc_about_repository), PROJECT_REPOSITORY,
                icon = context.getDrawable(R.drawable.rc_github)) {
                val opened = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$PROJECT_REPOSITORY")))
                }.isSuccess
                error.visibility = if (opened) View.GONE else View.VISIBLE
            }
        }
        val link = NativeGroupLayout(context, linkStyle.radiusDp).apply {
            setPaletteImmediately(linkFill, android.graphics.Color.TRANSPARENT)
            addRow(repository, NativeGroupLayout.LayoutParams(-1, -2))
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val horizontalPadding = style.dp(panel.horizontalPaddingDp)
            setPaddingRelative(horizontalPadding, style.dp(panel.topPaddingDp), horizontalPadding, style.dp(panel.bottomPaddingDp))
            fun append(child: View, gapDp: Float = 0f) {
                addView(child, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(gapDp) })
            }
            append(header)
            append(title, panel.headingGapDp)
            append(version, panel.summaryGapDp)
            append(link, panel.linkGapDp)
            append(error, panel.errorGapDp)
        }
        val surface = object : NativeFloatingPanelSurface(context, style.textDensity.density, panel, colors) {
            init { setPanelViewport(ScrollView(context).apply { addView(body) }) }
        }
        ViewCompat.setOnApplyWindowInsetsListener(surface) { _, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            surface.setContentInsets(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        return NativeFloatingDialogContent(surface, surface, {
            ViewCompat.setAccessibilityPaneTitle(surface, context.getString(R.string.rc_about_control))
            close.post {
                if (close.isAttachedToWindow && close.isShown && !close.isInTouchMode) close.requestFocus()
            }
        }, close::close)
    }

    private companion object {
        const val PROJECT_REPOSITORY = "ItsMeSamey/control"
    }
}
