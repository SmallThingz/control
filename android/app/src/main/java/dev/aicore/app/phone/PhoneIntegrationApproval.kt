package dev.aicore.app.phone

import android.app.Activity
import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import dev.aicore.app.R
import dev.aicore.app.phone.mcp.AndroidMcpApprovalClient
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpIntegration
import dev.aicore.app.phone.mcp.normalizeAndroidMcpDescription
import smallthingz.ui.components.NativeDialogEdge
import smallthingz.ui.components.NativePermissionDialog
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class PhoneIntegrationOffer(
    val action: PhoneAction,
    val provider: AndroidMcpIntegration,
    val appControlGeneration: Long = 0L,
)

internal typealias PhoneProviderConsentPreparation =
    (allowed: () -> Boolean, holdForConsent: () -> Unit, complete: (String?) -> Unit) -> Unit

internal class PhoneIntegrationApproval(
    private val activity: Activity,
    private val client: AndroidMcpApprovalClient,
    private val visible: () -> Boolean,
) {
    constructor(activity: Activity, visible: () -> Boolean) :
        this(activity, AndroidMcpClient.get(activity), visible)

    private enum class WriteState { PENDING, CLAIMED, SETTLED, WITHDRAWN }

    private class Attempt(val allowed: () -> Boolean, val done: (String?) -> Unit) {
        val write = AtomicReference(WriteState.PENDING)
        val foreground = AtomicBoolean(false)
        var withdrawalRequested = false
        var prepareWhenFocused: PhoneIntegrationPreparation? = null
        var request: AndroidMcpEnableRequest? = null
        var consentCode: Int? = null
        var disableDialog: NativePermissionDialog? = null
        var waiting = false
        var consentReturned = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = newIdleSerialWorker()
    private val workerCloseLock = Any()
    private var cancelGeneration = 0L
    private var disableGeneration = 0L
    private var closed = false
    private var attempt: Attempt? = null

    fun refresh(session: PhoneSession?, reviewedOffer: PhoneIntegrationOffer? = null) {
        refresh(session?.integrationOffer, reviewedOffer) { offer, prepare -> session?.beginProviderConsent(offer, prepare) }
    }

    internal fun refresh(offer: PhoneIntegrationOffer?, reviewedOffer: PhoneIntegrationOffer? = null,
        begin: (PhoneIntegrationOffer, PhoneProviderConsentPreparation) -> Unit) {
        if (closed) return
        val current = attempt
        if (current != null) {
            if (current.withdrawalRequested) return
            if (!current.allowed()) {
                withdraw(current)
                return
            }
            if (current.disableDialog != null) {
                if (!visible() || !activity.phoneActionUnlocked()) withdraw(current)
                return
            }
            val focused = canLaunch()
            current.foreground.set(focused)
            current.prepareWhenFocused?.onHostFocus(focused)
            if (focused && current.consentReturned) verify(current)
            return
        }
        if (!canLaunch()) {
            disableGeneration++
            return
        }
        if (offer == null || (reviewedOffer != null && reviewedOffer !== offer)) return
        val cancellation = cancelGeneration
        val generation = disableGeneration
        var claimDelivered = false
        begin(offer) { allowed, holdForConsent, complete ->
            if (claimDelivered) return@begin
            claimDelivered = true
            if (cancellation != cancelGeneration ||
                (offer.action.providerRequest is PhoneMcpProviderRequest.RequestDisable && generation != disableGeneration)) {
                complete("provider_forbidden")
                return@begin
            }
            prepare(offer, allowed, holdForConsent, userReviewed = reviewedOffer === offer, done = complete)
        }
    }

    // Only the local user can answer an integration consent prompt.
    @Suppress("UNUSED_PARAMETER")
    fun canRespondAsAgent(offer: PhoneIntegrationOffer): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun respondAsAgent(offer: PhoneIntegrationOffer, accept: Boolean): Boolean = false

    /** Continuation invoked after the session claims a provider-consent offer. */
    internal fun prepare(offer: PhoneIntegrationOffer, allowed: () -> Boolean,
        holdForConsent: () -> Unit, done: (String?) -> Unit) =
        prepare(offer, allowed, holdForConsent, userReviewed = false, done = done)

    private fun prepare(offer: PhoneIntegrationOffer, allowed: () -> Boolean,
        holdForConsent: () -> Unit, userReviewed: Boolean, done: (String?) -> Unit) {
        if (closed || attempt != null || !visible() || !allowed() || !activity.phoneActionUnlocked()) {
            done("provider_forbidden")
            return
        }
        val current = Attempt(allowed, done)
        attempt = current
        val focused = canLaunch()
        val disable = offer.action.providerRequest as? PhoneMcpProviderRequest.RequestDisable
        if (disable != null) {
            if (!focused || disable.provider != offer.provider.id) finish(current, "provider_forbidden")
            else runCatching { showDisable(current, offer.provider, disable, holdForConsent) }
                .onFailure { finish(current, error(it)) }
            return
        }
        current.foreground.set(focused)
        current.prepareWhenFocused = PhoneIntegrationPreparation(allowed) {
            prepareProvider(current, offer, holdForConsent, userReviewed)
        }.also { it.onHostFocus(focused) }
    }

    private fun showDisable(current: Attempt, provider: AndroidMcpIntegration,
        request: PhoneMcpProviderRequest.RequestDisable, holdForReceipt: () -> Unit) {
        val packageName = requireNotNull(ComponentName.unflattenFromString(provider.id)).packageName
        val style = PhoneStyle(activity)
        val body = object : LinearLayout(activity) {
            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (!hasWindowFocus && attempt === current) withdraw(current)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            addView(style.text(phoneIntegrationLabel(provider.label, packageName)))
            addView(style.text(packageName, secondary = true))
            addView(style.text(activity.getString(R.string.integration_disable_effect)))
        }
        fun admitted() = Looper.myLooper() == main.looper && attempt === current && !closed &&
            current.allowed() && visible() && body.isAttachedToWindow && body.hasWindowFocus() &&
            activity.phoneActionUnlocked()
        fun releaseDialog() {
            if (attempt !== current) return
            attempt = null
            current.disableDialog?.dismiss()
            current.disableDialog = null
        }
        val decision = PhoneDisableDecision(::admitted, { receipt ->
            if (current.write.compareAndSet(WriteState.CLAIMED, WriteState.SETTLED)) {
                releaseDialog()
                current.done(receipt)
            } else finish(current, receipt)
        }) { complete ->
            client.disableApprovedRoute(provider.id, provider.identity, request.routeRef, {
                // Synchronous final admission under the route lock. Keep the claimed receipt
                // alive across Activity pause without allowing another decision on this dialog.
                if (admitted() && current.write.compareAndSet(WriteState.PENDING, WriteState.CLAIMED)) {
                    holdForReceipt()
                    true
                } else false
            }) { result ->
                main.post { complete(result.exceptionOrNull()?.let(::error)) }
            }
            if (current.write.get() == WriteState.CLAIMED) releaseDialog()
        }
        // The shared permission window filters obscured gestures and owns focus while visible.
        current.disableDialog = NativePermissionDialog(activity, style.reverbTheme.controlTheme,
            style.requestIcon(), activity.getString(R.string.app_name),
            activity.getString(R.string.integration_disable_title),
            activity.getString(R.string.agent_requests_reject), activity.getString(R.string.agent_requests_approve),
            scopeBody = body, onDeny = decision::deny, onCancel = decision::deny, onAllow = decision::allow)
        current.disableDialog?.showAtEdge(NativeDialogEdge.BOTTOM)
    }

    private fun prepareProvider(current: Attempt, offer: PhoneIntegrationOffer, holdForConsent: () -> Unit,
        userReviewed: Boolean) {
        fun admitted() = admitted(current)
        worker.execute {
            val prepared = runCatching {
                if (client.verifyExistingEnable(offer.provider, ::admitted)) null
                else client.prepareEnable(offer.provider, ::admitted)
            }
            main.post {
                val request = prepared.getOrNull()
                if (attempt !== current || !admitted()) {
                    if (attempt === current) {
                        current.request = request
                        finish(current, "provider_forbidden")
                    } else request?.let(client::retireEnable)
                    return@post
                }
                if (request == null) {
                    finish(current, prepared.exceptionOrNull()?.let(::error))
                    return@post
                }
                current.request = request
                // OFF can retire the selection after preparation posts this callback.
                if (!client.isCurrentEnable(request)) {
                    finish(current, "provider_disabled")
                    return@post
                }
                if (request.consent == null) verify(current)
                else {
                    val code = PhoneProviderConsentRequestCodes.approval(nextConsentCode++)
                    current.consentCode = code
                    current.waiting = true
                    holdForConsent()
                    runCatching { activity.launchProviderConsent(request, code, resumed = visible(), userReviewed = userReviewed) }
                        .onFailure { finish(current, error(it)) }
                }
            }
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        if (!PhoneProviderConsentRequestCodes.isApproval(requestCode)) return false
        if (closed) return true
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
            val result = runCatching {
                client.commitApprovedEnable(request, { admitted(current) }) {
                    current.write.compareAndSet(WriteState.PENDING, WriteState.CLAIMED)
                }
            }
            // Queue the receipt before the worker can move on or close can interrupt it.
            synchronized(workerCloseLock) {
                current.write.compareAndSet(WriteState.CLAIMED, WriteState.SETTLED)
                main.post {
                    if (attempt !== current) return@post
                    val completion = when {
                        result.isSuccess && current.write.get() == WriteState.SETTLED -> null
                        current.withdrawalRequested -> "provider_forbidden"
                        else -> error(result.exceptionOrNull())
                    }
                    finish(current, completion)
                }
            }
        }
    }

    private fun admitted(current: Attempt) = current.write.get() == WriteState.PENDING && current.foreground.get() &&
        current.allowed() && activity.phoneActionUnlocked()

    private fun canLaunch() = visible() && activity.hasWindowFocus() && activity.phoneActionUnlocked()

    fun pause() {
        disableGeneration++
        attempt?.let {
            it.foreground.set(false)
            if (!it.waiting && !it.consentReturned) withdraw(it)
        }
    }

    fun cancel() {
        cancelGeneration++
        attempt?.let(::withdraw)
    }

    fun close() {
        if (closed) return
        closed = true
        cancel()
        val discarded = synchronized(workerCloseLock) {
            if (attempt?.write?.get() == WriteState.CLAIMED) {
                // The claimed write cannot leave the worker while we discard queued work.
                val queued = mutableListOf<Runnable>()
                worker.queue.drainTo(queued)
                worker.shutdown()
                queued
            } else worker.shutdownNow()
        }
        discarded.forEach { (it as? Future<*>)?.cancel(false) }
    }

    private fun withdraw(current: Attempt) {
        current.withdrawalRequested = true
        if (current.write.compareAndSet(WriteState.PENDING, WriteState.WITHDRAWN)) {
            finish(current, "provider_forbidden")
        }
    }

    private fun finish(current: Attempt, error: String?) {
        if (attempt !== current) return
        attempt = null
        current.write.compareAndSet(WriteState.PENDING, WriteState.WITHDRAWN)
        current.disableDialog?.dismiss()
        current.disableDialog = null
        current.prepareWhenFocused = null
        current.request?.let(client::retireEnable)
        current.done(error)
    }

    private fun error(failure: Throwable?) = (failure as? AndroidMcpException)?.code ?: "provider_unavailable"

    companion object {
        private var nextConsentCode = 0
    }
}

/** Installed labels are plain, bounded code points; an empty label never hides its identity. */
internal fun phoneIntegrationLabel(label: String, fallback: String): String {
    val normalized = normalizeAndroidMcpDescription(label)
    val result = StringBuilder()
    var index = 0
    var characters = 0
    while (index < normalized.length && characters < 64) {
        val codePoint = normalized.codePointAt(index)
        index += Character.charCount(codePoint)
        // Keep the approval's existing format-character exclusion without splitting surrogate pairs.
        if (Character.getType(codePoint) == Character.FORMAT.toInt()) continue
        result.appendCodePoint(codePoint)
        characters++
    }
    return result.toString().trim().ifEmpty { fallback }
}

/** Provider text stays plain, attributed data after Control's disclosure or installed identity. */
internal fun withPhoneIntegrationDescription(
    content: String,
    description: String,
    attribute: (String) -> String,
): String {
    val normalized = normalizeAndroidMcpDescription(description)
    return if (normalized.isEmpty()) content else "$content\n\n${attribute(normalized)}"
}

/** Starts provider preparation once, after the host window regains focus. */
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
