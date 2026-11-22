package dev.aicore.app.phone

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.mcp.AndroidMcpClient
import dev.aicore.app.phone.mcp.AndroidMcpEnableRequest
import dev.aicore.app.phone.mcp.AndroidMcpException
import dev.aicore.app.phone.mcp.AndroidMcpProvider
import smallthingz.ui.components.NativeGroupLayout
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class PhoneMcpProviderSettings(
    private val activity: Activity,
    private val style: PhoneStyle,
    private val worker: Executor,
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
    private val group = style.settingsGroup()
    private val note = style.text(secondary = true).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val view = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(group, LinearLayout.LayoutParams(-1, -2))
        addView(note, LinearLayout.LayoutParams(-1, -2))
    }

    private var discovery = Discovery.INITIAL
    private var discoveryGeneration = 0L
    private var discovering = false
    private var attempt: EnableAttempt? = null
    private var notice = 0
    private var closed = false
    private val draft = SettingsIntegrationDraft()
    private var applyFinished: ((Map<String, String?>?) -> Unit)? = null
    private val verified = SettingsIntegrationVerification()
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
        if (closed || !canEdit() || (discovering && !force)) return
        discovering = true
        val generation = ++discoveryGeneration
        worker.execute {
            val installed = runCatching {
                check(activity.applicationContext.getSystemService(UserManager::class.java)?.isUserUnlocked == true)
                client.providers()
            }.getOrNull()
            main.post {
                if (closed || generation != discoveryGeneration) return@post
                discovering = false
                discovery = if (installed == null) Discovery.UNAVAILABLE else Discovery.READY
                if (installed != null) publishProviders(installed)
                onChanged()
            }
        }
    }

    fun render() {
        if (closed) return
        val editable = canEdit()
        if (editable && discovery == Discovery.INITIAL) refresh()
        val current = attempt
        if (editable && current?.step == EnableStep.CONSENT_RETURNED) completeEnable(current)
        val toggleEnabled = available() && !busy && discovery == Discovery.READY
        for (entry in rows.values) {
            val provider = entry.provider
            val pending = current?.providerId == provider.id
            val checked = draft.displayed(provider.id, provider.enabled)
            style.bindToggle(entry.view, checked, toggleEnabled)
            val state = when {
                pending -> R.string.rc_mcp_provider_waiting
                draft.displayed(provider.id, provider.enabled) != provider.enabled -> R.string.rc_settings_pending
                provider.enabled -> R.string.rc_mcp_provider_enabled_locally
                else -> 0
            }
            ViewCompat.setStateDescription(entry.view, if (state == 0) null else activity.getString(state))
        }
        val message = if (notice != 0) notice else when {
            current != null -> R.string.rc_mcp_provider_waiting
            discovery == Discovery.INITIAL -> R.string.rc_mcp_providers_loading
            discovery == Discovery.UNAVAILABLE -> R.string.rc_mcp_providers_unavailable
            rows.isEmpty() -> R.string.rc_mcp_providers_empty
            else -> 0
        }
        group.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
        note.visibility = if (message == 0) View.GONE else View.VISIBLE
        if (message != 0) note.setText(message)
    }

    private fun publishProviders(providers: List<AndroidMcpProvider>) {
        val current = attempt
        if (current != null && providers.none { it.id == current.providerId }) {
            abandonAttempt()
            notice = R.string.rc_mcp_provider_unavailable
            finishVerification(false)
        }
        val layoutChanged = rows.keys.toList() != providers.map { it.id }
        val duplicates = providers.groupingBy { it.label to it.packageName }.eachCount()
        val previous = rows.toMap()
        if (layoutChanged) rows.values.forEach { group.removeRow(it.view) }
        rows.clear()
        providers.forEachIndexed { index, provider ->
            val row = previous[provider.id] ?: ProviderRow(provider)
            row.provider = provider
            val label = provider.label.trim().ifEmpty { provider.packageName }
            val detail = if (duplicates.getValue(provider.label to provider.packageName) > 1) provider.id else provider.packageName
            if (!label.contentEquals(row.title.text)) row.title.text = label
            if (!detail.contentEquals(row.detail.text)) row.detail.text = detail
            rows[provider.id] = row
            if (layoutChanged) group.addRow(row.view, NativeGroupLayout.LayoutParams(-1, -2).apply {
                dividerTop = index > 0
            })
        }
    }

    private inner class ProviderRow(var provider: AndroidMcpProvider) {
        val title = style.text()
        val detail = style.text(secondary = true)
        val view = style.toggle(title, detail) { enabled ->
            if (canEdit() && !busy && discovery == Discovery.READY) {
                if (draft.edit(provider.id, provider.enabled, enabled)) onDraftEdited()
                notice = 0
            }
            onChanged()
        }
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
        worker.execute {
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
                    val requestCode = CONSENT_REQUEST_PREFIX or (nextRequest.getAndIncrement() and CONSENT_REQUEST_MASK)
                    next.requestCode = requestCode
                    next.step = EnableStep.WAITING_FOR_CONSENT
                    runCatching { activity.startIntentSenderForResult(consent.intentSender, requestCode, null, 0, 0, 0) }
                        .onFailure { fail(next, it) }
                }
            }
        }
    }

    fun onActivityResult(requestCode: Int, resultCode: Int): Boolean {
        if ((requestCode and CONSENT_REQUEST_MASK.inv()) != CONSENT_REQUEST_PREFIX) return false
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
        worker.execute {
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
        ++discoveryGeneration
        discovering = false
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
    }

    private companion object {
        const val CONSENT_REQUEST_PREFIX = 0x4000
        const val CONSENT_REQUEST_MASK = 0x3fff
        val nextRequest = AtomicInteger()
    }
}
