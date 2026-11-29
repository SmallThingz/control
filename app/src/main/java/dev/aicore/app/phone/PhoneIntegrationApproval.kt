package dev.aicore.app.phone

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.aicore.app.R
import dev.aicore.app.phone.mcp.AndroidMcpApprovalClient
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpIntegration
import dev.aicore.app.phone.mcp.normalizeAndroidMcpDescription
import smallthingz.ui.reverb.ReverbConfirmationSheet
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class PhoneIntegrationOffer(
    val action: PhoneAction,
    val provider: AndroidMcpIntegration,
    val expiresAt: Long,
)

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
        var waiting = false
        var consentReturned = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = newIdleSerialWorker()
    private val workerCloseLock = Any()
    private var closed = false
    private var dialog: ReverbConfirmationSheet? = null
    private var displayed: PhoneIntegrationOffer? = null
    private var attempt: Attempt? = null

    fun refresh(session: PhoneSession?) {
        if (closed) return
        val offer = session?.integrationOffer
        if (displayed !== offer || !visible() || !activity.phoneActionUnlocked()) dismiss()
        val current = attempt
        if (current != null) {
            if (current.withdrawalRequested) return
            if (!current.allowed()) {
                withdraw(current)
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
        val label = phoneIntegrationLabel(offer.provider.label, offer.provider.id)
        val disclosure = activity.getString(R.string.rc_mcp_approval_body, label, offer.provider.id)
        val message = withPhoneIntegrationDescription(disclosure, offer.provider.description) { description ->
            activity.getString(R.string.rc_mcp_provider_description, description)
        }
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
        runCatching {
            displayed = offer
            val prompt = ReverbConfirmationSheet(anchor, PhoneStyle(activity).reverbTheme,
                title, message, activity.getString(R.string.rc_mcp_approval_reject),
                activity.getString(R.string.rc_mcp_approval_accept),
                onCancel = { respond(false) }, onConfirm = { respond(true) })
            dialog = prompt
            prompt.show()
        }.onFailure {
            session.integrationPromptUnavailable(offer)
            if (displayed === offer) dismiss()
        }
    }

    fun canRespondAsAgent(offer: PhoneIntegrationOffer): Boolean =
        displayed === offer && visible() && activity.phoneActionUnlocked() && dialog?.canRespond == true

    fun respondAsAgent(offer: PhoneIntegrationOffer, accept: Boolean): Boolean =
        canRespondAsAgent(offer) && dialog?.respond(accept) == true

    /** Continuation invoked after the session claims an accepted offer. */
    internal fun prepare(offer: PhoneIntegrationOffer, allowed: () -> Boolean,
        holdForConsent: () -> Unit, done: (String?) -> Unit) {
        if (closed || attempt != null || !visible() || !allowed() || !activity.phoneActionUnlocked()) {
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
                val consent = request.consent
                if (consent == null) verify(current)
                else {
                    val code = PhoneProviderConsentRequestCodes.approval(nextConsentCode++)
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
        dismiss()
        attempt?.let {
            it.foreground.set(false)
            if (!it.waiting && !it.consentReturned) withdraw(it)
        }
    }

    fun cancel() {
        dismiss()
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

    private fun dismiss() {
        val previous = dialog
        dialog = null
        displayed = null
        if (previous != null) runCatching(previous::close)
    }

    private fun finish(current: Attempt, error: String?) {
        if (attempt !== current) return
        attempt = null
        current.write.compareAndSet(WriteState.PENDING, WriteState.WITHDRAWN)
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
