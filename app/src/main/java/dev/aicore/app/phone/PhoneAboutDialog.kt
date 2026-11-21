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
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeStatusBarProtection
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeSurfaceStyle

internal class PhoneAboutDialog(
    anchor: View,
    onUserDismiss: () -> Unit,
    onWindowDismissed: () -> Unit,
) : AutoCloseable {
    private val style = PhoneStyle(anchor.context)
    private val dialog = NativeFloatingDialog(
        anchor,
        anchor.resources.displayMetrics.density,
        onUserDismiss,
        statusBarProtection = NativeStatusBarProtection(
            style.background(topBar = true),
            darkIcons = anchor.resources.getBoolean(R.bool.rc_light_bars),
        ),
    ) { context, _, requestDismiss -> content(context, requestDismiss) }.apply {
        setTitle(anchor.resources.getString(R.string.rc_about_control))
        setOnDismissListener { onWindowDismissed() }
    }

    fun show() = dialog.show()

    override fun close() = dialog.dismiss()

    private fun content(context: Context, requestDismiss: () -> Unit): NativeFloatingDialogContent {
        val style = PhoneStyle(context)
        val padding = style.dp(16)
        val palette = style.componentPalette
        val close = style.icon(R.drawable.rc_close, context.getString(R.string.rc_about_close), requestDismiss)
        val mark = style.brandMark()
        val header = NativeCenteredTopBarLayout(context, context.resources.displayMetrics.density,
            navigationView = View(context).apply { visibility = View.GONE },
            titleView = mark,
            actionView = close,
        )
        val title = style.text(context.getString(R.string.app_name), heading = true).apply {
            gravity = Gravity.CENTER
        }
        val version = style.text(context.getString(R.string.rc_about_version, BuildConfig.VERSION_NAME), secondary = true).apply {
            gravity = Gravity.CENTER
        }
        val error = style.text(context.getString(R.string.rc_control_source_unavailable), secondary = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        val repository = NativeSettingsRow(context, palette).apply {
            filterTouchesWhenObscured = true
            bind(context.getString(R.string.rc_about_repository), PROJECT_REPOSITORY,
                icon = context.getDrawable(R.drawable.rc_browser)) {
                val opened = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$PROJECT_REPOSITORY")))
                }.isSuccess
                error.visibility = if (opened) View.GONE else View.VISIBLE
            }
        }
        val link = style.settingsGroup().apply {
            addRow(repository, NativeGroupLayout.LayoutParams(-1, -2))
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(padding, padding, padding, padding)
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addView(title, LinearLayout.LayoutParams(-1, -2))
            addView(version, LinearLayout.LayoutParams(-1, -2))
            addView(link, LinearLayout.LayoutParams(-1, -2).apply { topMargin = padding })
            addView(error, LinearLayout.LayoutParams(-1, -2))
        }
        val surface = NativeSurface(context, NativeSurfaceStyle(palette.raised)).apply {
            addView(ScrollView(context).apply { addView(body) }, FrameLayout.LayoutParams(-1, -2))
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
                insets
            }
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
