package dev.aicore.app.phone

import android.app.Activity
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.view.View
import dev.aicore.app.R
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpProvider
import smallthingz.ui.reverb.ReverbInformationToggle
import smallthingz.ui.reverb.ReverbInformationToggleList
import smallthingz.ui.reverb.ReverbInformationDetailsSheet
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
    private val onFeedback: (Int) -> Unit,
) : AutoCloseable {
    private enum class Discovery { INITIAL, READY, UNAVAILABLE }
    private enum class EnableStep { PREPARING, WAITING_FOR_CONSENT, CONSENT_RETURNED, COMPLETING }

    private class EnableAttempt(val providerId: String, val installationIdentity: String) {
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
            pendingFeedback = 0
            if (enabled && !provider.enabled) {
                startEnable(id)
            } else if (draft.edit(provider.id, provider.enabled, enabled)) {
                onDraftEdited()
            }
        }
        onChanged()
    }.also { it.bindDetails(4, activity.getString(R.string.rc_mcp_provider_details_action), ::showDetails) }
    val view get() = presentation.view

    private var discovery = Discovery.INITIAL
    private var attempt: EnableAttempt? = null
    private var pendingFeedback = 0
    private var closed = false
    private var details: ReverbInformationDetailsSheet? = null
    private var detailedProvider: AndroidMcpProvider? = null
    private val draft = SettingsIntegrationConsentDraft()
    private var applyFinished: ((Map<String, String?>?) -> Unit)? = null
    private var applyAdmission: AtomicBoolean? = null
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
    val busy get() = applyFinished != null || attempt != null
    val hasDraft get() = draft.isDirty
    val readyForDraftApply get() = !closed && discovery == Discovery.READY

    fun retainDraft() = draft.retain()

    fun restoreDraft(retained: RetainedSettingsIntegrationConsent) = draft.restore(retained)

    fun discardDraft() {
        abandonAttempt()
        draft.clear()
        pendingFeedback = 0
        finishVerification(null)
    }

    fun verifyDraft(finished: (Map<String, String?>?) -> Unit) {
        check(!busy)
        applyFinished = finished
        if (!hasDraft) {
            finishVerification(emptyMap())
            return
        }
        val changes = if (readyForDraftApply && canEdit()) {
            draft.changesForInstallations(rows.mapValues { it.value.provider.enabled },
                rows.mapValues { it.value.provider.installationIdentity })
        } else null
        if (changes == null) {
            finishVerification(null)
            return
        }
        val admission = AtomicBoolean(true)
        applyAdmission = admission
        consentWork({ _ ->
            finishVerification(null)
            onChanged()
        }) {
            if (!admission.get()) return@consentWork
            // Recheck the approved installation and actual grant, never defer a consent prompt to Apply.
            val result = runCatching { client.verifySettingsOptIns(changes) }
            main.post {
                if (closed || applyAdmission !== admission || !admission.get()) return@post
                if (result.isFailure || !canEdit()) {
                    var edited = false
                    changes.filterValues { it != null }.keys.forEach { id ->
                        if (draft.rejectEnable(id)) edited = true
                    }
                    if (edited) onDraftEdited()
                    finishVerification(null)
                } else {
                    finishVerification(changes)
                }
                onChanged()
            }
        }
    }

    private fun finishVerification(changes: Map<String, String?>?) {
        applyAdmission?.set(false)
        applyAdmission = null
        val finished = applyFinished ?: return
        applyFinished = null
        finished(changes)
    }

    fun refresh(force: Boolean = false) {
        if (closed || !canEdit()) return
        discoveryRead.refresh(force)
    }

    fun render() {
        if (closed) return
        if (details != null && (!available() || busy || discovery != Discovery.READY)) closeDetails()
        val editable = canEdit()
        if (editable && discovery == Discovery.INITIAL) refresh()
        val current = attempt
        if (editable && current?.step == EnableStep.CONSENT_RETURNED) completeEnable(current)
        val toggleEnabled = available() && !busy && discovery == Discovery.READY
        val items = rows.values.map { entry ->
            val provider = entry.provider
            val pending = current?.providerId == provider.id
            val checked = draft.displayedForInstallation(provider.id, provider.enabled, provider.installationIdentity)
            val pendingApply = checked != provider.enabled
            val state = when {
                pending -> enableNotice(current!!.step)
                pendingApply -> R.string.rc_settings_pending
                provider.enabled -> R.string.rc_mcp_provider_enabled_locally
                else -> 0
            }
            val title = if (pendingApply) activity.getString(R.string.rc_mcp_provider_title_with_state,
                entry.label, activity.getString(R.string.rc_settings_pending)) else entry.label
            ReverbInformationToggle(provider.id, title, entry.detail,
                checked, toggleEnabled, if (state == 0) null else activity.getString(state), appIcon = entry.icon)
        }
        val message = when {
            current != null -> enableNotice(current.step)
            applyFinished != null -> R.string.rc_mcp_provider_verifying
            discovery == Discovery.INITIAL -> R.string.rc_mcp_providers_loading
            discovery == Discovery.UNAVAILABLE -> R.string.rc_mcp_providers_unavailable
            rows.isEmpty() -> R.string.rc_mcp_providers_empty
            else -> 0
        }
        presentation.bind(items, if (message == 0) null else activity.getString(message))
        deliverPendingFeedback()
    }

    private fun enableNotice(step: EnableStep) = when (step) {
        EnableStep.PREPARING -> R.string.rc_mcp_provider_checking
        EnableStep.WAITING_FOR_CONSENT -> R.string.rc_mcp_provider_waiting
        EnableStep.CONSENT_RETURNED, EnableStep.COMPLETING -> R.string.rc_mcp_provider_verifying
    }

    private fun publishProviders(providers: List<AndroidMcpProvider>) {
        detailedProvider?.let { shown ->
            if (providers.none { it == shown }) closeDetails()
        }
        val current = attempt
        if (current != null && providers.none {
                it.id == current.providerId && it.installationIdentity == current.installationIdentity
            }) {
            abandonAttempt()
            queueFeedback(R.string.rc_mcp_provider_unavailable)
            finishVerification(null)
        }
        val previous = rows.toMap()
        rows.clear()
        providers.forEach { provider ->
            rows[provider.id] = (previous[provider.id] ?: ProviderRow(provider)).also {
                it.provider = provider
                it.icon = runCatching { activity.packageManager.getApplicationIcon(provider.packageName) }
                    .getOrElse { activity.packageManager.defaultActivityIcon }
                it.label = phoneIntegrationLabel(provider.label, provider.packageName)
                it.text = phoneIntegrationRowText(provider.description, provider.packageName)
            }
        }
        if (draft.reconcileInstallations(providers.associate { it.id to it.installationIdentity })) onDraftEdited()
    }

    private class ProviderRow(var provider: AndroidMcpProvider) {
        var icon: Drawable? = null
        var label = ""
        var text = PhoneIntegrationRowText("", "")
        val detail get() = text.summary
    }

    private fun showDetails(providerId: String, anchor: View) {
        if (closed || !available() || !canEdit() || busy || discovery != Discovery.READY ||
            !anchor.isAttachedToWindow || !anchor.isShown || !anchor.hasWindowFocus()) return
        val entry = rows[providerId] ?: return
        val provider = entry.provider
        val message = buildList {
            if (entry.text.description.isNotEmpty()) {
                add(activity.getString(R.string.rc_mcp_provider_description, entry.text.description))
            }
            add(activity.getString(R.string.rc_mcp_provider_package, provider.packageName))
        }.joinToString("\n\n")
        closeDetails()
        lateinit var shown: ReverbInformationDetailsSheet
        shown = ReverbInformationDetailsSheet(anchor, style.reverbTheme, entry.label, message,
            activity.getString(R.string.rc_about_close)) {
            if (details === shown) closeDetails()
        }
        details = shown
        detailedProvider = provider
        runCatching { shown.show() }.onFailure {
            if (details === shown) closeDetails()
            queueFeedback(R.string.rc_mcp_provider_unavailable)
            onChanged()
        }
    }

    private fun closeDetails() {
        val shown = details
        details = null
        detailedProvider = null
        shown?.close()
    }

    private fun startEnable(providerId: String) {
        val identity = rows[providerId]?.provider?.installationIdentity
        if (closed || !canEdit() || attempt != null || discovery != Discovery.READY ||
            rows[providerId]?.provider?.enabled != false || identity.isNullOrBlank()
        ) {
            queueFeedback(R.string.rc_mcp_provider_unavailable)
            finishVerification(null)
            return
        }
        val next = EnableAttempt(providerId, identity)
        attempt = next
        pendingFeedback = 0
        onChanged()
        consentWork({ fail(next, it) }) {
            if (!next.admitted.get()) return@consentWork
            val result = runCatching {
                client.prepareEnable(providerId, expectedIdentity = next.installationIdentity, admitted = next.admitted::get)
            }
            main.post {
                val request = result.getOrNull()
                if (attempt !== next || closed || !canEdit() || discovery != Discovery.READY) {
                    request?.let(client::cancelEnable)
                    if (attempt === next) {
                        abandonAttempt()
                        finishVerification(null)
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
        consentWork({ fail(current, it) }) {
            if (!current.admitted.get()) return@consentWork
            val result = runCatching { client.verifyEnable(request, current.admitted::get) }
            main.post {
                if (closed || attempt !== current || !current.admitted.get()) return@post
                val identity = result.getOrElse {
                    fail(current, it)
                    return@post
                }
                if (!canEdit() || discovery != Discovery.READY ||
                    rows[current.providerId]?.provider?.installationIdentity != identity ||
                    current.installationIdentity != identity) {
                    fail(current, AndroidMcpException("provider_unavailable"))
                    return@post
                }
                attempt = null
                current.admitted.set(false)
                client.cancelEnable(request)
                if (draft.approvedEnable(current.providerId, rows.getValue(current.providerId).provider.enabled, identity)) {
                    onDraftEdited()
                }
                onChanged()
            }
        }
    }

    private fun fail(current: EnableAttempt, error: Throwable?) {
        if (closed || attempt !== current) return
        abandonAttempt()
        if (draft.rejectEnable(current.providerId)) onDraftEdited()
        queueFeedback(failureNotice(error))
        finishVerification(null)
        refresh(force = true)
        onChanged()
    }

    /** Terminal feedback is an event, never persistent integration-row copy. */
    private fun queueFeedback(message: Int) {
        if (!closed && available()) pendingFeedback = message
    }

    private fun deliverPendingFeedback() {
        // Consent may return before onResume/focus. Keep one event for this Settings owner.
        if (closed || !available() || !canEdit()) return
        val message = pendingFeedback
        pendingFeedback = 0 // Retire before a host callback can synchronously render again.
        if (message != 0) onFeedback(message)
    }

    private fun failureNotice(error: Throwable?) = when ((error as? AndroidMcpException)?.code) {
        "provider_denied" -> R.string.rc_mcp_provider_denied
        "provider_consent_in_app" -> R.string.rc_mcp_provider_consent_in_app
        "provider_changed" -> R.string.rc_mcp_provider_changed
        else -> R.string.rc_mcp_provider_unavailable
    }

    private fun consentWork(onRejected: (Throwable) -> Unit, work: () -> Unit) {
        try { consentWorker.execute { work() } }
        catch (failure: Exception) { onRejected(failure) }
    }

    fun onWindowFocusLost() {
        finishVerification(null)
        when (attempt?.step) {
            EnableStep.PREPARING, EnableStep.COMPLETING -> {
                abandonAttempt()
                finishVerification(null)
            }
            else -> Unit
        }
    }

    fun onPause(): Boolean {
        closeDetails()
        finishVerification(null)
        val step = attempt?.step
        val consentHandoff = step == EnableStep.WAITING_FOR_CONSENT || step == EnableStep.CONSENT_RETURNED
        if (!consentHandoff && attempt != null) {
            abandonAttempt()
            finishVerification(null)
        }
        return consentHandoff
    }

    fun leaveSettings() {
        closeDetails()
        discoveryRead.invalidate()
        applyAdmission?.set(false)
        applyAdmission = null
        applyFinished = null
        discardDraft()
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
