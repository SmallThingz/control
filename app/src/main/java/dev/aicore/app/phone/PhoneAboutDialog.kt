package dev.aicore.app.phone

import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import dev.aicore.app.BuildConfig
import dev.aicore.app.R

import smallthingz.ui.components.*
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode

internal class PhoneAboutDialog(
    anchor: View,
    onUserDismiss: () -> Unit,
    onWindowDismissed: () -> Unit,
) : AutoCloseable {
    private val dialog = PhoneStyle(anchor.context).informationalSheet(
        anchor,
        anchor.resources.getString(R.string.rc_about_control),
        NativeDialogEdge.TOP,
        onUserDismiss,
    ).apply {
        val repositoryInput = bindContent(this)
        ViewCompat.setAccessibilityPaneTitle(contentView, context.getString(R.string.rc_about_control))
        setOnDismissListener {
            try {
                repositoryInput.close()
            } finally {
                onWindowDismissed()
            }
        }
    }

    fun show() = dialog.show()

    override fun close() = dialog.dismiss()

    private fun bindContent(sheet: NativeActionSheet): NativeAndroidInteropNode {
        val context = sheet.context
        val style = PhoneStyle(context)
        val colors = style.colors
        val panel = style.appearance.modals.floating
        val header = FrameLayout(context).apply {
            val brandSize = style.dp(panel.brandSizeDp)
            addView(style.brandMark(), FrameLayout.LayoutParams(brandSize, brandSize, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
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
            fun append(child: View, gapDp: Float = 0f) {
                addView(child, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(gapDp) })
            }
            append(header)
            append(title, panel.headingGapDp)
            append(version, panel.summaryGapDp)
            append(link, panel.linkGapDp)
            append(error, panel.errorGapDp)
        }
        val repositoryInput = NativeAndroidInteropNode(repository, NativeAndroidInteropRequests())
        val repositoryHit = sheet.contentContext.hit(repository, listOf(repositoryInput))
        sheet.setContent(body, View(context), listOf(repositoryHit), scrollable = true)
        return repositoryInput
    }

    private companion object {
        const val PROJECT_REPOSITORY = "ItsMeSamey/control"
    }
}
