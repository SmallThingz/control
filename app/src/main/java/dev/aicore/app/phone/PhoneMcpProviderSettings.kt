package dev.aicore.app.phone

import android.app.Activity
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import dev.aicore.app.R
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpProvider
import smallthingz.ui.reverb.ReverbInformationToggle
import smallthingz.ui.reverb.ReverbInformationToggleList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class PhoneMcpProviderSettings(
    private val activity: Activity,
    private val style: PhoneStyle,
    private val consentWorker: Executor,
    private val available: () -> Boolean,
    private val canEdit: () -> Boolean,
    private val onChanged: () -> Unit,
    private val onDraftEdited: () -> Unit,
) : AutoCloseable {
    private enum class Discovery { INITIAL, READY, UNAVAILABLE }
    private enum class EnableStep { PREPARING, WAITING_FOR_CONSENT, CONSENT_RETURNED, COMPLETING }

    private class EnableAttempt(val providerId: String) {
        val admitted = AtomicBoolean(true)
        var step = EnableStep.PREPARING
        var request: AndroidMcpEnableRequest? = null
        var requestCode: Int? = null
    }

    private val client = AndroidMcpClient.get(activity.applicationContext)
    private val main = Handler(Looper.getMainLooper())
    private val rows = linkedMapOf<String, ProviderRow>()
    private val presentation = ReverbInformationToggleList<String>(activity, style.reverbTheme) { id, enabled ->
        val provider = rows[id]?.provider
        if (provider != null && canEdit() && !busy && discovery == Discovery.READY) {
            if (draft.edit(provider.id, provider.enabled, enabled)) onDraftEdited()
            notice = 0
        }
        onChanged()
    }
    val view get() = presentation.view

    private var discovery = Discovery.INITIAL
    private var attempt: EnableAttempt? = null
    private var notice = 0
    private var closed = false
    private val draft = SettingsIntegrationDraft()
    private var applyFinished: ((Map<String, String?>?) -> Unit)? = null
    private val verified = SettingsIntegrationVerification()
    private val discoveryRead = run {
        // A slow package query may outlive this owner. Its worker retains no Activity callback after close.
        val app = activity.applicationContext
        val discoveryClient = client
        val delivery = main
        PhoneMcpProviderDiscovery(
            delivery = Executor { delivery.post(it) },
            read = {
                check(app.getSystemService(UserManager::class.java)?.isUserUnlocked == true)
                discoveryClient.providers()
            },
            onResult = { result ->
                val installed = result.getOrNull()
                discovery = if (installed == null) Discovery.UNAVAILABLE else Discovery.READY
                if (installed != null) publishProviders(installed)
                onChanged()
            },
        )
    }
    val busy get() = applyFinished != null
    val hasDraft get() = draft.isDirty

    fun retainDraft() = draft.retain()

    fun restoreDraft(retained: Map<String, Boolean>) = draft.restore(retained)

    fun discardDraft() {
        draft.clear()
        notice = 0
    }

    fun verifyDraft(finished: (Map<String, String?>?) -> Unit) {
        check(applyFinished == null)
        applyFinished = finished
        verified.clear()
        verifyNext()
    }

    private fun finishVerification(success: Boolean) {
        val finished = applyFinished ?: return
        applyFinished = null
        finished(verified.finish(success))
    }

    private fun verifyNext() {
        if (!hasDraft) {
            finishVerification(true)
            return
        }
        if (!canEdit() || discovery != Discovery.READY) {
            notice = R.string.rc_mcp_provider_unavailable
            finishVerification(false)
            return
        }
        for ((id, enabled) in draft.retain()) {
            if (verified.contains(id)) continue
            val provider = rows[id]?.provider ?: run {
                notice = R.string.rc_mcp_provider_unavailable
                finishVerification(false)
                return
            }
            if (provider.enabled == enabled) continue
            if (enabled) {
                startEnable(id)
                return
            }
            verified.record(id, null)
        }
        finishVerification(true)
    }

    fun refresh(force: Boolean = false) {
        if (closed || !canEdit()) return
        discoveryRead.refresh(force)
    }

    fun render() {
        if (closed) return
        val editable = canEdit()
        if (editable && discovery == Discovery.INITIAL) refresh()
        val current = attempt
        if (editable && current?.step == EnableStep.CONSENT_RETURNED) completeEnable(current)
        val toggleEnabled = available() && !busy && discovery == Discovery.READY
        val items = rows.values.map { entry ->
            val provider = entry.provider
            val pending = current?.providerId == provider.id
            val checked = draft.displayed(provider.id, provider.enabled)
            val state = when {
                pending -> R.string.rc_mcp_provider_waiting
                checked != provider.enabled -> R.string.rc_settings_pending
                provider.enabled -> R.string.rc_mcp_provider_enabled_locally
                else -> 0
            }
            ReverbInformationToggle(provider.id, entry.label, entry.detail,
                checked, toggleEnabled, if (state == 0) null else activity.getString(state), appIcon = entry.icon)
        }
        val message = if (notice != 0) notice else when {
            current != null -> R.string.rc_mcp_provider_waiting
            discovery == Discovery.INITIAL -> R.string.rc_mcp_providers_loading
            discovery == Discovery.UNAVAILABLE -> R.string.rc_mcp_providers_unavailable
            rows.isEmpty() -> R.string.rc_mcp_providers_empty
            else -> 0
        }
        presentation.bind(items, if (message == 0) null else activity.getString(message))
    }

    private fun publishProviders(providers: List<AndroidMcpProvider>) {
        val current = attempt
        if (current != null && providers.none { it.id == current.providerId }) {
            abandonAttempt()
            notice = R.string.rc_mcp_provider_unavailable
            finishVerification(false)
        }
        val previous = rows.toMap()
        val duplicates = providers.groupingBy { it.label to it.packageName }.eachCount()
        rows.clear()
        providers.forEach { provider ->
            rows[provider.id] = (previous[provider.id] ?: ProviderRow(provider)).also {
                it.provider = provider
                it.icon = runCatching { activity.packageManager.getApplicationIcon(provider.packageName) }
                    .getOrElse { activity.packageManager.defaultActivityIcon }
                it.label = phoneIntegrationLabel(provider.label, provider.packageName)
                val identity = if (duplicates.getValue(provider.label to provider.packageName) > 1) provider.id else provider.packageName
                it.detail = withPhoneIntegrationDescription(identity, provider.description) { description ->
                    activity.getString(R.string.rc_mcp_provider_description, description)
                }
            }
        }
    }

    private class ProviderRow(var provider: AndroidMcpProvider) {
        var icon: Drawable? = null
        var label = ""
        var detail = ""
    }

    private fun startEnable(providerId: String) {
        if (closed || !canEdit() || attempt != null || discovery != Discovery.READY ||
            rows[providerId]?.provider?.enabled != false
        ) {
            notice = R.string.rc_mcp_provider_unavailable
            finishVerification(false)
            return
        }
        val next = EnableAttempt(providerId)
        attempt = next
        notice = 0
        onChanged()
        consentWorker.execute {
            if (!next.admitted.get()) return@execute
            val result = runCatching { client.prepareEnable(providerId) }
            main.post {
                val request = result.getOrNull()
                if (attempt !== next || closed || !canEdit()) {
                    request?.let(client::cancelEnable)
                    if (attempt === next) {
                        abandonAttempt()
                        finishVerification(false)
                    }
                    if (!closed) onChanged()
                    return@post
                }
                if (request == null) {
                    fail(next, result.exceptionOrNull())
                    return@post
                }
                next.request = request
                val consent = request.consent
                if (consent == null) {
                    completeEnable(next)
                } else {
                    val requestCode = PhoneProviderConsentRequestCodes.settings(nextRequest.getAndIncrement())
                    next.requestCode = requestCode
                    next.step = EnableStep.WAITING_FOR_CONSENT
                    runCatching { activity.startIntentSenderForResult(consent.intentSender, requestCode, null, 0, 0, 0) }
                        .onFailure { fail(next, it) }
                }
            }
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        if (!PhoneProviderConsentRequestCodes.isSettings(requestCode)) return false
        val current = attempt ?: return true
        if (closed) return true
        when (settingsConsentResult(current.requestCode, requestCode,
            current.step == EnableStep.WAITING_FOR_CONSENT, resultCode == Activity.RESULT_CANCELED)) {
            SettingsConsentResult.IGNORE -> Unit
            SettingsConsentResult.CANCEL -> fail(current, AndroidMcpException("provider_denied"))
            SettingsConsentResult.VERIFY -> {
                current.step = EnableStep.CONSENT_RETURNED
                // A positive result is still no evidence of the provider's grant.
                onChanged()
            }
        }
        return true
    }

    private fun completeEnable(current: EnableAttempt) {
        val request = requireNotNull(current.request)
        current.step = EnableStep.COMPLETING
        consentWorker.execute {
            if (!current.admitted.get()) return@execute
            val result = runCatching { client.verifyEnable(request, current.admitted::get) }
            main.post {
                if (closed || attempt !== current || !current.admitted.get()) return@post
                val identity = result.getOrElse {
                    fail(current, it)
                    return@post
                }
                attempt = null
                client.cancelEnable(request)
                verified.record(current.providerId, identity)
                verifyNext()
                onChanged()
            }
        }
    }

    private fun fail(current: EnableAttempt, error: Throwable?) {
        if (closed || attempt !== current) return
        abandonAttempt()
        notice = when ((error as? AndroidMcpException)?.code) {
            "provider_denied" -> R.string.rc_mcp_provider_denied
            "provider_consent_in_app" -> R.string.rc_mcp_provider_consent_in_app
            "provider_changed" -> R.string.rc_mcp_provider_changed
            else -> R.string.rc_mcp_provider_unavailable
        }
        finishVerification(false)
        refresh(force = true)
        onChanged()
    }

    fun onWindowFocusLost() {
        when (attempt?.step) {
            EnableStep.PREPARING, EnableStep.COMPLETING -> {
                abandonAttempt()
                finishVerification(false)
            }
            else -> Unit
        }
    }

    fun onPause(): Boolean {
        val step = attempt?.step
        val consentHandoff = step == EnableStep.WAITING_FOR_CONSENT || step == EnableStep.CONSENT_RETURNED
        if (!consentHandoff && attempt != null) {
            abandonAttempt()
            finishVerification(false)
        }
        return consentHandoff
    }

    fun leaveSettings() {
        discoveryRead.invalidate()
        discardDraft()
        abandonAttempt()
        applyFinished = null
        verified.clear()
    }

    private fun abandonAttempt() {
        val current = attempt ?: return
        attempt = null
        current.admitted.set(false)
        current.request?.let(client::cancelEnable)
    }

    override fun close() {
        closed = true
        leaveSettings()
        discoveryRead.close()
        presentation.close()
    }

    private companion object {
        val nextRequest = AtomicInteger()
    }
}
