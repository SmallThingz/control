package dev.aicore.app.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.R
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeFloatingPanelSurface

internal class PhoneTunnelProviderGuide(context: Context, style: PhoneStyle) : AutoCloseable {
    private val instructions = style.text(secondary = true)
    private val error = style.text(secondary = true).apply {
        visibility = View.GONE
        setText(R.string.rc_tunnel_guide_link_unavailable)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var provider = TunnelProvider.CHATGPT
    private val link = style.button(context.getString(R.string.rc_tunnel_guide_open_documentation)) {
        val opened = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(provider.guideUrl)))
        }.isSuccess
        error.visibility = if (opened) View.GONE else View.VISIBLE
    }.apply { filterTouchesWhenObscured = true }

    val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(instructions, LinearLayout.LayoutParams(-1, -2))
        addView(NativeButtonTouchTarget(link), LinearLayout.LayoutParams(-2, -2))
        addView(error, LinearLayout.LayoutParams(-1, -2))
    }

    fun bind(provider: TunnelProvider) {
        if (this.provider != provider) {
            this.provider = provider
            error.visibility = View.GONE
        }
        val text = view.resources.getText(provider.guideInstructions)
        if (!text.contentEquals(instructions.text)) instructions.text = text
    }

    override fun close() = link.close()
}

internal fun showPhoneTunnelProviderHelp(anchor: View, provider: TunnelProvider) {
    if (!anchor.isAttachedToWindow || !anchor.isShown || !anchor.hasWindowFocus()) return
    val style = PhoneStyle(anchor.context)
    val title = anchor.resources.getString(provider.guideTitle)
    lateinit var dialog: NativeFloatingDialog
    val edge = NativeDialogEdge.fromTrigger(anchor)
    dialog = NativeFloatingDialog(
        anchor,
        style.textDensity.density,
        { dialog.dismiss() },
        statusBarProtection = style.appearance.modals.statusBar.copy(darkIcons = !style.dark).create(style.colors),
        shadowDp = style.appearance.modals.floating.shadowDp,
        entryEdge = edge,
    ) { context, _, dismiss ->
        val dialogStyle = PhoneStyle(context)
        val panel = dialogStyle.appearance.modals.floating
        val guide = PhoneTunnelProviderGuide(context, dialogStyle).apply { bind(provider) }
        val close = dialogStyle.button(context.getString(R.string.rc_about_close), action = dismiss)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val horizontal = dialogStyle.dp(panel.horizontalPaddingDp)
            setPaddingRelative(horizontal, dialogStyle.dp(panel.topPaddingDp), horizontal, dialogStyle.dp(panel.bottomPaddingDp))
            addView(dialogStyle.text(title, heading = true, role = panel.titleRole))
            addView(guide.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dialogStyle.dp(panel.summaryGapDp) })
            addView(NativeButtonTouchTarget(close), LinearLayout.LayoutParams(-2, -2))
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
            try { guide.close() } finally { close.close() }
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
        dialog.dismiss()
    }
}

private val TunnelProvider.guideTitle: Int
    get() = when (this) {
        TunnelProvider.CHATGPT -> R.string.rc_tunnel_guide_chatgpt_title
        TunnelProvider.CLOUDFLARE -> R.string.rc_tunnel_guide_cloudflare_title
    }

private val TunnelProvider.guideInstructions: Int
    get() = when (this) {
        TunnelProvider.CHATGPT -> R.string.rc_tunnel_guide_chatgpt_steps
        TunnelProvider.CLOUDFLARE -> R.string.rc_tunnel_guide_cloudflare_steps
    }

private val TunnelProvider.guideUrl: String
    get() = when (this) {
        TunnelProvider.CHATGPT -> "https://developers.openai.com/api/docs/guides/secure-mcp-tunnels"
        TunnelProvider.CLOUDFLARE -> "https://developers.cloudflare.com/tunnel/get-started/"
    }
