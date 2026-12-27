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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeCompactStatusSlot
import smallthingz.ui.components.NativeOperationStatus
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale
import smallthingz.ui.platform.AndroidUiDispatcher
import smallthingz.ui.runtime.MonotonicFrameClock
import smallthingz.ui.reverb.ReverbInformationToggle
import smallthingz.ui.reverb.ReverbInformationToggleList
import smallthingz.ui.reverb.ReverbInformationDetailsSheet
import java.lang.ref.WeakReference
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

internal class PhoneMcpProviderSettings(
    private val activity: Activity,
    private val style: PhoneStyle,
    private val consentWorker: Executor,
    private val available: () -> Boolean,
    private val canEdit: () -> Boolean,
    private val onChanged: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onDraftEdited: () -> Unit,
    private val onFeedback: (Int) -> Unit,
) : AutoCloseable {
    private enum class EnableStep { PREPARING, WAITING_FOR_CONSENT, CONSENT_RETURNED, COMPLETING }

    private class EnableAttempt(val providerId: String, val installationIdentity: String) {
        val admission = SettingsIntegrationEnableAdmission()
        var step = EnableStep.PREPARING
        var request: AndroidMcpEnableRequest? = null
        var requestCode: Int? = null
    }

    private val client = AndroidMcpClient.get(activity.applicationContext)
    private val main = Handler(Looper.getMainLooper())
    private val rows = linkedMapOf<String, ProviderRow>()
    private val discoveryStatusScope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
    private val discoveryStatus = NativeCompactStatusSlot(activity, style.reverbTheme.palette,
        requireNotNull(discoveryStatusScope.coroutineContext[MonotonicFrameClock]), discoveryStatusScope,
        { readCachedAnimatorDurationScale(activity) }, textPalette = style.settingsSelectionPalette)
    private val presentation = ReverbInformationToggleList<String>(activity, style.reverbTheme) { id, enabled ->
        val provider = rows[id]?.provider
        if (!closed && provider != null && canEdit() && !busy && discovery == PhoneMcpDiscoveryPhase.READY &&
            !consent.isDisabling(id, provider.installationIdentity)) {
            pendingFeedback = 0
            if (enabled && !consent.displayed(id, provider.enabled, provider.installationIdentity)) {
                startEnable(id)
            } else if (!enabled) {
                disable(provider)
            }
        }
        onChanged()
    }.also {
        it.bindDetails(4, activity.getString(R.string.rc_mcp_provider_details_action), ::showDetails)
        it.attachStatusAccessory(discoveryStatus)
    }
    val view get() = presentation.view

    private var discovery = PhoneMcpDiscoveryPhase.INITIAL
    private var attempt: EnableAttempt? = null
    private var pendingFeedback = 0
    private var closed = false
    private var optInObservation: AutoCloseable? = null
    private var details: ReverbInformationDetailsSheet? = null
    private var detailedProvider: AndroidMcpProvider? = null
    private val consent = SettingsIntegrationConsentState()
    private val discoveryRead = run {
        // A slow package query may outlive this owner. Its worker retains no Activity callback after close.
        val app = activity.applicationContext
        val discoveryClient = client
        val delivery = main
        val readRevision = consent::discoveryRevision
        PhoneMcpProviderDiscovery(
            delivery = Executor { delivery.post(it) },
            read = {
                val revision = readRevision()
                check(app.getSystemService(UserManager::class.java)?.isUserUnlocked == true)
                revision to discoveryClient.providers()
            },
            onResult = publish@{ result ->
                val snapshot = result.getOrNull()
                val installed = snapshot?.second
                if (snapshot != null && !consent.reconcileDiscovery(snapshot.first,
                        snapshot.second.filter { it.enabled }.associate { it.id to it.installationIdentity })) {
                    // Exact delivery retired the read even if its consent
                    // revision was rejected. Stop presentation without refreshing.
                    bindDiscoveryStatus()
                    return@publish
                }
                discovery = if (installed == null) PhoneMcpDiscoveryPhase.UNAVAILABLE else PhoneMcpDiscoveryPhase.READY
                if (installed != null) publishProviders(installed)
                bindDiscoveryStatus()
                onChanged()
            },
        )
    }
    val busy get() = attempt != null
    val hasDraft get() = false
    val readyForDraftApply get() = !closed && discovery == PhoneMcpDiscoveryPhase.READY

    fun retainDraft() = consent.retainDraft()

    fun restoreDraft(retained: RetainedSettingsIntegrationConsent) = consent.restoreDraft(retained)

    fun discardDraft() {
        abandonAttempt()
        pendingFeedback = 0
    }

    fun verifyDraft(finished: (Map<String, String?>?) -> Unit) {
        // Compatibility with PhoneActivity's unrelated Settings Apply transaction.
        finished(emptyMap())
    }

    fun refresh(force: Boolean = false) {
        if (closed || !canEdit()) return
        if (optInObservation == null) {
            optInObservation = client.observeOptInChanges {
                // The previous read can have sampled OFF just before the agent committed ON.
                if (canEdit()) {
                    discoveryRead.refresh(force = true)
                } else {
                    discoveryRead.invalidate()
                    discovery = PhoneMcpDiscoveryPhase.INITIAL
                }
                bindDiscoveryStatus()
            }
        }
        discoveryRead.refresh(force)
        bindDiscoveryStatus()
    }

    private fun discoveryPresentation(active: Boolean = canEdit()) = phoneMcpDiscoveryPresentation(
        discovery, discoveryRead.activeOperationId, presentationActive = active, rowsEmpty = rows.isEmpty())

    private fun bindDiscoveryStatus(current: PhoneMcpDiscoveryPresentation = discoveryPresentation()) {
        if (closed) return
        discoveryStatus.setPresentationActive(canEdit())
        val status = if (current is PhoneMcpDiscoveryPresentation.Busy)
            NativeOperationStatus.Busy(current.operationId, activity.getString(R.string.rc_mcp_providers_loading))
        else NativeOperationStatus.Idle
        discoveryStatus.bind(status, style.reverbTheme.palette, style.settingsSelectionPalette)
    }

    fun render() {
        if (closed) return
        if (details != null && (!available() || busy || discovery != PhoneMcpDiscoveryPhase.READY)) closeDetails()
        val editable = canEdit()
        if (editable && discovery == PhoneMcpDiscoveryPhase.INITIAL) refresh()
        val current = attempt
        if (editable && current?.step == EnableStep.CONSENT_RETURNED) completeEnable(current)
        val toggleEnabled = available() && !busy && discovery == PhoneMcpDiscoveryPhase.READY
        val items = rows.values.map { entry ->
            val provider = entry.provider
            val checked = consent.displayed(provider.id, provider.enabled, provider.installationIdentity)
            ReverbInformationToggle(provider.id, entry.label, entry.detail,
                checked, toggleEnabled && !consent.isDisabling(provider.id, provider.installationIdentity),
                null, appIcon = entry.icon)
        }
        val discoveryPresentation = discoveryPresentation(editable)
        // The shared slot conveys routine loading with motion and a semantic
        // label. Empty/unavailable guidance remains the existing visible note.
        val message = when (discoveryPresentation) {
            PhoneMcpDiscoveryPresentation.Unavailable -> R.string.rc_mcp_providers_unavailable
            PhoneMcpDiscoveryPresentation.Empty -> R.string.rc_mcp_providers_empty
            else -> 0
        }
        presentation.bind(items, if (message == 0) null else activity.getString(message))
        bindDiscoveryStatus(discoveryPresentation)
        deliverPendingFeedback()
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
    }

    private class ProviderRow(var provider: AndroidMcpProvider) {
        var icon: Drawable? = null
        var label = ""
        var text = PhoneIntegrationRowText("", "")
        val detail get() = text.summary
    }

    private fun showDetails(providerId: String, anchor: View) {
        if (closed || !available() || !canEdit() || busy || discovery != PhoneMcpDiscoveryPhase.READY ||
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

    private fun disable(provider: AndroidMcpProvider) {
        val identity = provider.installationIdentity
        if (identity.isNullOrBlank()) {
            queueFeedback(R.string.rc_mcp_provider_unavailable)
            return
        }
        abandonAttempt()
        discoveryRead.invalidate()
        consent.disable(provider.id, identity)
        rows[provider.id]?.provider = provider.copy(enabled = false)
        // This main-thread entry retires routes now. Persistence and provider revocation belong
        // to the client's app-owned worker, not this Activity's consent worker or lifetime.
        val owner = WeakReference(this)
        val delivery = main
        val providerId = provider.id
        try {
            client.disableProvider(providerId, identity) { result ->
                // Capture only locals here, including in the posted delivery. The app-owned
                // revocation must not retain this Settings owner or its Activity.
                delivery.post {
                    owner.get()?.finishDisable(providerId, identity, result)
                }
            }
        } catch (failure: Exception) {
            finishDisable(providerId, identity, Result.failure(failure))
        }
        // Failure never restores a checked switch or creates an Apply draft.
        onChanged()
    }

    private fun finishDisable(providerId: String, identity: String, result: Result<Unit>) {
        if (closed || !consent.finishDisable(providerId, identity)) return
        // Retire pre-settlement reads even when focus prevents an immediate replacement query.
        discoveryRead.invalidate()
        if (rows[providerId]?.provider?.installationIdentity == identity) {
            result.exceptionOrNull()?.let { queueFeedback(failureNotice(it, disabling = true)) }
        }
        refresh(force = true)
        onChanged()
    }

    private fun startEnable(providerId: String) {
        val provider = rows[providerId]?.provider
        val identity = provider?.installationIdentity
        if (closed || !canEdit() || !activity.phoneActionUnlocked() || attempt != null || discovery != PhoneMcpDiscoveryPhase.READY ||
            provider == null || identity.isNullOrBlank() || consent.isDisabling(providerId, identity) ||
            consent.displayed(providerId, provider.enabled, identity)
        ) {
            queueFeedback(R.string.rc_mcp_provider_unavailable)
            return
        }
        discoveryRead.invalidate()
        val next = EnableAttempt(providerId, identity)
        attempt = next
        pendingFeedback = 0
        onChanged()
        consentWork({ fail(next, it) }) {
            if (!next.admission.isAdmitted()) return@consentWork
            val result = runCatching {
                client.prepareEnable(providerId, expectedIdentity = next.installationIdentity,
                    admitted = next.admission::isAdmitted)
            }
            main.post {
                val request = result.getOrNull()
                if (attempt !== next || closed || !next.admission.isAdmitted() || !canEdit() ||
                    discovery != PhoneMcpDiscoveryPhase.READY ||
                    rows[providerId]?.provider?.installationIdentity != next.installationIdentity) {
                    request?.let(client::retireEnable)
                    if (attempt === next) {
                        abandonAttempt()
                    }
                    if (!closed) onChanged()
                    return@post
                }
                if (request == null) {
                    fail(next, result.exceptionOrNull())
                    return@post
                }
                next.request = request
                // OFF or replacement may supersede preparation while its result waits on main.
                if (!client.isCurrentEnable(request)) {
                    finishAttempt(next) // Retires this request once, without touching a newer selection.
                    queueFeedback(R.string.rc_mcp_provider_enable_interrupted)
                    refresh(force = true)
                    onChanged()
                    return@post
                }
                if (request.consent == null) {
                    completeEnable(next)
                } else {
                    val requestCode = PhoneProviderConsentRequestCodes.settings(nextRequest.getAndIncrement())
                    next.requestCode = requestCode
                    next.step = EnableStep.WAITING_FOR_CONSENT
                    runCatching { activity.launchProviderConsent(request, requestCode, resumed = canEdit(), userReviewed = true) }
                        .onFailure { fail(next, it) }
                }
            }
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        if (!PhoneProviderConsentRequestCodes.isSettings(requestCode)) return false
        if (closed) return true
        val current = attempt
        if (settingsConsentNeedsRetry(current?.requestCode, requestCode, closed)) {
            queueFeedback(R.string.rc_mcp_provider_enable_interrupted)
            onChanged()
            return true
        }
        if (current == null) return true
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
        if (closed || attempt !== current || !current.admission.isAdmitted() || !canEdit() ||
            discovery != PhoneMcpDiscoveryPhase.READY ||
            rows[current.providerId]?.provider?.installationIdentity != current.installationIdentity) {
            fail(current, AndroidMcpException("provider_unavailable"))
            return
        }
        val request = requireNotNull(current.request)
        current.step = EnableStep.COMPLETING
        consentWork({ fail(current, it) }) {
            if (!current.admission.isAdmitted()) return@consentWork
            val result = runCatching {
                // commitApprovedEnable verifies the actual provider grant and installation again
                // before claiming a write. The Activity result alone never authorizes an opt-in.
                client.commitApprovedEnable(request, current.admission::isAdmitted,
                    current.admission::claimWrite)
            }
            main.post {
                if (closed || attempt !== current) return@post
                result.getOrElse {
                    fail(current, it)
                    return@post
                }
                // Once claimed, the write has passed owner admission. A later focus loss may
                // suppress feedback, but must not leave an old OFF override hiding the commit.
                finishAttempt(current)
                discoveryRead.invalidate()
                consent.committedEnable(current.providerId, current.installationIdentity)
                rows[current.providerId]?.let { row ->
                    if (row.provider.installationIdentity == current.installationIdentity) {
                        row.provider = row.provider.copy(enabled = true)
                    }
                }
                refresh(force = true)
                onChanged()
            }
        }
    }

    private fun fail(current: EnableAttempt, error: Throwable?) {
        if (closed || attempt !== current) return
        finishAttempt(current)
        queueFeedback(failureNotice(error))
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

    private fun failureNotice(error: Throwable?, disabling: Boolean = false): Int {
        val code = (error as? AndroidMcpException)?.code
        if (disabling) {
            return if (code == "provider_revoke_unsupported") R.string.rc_mcp_provider_revoke_unsupported
            else R.string.rc_mcp_provider_revoke_failed
        }
        return when (code) {
            "provider_denied" -> R.string.rc_mcp_provider_denied
            "provider_consent_in_app" -> R.string.rc_mcp_provider_consent_in_app
            "provider_changed" -> R.string.rc_mcp_provider_changed
            else -> R.string.rc_mcp_provider_unavailable
        }
    }

    private fun consentWork(onRejected: (Throwable) -> Unit, work: () -> Unit) {
        try { consentWorker.execute { work() } }
        catch (failure: Exception) { onRejected(failure) }
    }

    fun onWindowFocusLost() {
        discoveryStatus.setPresentationActive(false)
        when (attempt?.step) {
            EnableStep.PREPARING, EnableStep.COMPLETING -> {
                abandonAttempt()
            }
            else -> Unit
        }
    }

    fun onPause(): Boolean {
        discoveryStatus.setPresentationActive(false)
        closeDetails()
        val step = attempt?.step
        val consentHandoff = step == EnableStep.WAITING_FOR_CONSENT || step == EnableStep.CONSENT_RETURNED
        if (!consentHandoff && attempt != null) {
            abandonAttempt()
        }
        return consentHandoff
    }

    fun leaveSettings() {
        optInObservation?.close()
        optInObservation = null
        closeDetails()
        discoveryRead.invalidate()
        discoveryStatus.setPresentationActive(false)
        discoveryStatus.bind(NativeOperationStatus.Idle, style.reverbTheme.palette, style.settingsSelectionPalette)
        discardDraft()
    }

    private fun abandonAttempt() {
        val current = attempt ?: return
        // A claimed write is already admitted; keep its receipt attached until it settles.
        // Off/replacement ordering is enforced by the client's provider selection generation.
        if (!current.admission.retire()) return
        finishAttempt(current)
    }

    private fun finishAttempt(current: EnableAttempt) {
        if (attempt !== current) return
        attempt = null
        current.admission.retire()
        current.request?.let(client::retireEnable)
    }

    override fun close() {
        closed = true
        leaveSettings()
        discoveryRead.close()
        presentation.close()
        discoveryStatusScope.cancel()
    }

    private companion object {
        val nextRequest = AtomicInteger()
    }
}
