package dev.aicore.app.phone

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import smallthingz.ui.reverb.ReverbInformationContent
import smallthingz.ui.reverb.ReverbInformationLink
import smallthingz.ui.reverb.ReverbInformationStep
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetContentContext
import smallthingz.ui.input.phase.NativeViewPointerHitLayout

internal class PhoneTunnelProviderGuide(
    private val context: Context,
    style: PhoneStyle,
    sheet: NativeActionSheetContentContext? = null,
) : AutoCloseable {
    private val content = ReverbInformationContent<GuideLink>(context, style.reverbTheme,
        context.getString(R.string.rc_tunnel_guide_link_unavailable), sheet, ::openLink)
    val view get() = content.view

    fun bind(provider: TunnelProvider, mode: CloudflareConnectionMode = CloudflareConnectionMode.NAMED) {
        content.bind(provider.guideSteps(mode).map { step ->
            ReverbInformationStep(
                context.getString(step.instructions),
                step.link?.let { ReverbInformationLink(it, context.getString(it.label)) },
            )
        })
    }

    fun hitLayouts(sheet: NativeActionSheetContentContext): List<NativeViewPointerHitLayout> = content.hitLayouts(sheet)

    private fun openLink(link: GuideLink): Boolean = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    override fun close() = content.close()
}

internal fun showPhoneTunnelProviderHelp(anchor: View, provider: TunnelProvider,
    mode: CloudflareConnectionMode = CloudflareConnectionMode.NAMED,
) {
    if (!anchor.isAttachedToWindow || !anchor.isShown || !anchor.hasWindowFocus()) return
    val style = PhoneStyle(anchor.context)
    val title = anchor.resources.getString(provider.guideTitle)
    lateinit var dialog: NativeActionSheet
    dialog = style.informationalSheet(anchor, title) { dialog.dismiss() }
    // Keep the sheet body on the same Activity-selected theme as its anchor and chrome.
    val guide = PhoneTunnelProviderGuide(anchor.context, style, dialog.contentContext)
    guide.bind(provider, mode)
    dialog.setContent(guide.view, View(anchor.context), guide.hitLayouts(dialog.contentContext), scrollable = true)
    ViewCompat.setAccessibilityPaneTitle(dialog.contentView, title)
    val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = dialog.dismiss()
    }
    dialog.setTitle(title)
    dialog.setOnDismissListener {
        anchor.removeOnAttachStateChangeListener(detach)
        guide.close()
    }
    anchor.addOnAttachStateChangeListener(detach)
    try {
        dialog.show()
    } catch (_: WindowManager.BadTokenException) {
        anchor.removeOnAttachStateChangeListener(detach)
        dialog.dismiss()
        guide.close()
    }
}

private val TunnelProvider.guideTitle: Int
    get() = when (this) {
        TunnelProvider.LOCAL -> R.string.rc_tunnel_local
        TunnelProvider.CHATGPT -> R.string.rc_tunnel_guide_chatgpt_title
        TunnelProvider.CLOUDFLARE -> R.string.rc_tunnel_guide_cloudflare_title
    }

private data class GuideLink(val label: Int, val url: String)
private data class GuideStep(val instructions: Int, val link: GuideLink? = null)

private val chatGptGuide = listOf(
    GuideStep(R.string.rc_tunnel_guide_chatgpt_tunnel, GuideLink(
        R.string.rc_tunnel_guide_open_platform_tunnels,
        "https://platform.openai.com/settings/organization/tunnels",
    )),
    GuideStep(R.string.rc_tunnel_guide_chatgpt_key, GuideLink(
        R.string.rc_tunnel_guide_open_platform_keys, "https://platform.openai.com/api-keys",
    )),
    GuideStep(R.string.rc_tunnel_guide_chatgpt_apply),
    GuideStep(R.string.rc_tunnel_guide_chatgpt_plugin, GuideLink(
        R.string.rc_tunnel_guide_open_chatgpt_plugins,
        "https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt",
    )),
)

private val cloudflareGuide = listOf(
    GuideStep(R.string.rc_cloudflare_sign_in_hint),
    GuideStep(R.string.rc_cloudflare_setup_choose_help),
    GuideStep(R.string.rc_cloudflare_setup_apply_help),
    GuideStep(R.string.rc_cloudflare_setup_connect_help, GuideLink(
        R.string.rc_tunnel_guide_open_chatgpt_plugins,
        "https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt",
    )),
    GuideStep(R.string.rc_cloudflare_setup_cleanup_help),
)

private val cloudflareQuickGuide = listOf(
    GuideStep(R.string.rc_cloudflare_quick_help),
    GuideStep(R.string.rc_cloudflare_quick_connect, GuideLink(
        R.string.rc_tunnel_guide_open_chatgpt_plugins,
        "https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt",
    )),
)

private fun TunnelProvider.guideSteps(mode: CloudflareConnectionMode): List<GuideStep> = when (this) {
        TunnelProvider.LOCAL -> listOf(GuideStep(R.string.rc_local_guide_bind),
            GuideStep(R.string.rc_local_guide_forward), GuideStep(R.string.rc_local_guide_connect))
        TunnelProvider.CHATGPT -> chatGptGuide
        TunnelProvider.CLOUDFLARE -> if (mode == CloudflareConnectionMode.QUICK) cloudflareQuickGuide else cloudflareGuide
    }
