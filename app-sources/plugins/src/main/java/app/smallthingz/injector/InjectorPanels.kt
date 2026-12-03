package app.smallthingz.injector

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.injector.InjectDesign
import smallthingz.ui.injector.InjectPanelSurface
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import kotlin.math.roundToInt

/** Show the available reason once; use context only when the failure has no useful message. */
internal fun uiFailureReason(error: Throwable, fallback: String): String =
    error.message?.trim()?.takeUnless { it.isEmpty() || it == "Failed requirement." || it == "Check failed." }
        ?: fallback

internal enum class PanelPlacement { BOTTOM, TOP }

/** User cancellation hides first; Function0 retains immediate accepted-action/terminal cleanup. */
internal class InjectorPanelDismissal(
    private val dismissImmediately: () -> Unit,
    private val requestAnimatedDismiss: () -> Unit,
) : () -> Unit {
    fun cancel() = requestAnimatedDismiss()
    override fun invoke() = dismissImmediately()
}

internal open class InjectorPanelContent(context: Context) : LinearLayout(context) {
    private var actionFooter: View? = null
    val footer: View? get() = actionFooter

    init { orientation = VERTICAL }

    fun setFooter(actions: View) {
        check(footer == null) { "A panel retains its footer" }
        check(actions.parent == null) { "Panel footer already has a parent" }
        actionFooter = actions
    }
}

internal class InjectorPanels(private val anchor: View, private val ui: InjectorAppearance) : AutoCloseable {
    private var current: PanelSession? = null
    val isShowing: Boolean get() = current != null

    fun show(title: String, showClose: Boolean = true, manifest: PluginManifest? = null,
        scrollWholeColumn: Boolean = true, buttonPluginMark: Boolean = false,
        placement: PanelPlacement = PanelPlacement.BOTTOM,
        build: (InjectorPanelContent, InjectorPanelDismissal, MutableList<AutoCloseable>) -> Unit) {
        val returnFocus = anchor.rootView.findFocus()
        close()
        val session = PanelSession()
        current = session
        val dismiss = {
            val restoreFocus = current === session
            if (restoreFocus) current = null
            session.close()
            if (restoreFocus && current == null && anchor.isAttachedToWindow && !anchor.isInTouchMode)
                (returnFocus?.takeIf { it.isAttachedToWindow && it.isShown } ?: anchor).requestFocus()
            Unit
        }
        val theme = InjectDesign.windowTheme(Density(anchor.context), createFontFamilyResolver(anchor.context), ui.scheme)
        try {
            if (placement == PanelPlacement.BOTTOM) {
                val context = anchor.context
                val modal = InjectDesign.actionSheet(anchor, theme, title, dismiss)
                session.dismissWindow = modal::dismiss
                // The shared host also fences content actions while the user-requested exit runs.
                modal.setAnimateCloseButton(true)
                val dismissal = InjectorPanelDismissal(dismiss) {
                    if (!session.closed) modal.requestAnimatedDismiss()
                }
                val requests = NativeAndroidInteropRequests()
                val column = object : InjectorPanelContent(context) {
                    override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
                        requests.request(disallow)
                        super.requestDisallowInterceptTouchEvent(disallow)
                    }
                }
                manifest?.let {
                    column.addView(pluginIdentity(context, ui, it, title,
                        buttonSurface = buttonPluginMark, showTitle = false),
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            bottomMargin = (modal.style.recipe.bodyGapDp * theme.density.density).roundToInt()
                        })
                }
                build(column, dismissal, session.owned)
                val footer = column.footer ?: column.getChildAt(column.childCount - 1)
                    ?.takeIf { it is SettingsActionPair }?.also(column::removeView)
                val actions = footer ?: Space(context)
                val bodyInput = NativeAndroidInteropNode(column, requests)
                val actionInput = NativeAndroidInteropNode(actions, NativeAndroidInteropRequests())
                session.owned += bodyInput
                session.owned += actionInput
                val host = modal.contentContext
                val bodyHits = listOf(host.hit(column, listOf(bodyInput)))
                val actionHits = listOf(host.hit(actions, listOf(actionInput)))
                if (footer != null) {
                    modal.setContentWithPinnedActions(column, actions, bodyHits, actionHits)
                } else {
                    modal.setContent(column, actions, bodyHits + actionHits, scrollable = scrollWholeColumn)
                }
                if (!session.closed) modal.show()
            } else {
                val recipe = InjectDesign.floatingWindowRecipe
                val density = theme.density.density
                val modal = NativeFloatingDialog(anchor, density, onDismiss = dismiss,
                    statusBarProtection = InjectDesign.statusBarProtection(anchor.context, theme), shadowDp = recipe.shadowDp,
                ) { context, _, dismissAnimated ->
                    val dismissal = InjectorPanelDismissal(dismiss) {
                        if (!session.closed) dismissAnimated()
                    }
                    val column = InjectorPanelContent(context).apply {
                        setPadding((recipe.horizontalPaddingDp * density).roundToInt(), (recipe.topPaddingDp * density).roundToInt(),
                            (recipe.horizontalPaddingDp * density).roundToInt(), (recipe.bottomPaddingDp * density).roundToInt())
                    }
                    val viewport = if (scrollWholeColumn) ScrollView(context).apply { ui.bindScrollAppearance(this); addView(column) } else column
                    val surface = InjectPanelSurface(context, theme, viewport)
                    surface.accessibilityPaneTitle = title
                    ViewCompat.setOnApplyWindowInsetsListener(surface) { _, insets ->
                        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
                        surface.setContentInsets(bars.left, bars.top, bars.right, bars.bottom)
                        insets
                    }
                    val heading = manifest?.let { pluginIdentity(context, ui, it, title, buttonSurface = buttonPluginMark) }
                        ?: theme.paragraph(context, title, recipe.headlineRole).apply { isAccessibilityHeading = true }
                    column.addView(heading, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        bottomMargin = (recipe.headingGapDp * density).roundToInt()
                    })
                    build(column, dismissal, session.owned)
                    column.footer?.let { column.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
                    if (showClose) {
                        val closeAction = ui.textButton("Close", MaterialRoundedIcon.Close, dismissal::cancel)
                        session.owned += closeAction
                        column.addView(closeAction.view, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                            gravity = Gravity.END
                        })
                    }
                    NativeFloatingDialogContent.forPanel(surface, bindWindowAccessibility = {}, dispose = session::releaseContent)
                }
                session.dismissWindow = modal::dismiss
                if (!session.closed) modal.show()
            }
        } catch (failure: Throwable) {
            try { dismiss() } catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    override fun close() {
        val previous = current
        current = null
        previous?.close()
    }
}

private class PanelSession : AutoCloseable {
    val owned = mutableListOf<AutoCloseable>()
    var dismissWindow: (() -> Unit)? = null
    var closed = false
        private set

    fun releaseContent() {
        val resources = owned.toList().asReversed()
        owned.clear()
        var failure: Throwable? = null
        resources.forEach {
            try { it.close() } catch (error: Throwable) {
                if (failure == null) failure = error else failure.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }

    override fun close() {
        if (closed) return
        closed = true
        try { dismissWindow?.invoke() } finally { releaseContent() }
    }
}
