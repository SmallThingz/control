package dev.aicore.app.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.aicore.app.R
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpIntegration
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
        var request: AndroidMcpEnableRequest? = null
        var consentCode: Int? = null
        var waiting = false
        var consentReturned = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val client = AndroidMcpClient.get(activity)
    private var dialog: AlertDialog? = null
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
            current.foreground.set(canLaunch())
            if (current.consentReturned && canLaunch()) verify(current)
            return
        }
        if (dialog != null || offer == null || !canLaunch() || session == null) return
        displayed = offer
        dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.rc_mcp_approval_title)
            .setMessage(activity.getString(R.string.rc_mcp_approval_body, offer.provider.label.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
                .take(64), offer.provider.id))
            .setPositiveButton(R.string.rc_mcp_approval_accept) { _, _ ->
                session.respondToIntegration(offer, accept = true) { allowed, holdForConsent, complete ->
                    prepare(offer, allowed, holdForConsent, complete)
                }
            }
            .setNegativeButton(R.string.rc_mcp_approval_reject) { _, _ ->
                session.respondToIntegration(offer, accept = false)
            }
            .setOnCancelListener { session.respondToIntegration(offer, accept = false) }
            .create().also { it.show() }
    }

    fun canRespondAsAgent(offer: PhoneIntegrationOffer): Boolean =
        displayed === offer && visible() && activity.phoneActionUnlocked() &&
            dialog?.window?.decorView?.hasWindowFocus() == true

    fun respondAsAgent(offer: PhoneIntegrationOffer, accept: Boolean) {
        if (!canRespondAsAgent(offer)) return
        val button = if (accept) DialogInterface.BUTTON_POSITIVE else DialogInterface.BUTTON_NEGATIVE
        dialog?.getButton(button)?.performClick()
    }

    private fun prepare(offer: PhoneIntegrationOffer, allowed: () -> Boolean,
        holdForConsent: () -> Unit, done: (String?) -> Unit) {
        if (attempt != null || !canLaunch()) {
            done("provider_forbidden")
            return
        }
        val current = Attempt(allowed, done)
        attempt = current
        current.foreground.set(true)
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
        dialog?.dismiss()
        dialog = null
        displayed = null
    }

    private fun finish(current: Attempt, error: String?) {
        attempt = null
        current.active.set(false)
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
