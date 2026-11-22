package dev.aicore.app.phone

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.aicore.app.R
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpIntegration
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeSurfaceStyle
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal class PhoneIntegrationOffer(
    val action: PhoneAction,
    val provider: AndroidMcpIntegration,
    val expiresAt: Long,
)

internal class PhoneIntegrationApproval(private val activity: Activity, private val visible: () -> Boolean) {
    private class Attempt(val allowed: () -> Boolean, val done: (String?) -> Unit) {
        val active = AtomicBoolean(true)
        val foreground = AtomicBoolean(false)
        var prepareWhenFocused: PhoneIntegrationPreparation? = null
        var request: AndroidMcpEnableRequest? = null
        var consentCode: Int? = null
        var waiting = false
        var consentReturned = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val client = AndroidMcpClient.get(activity)
    private var dialog: NativeFloatingDialog? = null
    private var acceptButton: NativeMaterialButtonView? = null
    private var rejectButton: NativeMaterialButtonView? = null
    private var displayed: PhoneIntegrationOffer? = null
    private var attempt: Attempt? = null

    fun refresh(session: PhoneSession?) {
        val offer = session?.integrationOffer
        if (displayed !== offer || !visible() || !activity.phoneActionUnlocked()) dismiss()
        val current = attempt
        if (current != null) {
            if (!current.allowed()) {
                finish(current, "provider_forbidden")
                return
            }
            val focused = canLaunch()
            current.foreground.set(focused)
            current.prepareWhenFocused?.onHostFocus(focused)
            if (focused && current.consentReturned) verify(current)
            return
        }
        if (dialog != null || offer == null || !canLaunch() || session == null) return
        show(session, offer)
    }

