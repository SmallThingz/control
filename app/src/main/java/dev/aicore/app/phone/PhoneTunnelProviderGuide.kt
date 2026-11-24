package dev.aicore.app.phone

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetContentContext
import smallthingz.ui.components.NativeClickableRow
import smallthingz.ui.input.phase.NativeClickPhaseNode
import smallthingz.ui.input.phase.NativeViewPointerHitLayout
import smallthingz.ui.text.NativeTypographyRole

internal class PhoneTunnelProviderGuide(
    private val context: Context,
    private val style: PhoneStyle,
    private val sheet: NativeActionSheetContentContext? = null,
) : AutoCloseable {
    private val error = style.text(secondary = true).apply {
        visibility = View.GONE
        setText(R.string.rc_tunnel_guide_link_unavailable)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val links = mutableListOf<ProviderGuideLink>()
    private var provider: TunnelProvider? = null

    val view = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun bind(provider: TunnelProvider) {
        if (this.provider == provider) return
        this.provider = provider
        view.removeAllViews()
        links.clear()
        error.visibility = View.GONE
        provider.guideSteps.forEachIndexed { index, step ->
            val instructions = style.text(role = NativeTypographyRole.BODY_MEDIUM).apply {
                text = if (step.instructions == R.string.rc_tunnel_guide_cloudflare_route) {
                    context.getString(step.instructions, PhoneRuntimeEndpoints.current.mcpOrigin)
                } else context.getString(step.instructions)
            }
            view.addView(instructions, LinearLayout.LayoutParams(-1, -2).apply {
                if (index > 0) topMargin = style.dp(12)
            })
            step.link?.let { destination ->
                val link = ProviderGuideLink(context, style, destination.label, { sheet?.inputRoot }) {
                    openLink(destination)
                }
                links.add(link)
                view.addView(link, LinearLayout.LayoutParams(-2, -2))
            }
        }
        view.addView(error, LinearLayout.LayoutParams(-1, -2))
    }

    fun hitLayouts(sheet: NativeActionSheetContentContext): List<NativeViewPointerHitLayout> =
        links.map { link ->
            sheet.hit(link, listOf(NativeClickPhaseNode(link, link.nativeClickEndpoint, sheet.interestedParent)))
        }

    private fun openLink(link: GuideLink) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link.url))
        val opened = try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        error.visibility = if (opened) View.GONE else View.VISIBLE
    }

    override fun close() {
        view.removeAllViews()
        links.clear()
        provider = null
    }
}

private class ProviderGuideLink(
    context: Context,
    style: PhoneStyle,
    labelRes: Int,
    inputRoot: () -> View?,
    private val open: () -> Unit,
) : NativeClickableRow(context, inputRoot) {
    private val label = style.text(role = NativeTypographyRole.BODY_MEDIUM).apply {
        setText(labelRes)
        setTextColor(style.colors.primary)
        paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
        gravity = Gravity.CENTER_VERTICAL
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        addView(label)
        contentDescription = label.text.toString()
        minimumHeight = style.dp(48)
        filterTouchesWhenObscured = true
        bindAction(enabled = true, ink = style.colors.primary)
    }

    override val hasRowAction: Boolean get() = true
    override fun activateRow() = open()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureChild(label, widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(resolveSize(label.measuredWidth, widthMeasureSpec),
            resolveSize(maxOf(label.measuredHeight, suggestedMinimumHeight), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val labelTop = (height - label.measuredHeight) / 2
        label.layout(0, labelTop, label.measuredWidth, labelTop + label.measuredHeight)
        layoutRowIndication()
    }
}

internal fun showPhoneTunnelProviderHelp(anchor: View, provider: TunnelProvider) {
    if (!anchor.isAttachedToWindow || !anchor.isShown || !anchor.hasWindowFocus()) return
    val style = PhoneStyle(anchor.context)
    val title = anchor.resources.getString(provider.guideTitle)
    val modals = style.appearance.modals
    val sheetStyle = modals.actionSheetStyle(style.textDensity, style.fontResolver, style.colors).let {
        it.copy(recipe = it.recipe.copy(actionsGapDp = 0f))
    }
    lateinit var dialog: NativeActionSheet
    dialog = NativeActionSheet(
        anchor = anchor,
        initialStyle = sheetStyle,
        title = title,
        onDismiss = { dialog.dismiss() },
        statusBarProtection = modals.statusBar.copy(darkIcons = !style.dark).create(style.colors),
    )
    val guide = PhoneTunnelProviderGuide(dialog.context, PhoneStyle(dialog.context), dialog.contentContext)
    guide.bind(provider)
    dialog.setContent(guide.view, View(dialog.context), guide.hitLayouts(dialog.contentContext), scrollable = true)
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
)

private val cloudflareGuide = listOf(
    GuideStep(R.string.rc_tunnel_guide_cloudflare_tunnel, GuideLink(
        R.string.rc_tunnel_guide_open_cloudflare_tunnels, "https://dash.cloudflare.com/?to=/:account/tunnels",
    )),
    GuideStep(R.string.rc_tunnel_guide_cloudflare_route, GuideLink(
        R.string.rc_tunnel_guide_open_cloudflare_route,
        "https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/get-started/create-remote-tunnel/#2a-publish-an-application",
    )),
    GuideStep(R.string.rc_tunnel_guide_cloudflare_apply),
    GuideStep(R.string.rc_tunnel_guide_cloudflare_client),
)

private val TunnelProvider.guideSteps: List<GuideStep>
    get() = when (this) {
        TunnelProvider.CHATGPT -> chatGptGuide
        TunnelProvider.CLOUDFLARE -> cloudflareGuide
    }
