package dev.aicore.app.phone

import smallthingz.ui.components.NativeThemeMode

/** Apply summaries describe the attempted draft; unrelated errors retain their own lifecycle. */
internal fun shouldClearSettingsDraftStatus(
    current: CharSequence,
    discardWarning: CharSequence,
    integrationApplyFailure: CharSequence,
    applyFailure: CharSequence,
    draftChanged: Boolean,
): Boolean = discardWarning.contentEquals(current) || (draftChanged &&
    (integrationApplyFailure.contentEquals(current) || applyFailure.contentEquals(current)))

/** A system Back warning applies only to an unchanged Settings draft. */
internal class PhoneSettingsBackConfirmation {
    private var armedAt: Long? = null

    fun confirm(now: Long): Boolean {
        val previous = armedAt
        if (previous != null && now >= previous && now - previous <= 2_000L) {
            reset()
            return true
        }
        armedAt = now
        return false
    }

    fun reset() { armedAt = null }
}

internal class SettingsIntegrationDraft {
    private val pending = linkedMapOf<String, Boolean>()
    val isDirty get() = pending.isNotEmpty()

    fun displayed(id: String, saved: Boolean) = pending[id] ?: saved

    fun edit(id: String, saved: Boolean, enabled: Boolean): Boolean {
        if (displayed(id, saved) == enabled) return false
        if (saved == enabled) pending.remove(id) else pending[id] = enabled
        return true
    }

    fun retain(): Map<String, Boolean> = pending.toMap()

    fun restore(retained: Map<String, Boolean>) {
        pending.clear()
        pending.putAll(retained)
    }

    fun clear() = pending.clear()
}

internal enum class SettingsConsentResult { IGNORE, CANCEL, VERIFY }

internal fun settingsConsentResult(
    expectedRequest: Int?, receivedRequest: Int, waitingForConsent: Boolean, explicitlyCanceled: Boolean,
): SettingsConsentResult = when {
    expectedRequest != receivedRequest || !waitingForConsent -> SettingsConsentResult.IGNORE
    explicitlyCanceled -> SettingsConsentResult.CANCEL
    else -> SettingsConsentResult.VERIFY
}

/** Grants verified for one Apply attempt. Closing a canceled attempt exposes no local writes. */
internal class SettingsIntegrationVerification {
    private val verified = linkedMapOf<String, String?>()

    fun contains(id: String) = verified.containsKey(id)

    fun record(id: String, identity: String?) { verified[id] = identity }

    fun finish(success: Boolean): Map<String, String?>? =
        verified.toMap().takeIf { success }.also { clear() }

    fun clear() = verified.clear()
}

internal class SettingsThemeDraft<T : Any> {
    var selected: T? = null
        private set
    val isDirty get() = selected != null

    fun displayed(saved: T): T = selected ?: saved

    fun select(value: T, saved: T): Boolean {
        if (displayed(saved) == value) return false
        selected = value.takeUnless { it == saved }
        return true
    }

    fun restore(retained: T?, saved: T) { selected = retained?.takeUnless { it == saved } }

    fun discard() { selected = null }
}


internal data class RetainedBrowserDraft(
    val preferences: PhoneBrowserPreferences?,
    val chromiumPackage: String?,
)

internal class SettingsBrowserDraft {
    private val values = SettingsThemeDraft<PhoneBrowserPreferences>()
    private var chromiumPackage: String? = null

    val selected get() = values.selected
    val isDirty get() = values.isDirty

    fun displayed(saved: PhoneBrowserPreferences) = values.displayed(saved)

    fun packageForChromium(saved: PhoneBrowserPreferences, onlyCandidate: () -> String?): String? =
        chromiumPackage ?: saved.packageName?.takeIf { it.isNotEmpty() } ?: onlyCandidate()

    fun select(value: PhoneBrowserPreferences, saved: PhoneBrowserPreferences): Boolean {
        if (value.usesChromium && value.packageName != null) chromiumPackage = value.packageName
        return values.select(value, saved)
    }

    fun retain() = RetainedBrowserDraft(values.selected, chromiumPackage)

    fun restore(retained: RetainedBrowserDraft?, saved: PhoneBrowserPreferences) {
        values.restore(retained?.preferences, saved)
        chromiumPackage = retained?.chromiumPackage
    }

    fun discard() {
        values.discard()
        chromiumPackage = null
    }
}

/** A no-op commit may acknowledge an already matching connection. Receipt failure cannot undo a save. */
internal fun applyPhoneSettingsAndAcknowledge(
    commit: () -> Unit,
    acknowledge: (() -> Unit)? = null,
): Boolean {
    if (runCatching(commit).isFailure) return false
    if (acknowledge != null) runCatching(acknowledge)
    return true
}

/** Main-thread completion retained across an Activity change, after user consent has settled. */
internal class SettingsApplyOperation(
    val successFeedback: Int? = null,
    val failureFeedback: Int? = null,
) {
    private var outcome: Boolean? = null
    private var owner: Any? = null
    private var listener: ((Boolean) -> Unit)? = null

    fun attach(owner: Any, onFinished: (Boolean) -> Unit) {
        val complete = outcome
        if (complete != null) {
            onFinished(complete)
        } else {
            this.owner = owner
            listener = onFinished
        }
    }

    fun detach(owner: Any) {
        if (this.owner !== owner) return
        this.owner = null
        listener = null
    }

    fun finish(success: Boolean) {
        check(outcome == null)
        outcome = success
        val finished = listener
        owner = null
        listener = null
        finished?.invoke(success)
    }
}

/** A successful local credential rotation invalidates older in-memory import preparations. */
internal class PreparedClientToken {
    private var pending: McpBearer? = null
    private var generation = 0L

    fun replace(value: McpBearer?, currentGeneration: Long) {
        pending = value
        generation = currentGeneration
    }

    fun current(currentGeneration: Long): McpBearer? {
        if (generation != currentGeneration) replace(null, currentGeneration)
        return pending
    }
}

internal class ClientTokenRotation(val bearer: String, val previousProfileId: String?) {
    init { require(McpBearer.supplied(bearer) != null) }

    override fun toString() = "ClientTokenRotation"
}

internal class ClientTokenDraft {
    var rotation: ClientTokenRotation? = null
        private set

    fun stage(previousProfileId: String?, generate: () -> String) {
        rotation = ClientTokenRotation(generate(), previousProfileId)
    }

    fun restore(retained: ClientTokenRotation?) { rotation = retained }

    fun discard() { rotation = null }
}

// This object is Android non-configuration state only. It is never serialized to a Bundle.
internal class RetainedPhoneSettingsDraft(
    val theme: NativeThemeMode?,
    val provider: TunnelProvider?,
    val credentials: Map<TunnelProvider, List<String>>,
    val integrations: RetainedSettingsIntegrationConsent,
    val applyOperation: SettingsApplyOperation?,
    val clientTokenRotation: ClientTokenRotation?,
    val browser: RetainedBrowserDraft,
    val requestPreferences: AgentRequestPreferences?,
    val cloudflareMode: CloudflareConnectionMode? = null,
    val cloudflareSetup: PhoneCloudflareSetup? = null,
    val cloudflareJournal: CloudflareSetupJournalStore? = null,
    val cloudflarePrepared: CloudflarePreparedNamedSetup? = null,
    val historyLimit: Int? = null,
)