    private fun show(session: PhoneSession, offer: PhoneIntegrationOffer) {
        val anchor = activity.window.decorView
        val title = activity.getString(R.string.rc_mcp_approval_title)
        val label = offer.provider.label.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
            .take(64)
        val message = activity.getString(R.string.rc_mcp_approval_body, label, offer.provider.id)
        fun respond(accept: Boolean) {
            if (displayed !== offer || !visible()) return
            val prompt = dialog
            if (accept) {
                session.respondToIntegration(offer, accept = true) { allowed, holdForConsent, complete ->
                    prepare(offer, allowed, holdForConsent, complete)
                }
            } else session.respondToIntegration(offer, accept = false)
            // Session clears its offer before dismissing the window, so focus cannot reopen it.
            if (dialog === prompt) dismiss()
        }
        var shown = false
        runCatching {
            displayed = offer
            val prompt = NativeFloatingDialog(anchor, anchor.resources.displayMetrics.density, { respond(false) }) { context, _, _ ->
                val style = PhoneStyle(context)
                val padding = style.dp(16)
                val palette = style.componentPalette
                val reject = style.button(context.getString(R.string.rc_mcp_approval_reject)) { respond(false) }
                val accept = style.button(context.getString(R.string.rc_mcp_approval_accept), primary = true) {
                    respond(true)
                }.apply { filterTouchesWhenObscured = true }
                rejectButton = reject
                acceptButton = accept
                val content = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padding, padding, padding, padding)
                    addView(style.text(title, heading = true))
                    addView(style.text(message).apply { setPadding(0, style.dp(8), 0, style.dp(12)) })
                    addView(style.actionPair(reject, accept), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
                val surface = NativeSurface(context, NativeSurfaceStyle(palette.raised, outlineColor = palette.outline)).apply {
                    addView(ScrollView(context).apply { addView(content) }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
                val root = FrameLayout(context).apply {
                    setPadding(padding, padding, padding, padding)
                    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                        val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                        view.setPadding(edges.left + padding, edges.top + padding, edges.right + padding, edges.bottom + padding)
                        insets
                    }
                    addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
                NativeFloatingDialogContent(root, surface, {
                    ViewCompat.setAccessibilityPaneTitle(surface, title)
                }, { reject.close(); accept.close() })
            }
            dialog = prompt
            prompt.setTitle(title)
            prompt.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            prompt.setCanceledOnTouchOutside(false)
            prompt.setOnDismissListener { if (shown && dialog === prompt) respond(false) }
            prompt.show()
            shown = true
        }.onFailure {
            session.integrationPromptUnavailable(offer)
            if (displayed === offer) dismiss()
        }
    }

    fun canRespondAsAgent(offer: PhoneIntegrationOffer): Boolean =
        displayed === offer && visible() && activity.phoneActionUnlocked() &&
            dialog?.window?.decorView?.hasWindowFocus() == true && acceptButton?.isShown == true && rejectButton?.isShown == true

    fun respondAsAgent(offer: PhoneIntegrationOffer, accept: Boolean): Boolean {
        if (!canRespondAsAgent(offer)) return false
        val button = if (accept) acceptButton else rejectButton
        return button?.performClick() == true
    }

    private fun prepare(offer: PhoneIntegrationOffer, allowed: () -> Boolean,
        holdForConsent: () -> Unit, done: (String?) -> Unit) {
        if (attempt != null || !visible() || !allowed() || !activity.phoneActionUnlocked()) {
            done("provider_forbidden")
            return
        }
        val current = Attempt(allowed, done)
        attempt = current
        val focused = canLaunch()
        current.foreground.set(focused)
        current.prepareWhenFocused = PhoneIntegrationPreparation(allowed) {
            prepareProvider(current, offer, holdForConsent)
        }.also { it.onHostFocus(focused) }
    }

    private fun prepareProvider(current: Attempt, offer: PhoneIntegrationOffer, holdForConsent: () -> Unit) {
        fun admitted() = admitted(current)
        worker.execute {
            val prepared = runCatching {
                if (client.verifyExistingEnable(offer.provider, ::admitted)) null
                else client.prepareEnable(offer.provider.id, offer.provider.identity, ::admitted)
            }
            main.post {
                val request = prepared.getOrNull()
                if (attempt !== current || !admitted()) {
                    request?.let(client::cancelEnable)
                    if (attempt === current) finish(current, "provider_forbidden")
                    return@post
                }
                if (request == null) {
                    finish(current, prepared.exceptionOrNull()?.let(::error))
                    return@post
                }
                current.request = request
                val consent = request.consent
                if (consent == null) verify(current)
                else {
                    val code = CONSENT_REQUEST_PREFIX or (nextConsentCode++ and CONSENT_REQUEST_MASK)
                    current.consentCode = code
                    current.waiting = true
                    holdForConsent()
                    runCatching { activity.startIntentSenderForResult(consent.intentSender, code, null, 0, 0, 0) }
                        .onFailure { finish(current, error(it)) }
                }
            }
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        if ((requestCode and CONSENT_REQUEST_MASK.inv()) != CONSENT_REQUEST_PREFIX) return false
        val current = attempt?.takeIf { it.waiting && it.consentCode == requestCode } ?: return true
        current.waiting = false
        if (resultCode != Activity.RESULT_OK) finish(current, "provider_denied")
        else {
            current.consentReturned = true
            if (canLaunch()) {
                current.foreground.set(true)
                verify(current)
            }
        }
        return true
    }

    private fun verify(current: Attempt) {
        current.consentReturned = false
        val request = requireNotNull(current.request)
        worker.execute {
            val result = runCatching { client.commitApprovedEnable(request) { admitted(current) } }
            main.post { if (attempt === current) finish(current, result.exceptionOrNull()?.let(::error)) }
        }
    }

    private fun admitted(current: Attempt) = current.active.get() && current.foreground.get() &&
        current.allowed() && activity.phoneActionUnlocked()

    private fun canLaunch() = visible() && activity.hasWindowFocus() && activity.phoneActionUnlocked()

    fun pause() {
        dismiss()
        attempt?.let {
            it.foreground.set(false)
            if (!it.waiting && !it.consentReturned) finish(it, "provider_forbidden")
        }
    }

    fun cancel() {
        dismiss()
        attempt?.let { finish(it, "provider_forbidden") }
    }

    fun close() {
        cancel()
        worker.shutdownNow()
    }

    private fun dismiss() {
        val previous = dialog
        dialog = null
        displayed = null
        acceptButton = null
        rejectButton = null
        if (previous != null) runCatching(previous::dismiss)
    }

    private fun finish(current: Attempt, error: String?) {
        attempt = null
        current.active.set(false)
        current.prepareWhenFocused = null
        current.request?.let(client::cancelEnable)
        current.done(error)
    }

    private fun error(failure: Throwable?) = (failure as? AndroidMcpException)?.code ?: "provider_unavailable"

    companion object {
        private const val CONSENT_REQUEST_PREFIX = 0x6400
        private const val CONSENT_REQUEST_MASK = 0x03ff
        private var nextConsentCode = 0
    }
}

/** Runs a claimed approval once, after the host window regains focus. */
internal class PhoneIntegrationPreparation(private val allowed: () -> Boolean, prepare: () -> Unit) {
    private var pending: (() -> Unit)? = prepare

    fun onHostFocus(focused: Boolean) {
        val prepare = pending ?: return
        if (!allowed()) {
            pending = null
        } else if (focused) {
            pending = null
            prepare()
        }
    }
}

internal class PhoneIntegrationAgentResponse {
    private var lastClickedId: String? = null

    fun dispatch(id: String, offeredGeneration: Long, currentGeneration: Long, click: () -> Boolean) {
        if (id != lastClickedId && offeredGeneration == currentGeneration && click()) lastClickedId = id
    }
}
