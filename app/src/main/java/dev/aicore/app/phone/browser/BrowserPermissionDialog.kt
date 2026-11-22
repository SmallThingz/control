package dev.aicore.app.phone.browser

import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeFloatingPanelSurface

internal fun browserPermissionDialog(
    anchor: View,
    style: PhoneStyle,
    origin: String,
    permissions: Set<BrowserSitePermission>,
    dismiss: () -> Unit,
    block: () -> Unit,
    allow: () -> Unit,
): NativeFloatingDialog {
    val title = anchor.context.getString(R.string.browser_site_permission_prompt)
    return NativeFloatingDialog(anchor, style.textDensity.density, dismiss) { context, _, _ ->
        val dialogStyle = PhoneStyle(context)
        val panel = dialogStyle.appearance.modals.floating
        val blockButton = dialogStyle.button(context.getString(R.string.browser_block), action = block).apply {
            filterTouchesWhenObscured = true
        }
        val allowButton = dialogStyle.button(context.getString(R.string.browser_allow), primary = true, action = allow).apply {
            filterTouchesWhenObscured = true
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val horizontal = dialogStyle.dp(panel.horizontalPaddingDp)
            setPaddingRelative(horizontal, dialogStyle.dp(panel.topPaddingDp), horizontal, dialogStyle.dp(panel.bottomPaddingDp))
            addView(dialogStyle.text(title, heading = true, role = panel.titleRole))
            addView(dialogStyle.text(origin, secondary = true).apply { textDirection = View.TEXT_DIRECTION_LTR })
            addView(dialogStyle.text(permissions.joinToString { context.getString(it.label) }).apply {
                setPaddingRelative(0, dialogStyle.dp(8), 0, dialogStyle.dp(8))
            })
            addView(dialogStyle.actionPair(blockButton, allowButton))
        }
        val surface = object : NativeFloatingPanelSurface(context, dialogStyle.textDensity.density, panel, dialogStyle.colors) {
            init { setPanelViewport(ScrollView(context).apply { addView(body) }) }
        }
        ViewCompat.setOnApplyWindowInsetsListener(surface) { _, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            surface.setContentInsets(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        NativeFloatingDialogContent(surface, surface, { ViewCompat.setAccessibilityPaneTitle(surface, title) }, {
            blockButton.close()
            allowButton.close()
        })
    }.apply { setTitle(title) }
}
