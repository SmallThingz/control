package dev.aicore.app.phone

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Compatibility shape for PhoneActivity's retained Settings state; never a new grant. */
internal data class RetainedSettingsIntegrationConsent(
    val choices: Map<String, Boolean>,
    val approvedIdentities: Map<String, String>,
)

/** Main-thread presentation state. Only the client owns persisted opt-ins and revocation work. */
internal class SettingsIntegrationConsentState {
    private val disabled = linkedMapOf<String, String>()
    private val disabling = linkedMapOf<String, String>()
    private val revision = AtomicLong()

    /** Capture on the discovery worker before reading providers; no Activity reference is needed. */
    fun discoveryRevision(): Long = revision.get()

    /** Only a snapshot begun after OFF settled may reveal a subsequent external opt-in. */
    fun reconcileDiscovery(readRevision: Long, enabledIdentities: Map<String, String?>): Boolean {
        if (readRevision != revision.get()) return false
        enabledIdentities.forEach { (id, identity) ->
            if (identity != null && !isDisabling(id, identity) && disabled[id] == identity) {
                disabled.remove(id)
            }
        }
        return true
    }

    fun displayed(id: String, saved: Boolean, identity: String?): Boolean =
        saved && !identity.isNullOrBlank() && disabled[id] != identity

    fun isDisabling(id: String, identity: String?): Boolean =
        identity != null && disabling[id] == identity

    fun disable(id: String, identity: String) {
        require(identity.isNotBlank())
        disabled[id] = identity
        disabling[id] = identity
        revision.incrementAndGet()
    }

    /** Both success and failure release the row, but neither may roll an OFF choice back to ON. */
    fun finishDisable(id: String, identity: String): Boolean {
        if (disabling[id] != identity) return false
        disabling.remove(id)
        revision.incrementAndGet()
        return true
    }

    /** Called only after the client has verified the grant and committed this installation. */
    fun committedEnable(id: String, identity: String) {
        if (disabled[id] == identity) disabled.remove(id)
        revision.incrementAndGet()
    }

    fun retainDraft() = RetainedSettingsIntegrationConsent(emptyMap(), emptyMap())

    @Suppress("UNUSED_PARAMETER")
    fun restoreDraft(retained: RetainedSettingsIntegrationConsent) {
        // Legacy grant-draft migration deliberately drops all uncommitted choices, including
        // identity-bearing approvals. Their grant and owner admission may no longer be valid.
        // A fresh ON action must use provider consent/verification; a retained Boolean never grants.
        // Existing persisted opt-ins are read from the client, not from this compatibility object.
    }
}

/** An unmatched result belongs to an interrupted owner, never a grant for its replacement. */
internal fun settingsConsentNeedsRetry(expectedRequest: Int?, receivedRequest: Int, closed: Boolean): Boolean =
    !closed && PhoneProviderConsentRequestCodes.isSettings(receivedRequest) && expectedRequest != receivedRequest

/** Shared by the UI owner and consent worker; lifecycle withdrawal wins until the write is claimed. */
internal class SettingsIntegrationEnableAdmission {
    private enum class State { PENDING, CLAIMED, RETIRED }
    private val state = AtomicReference(State.PENDING)

    fun isAdmitted() = state.get() == State.PENDING

    fun claimWrite() = state.compareAndSet(State.PENDING, State.CLAIMED)

    /** False means the write already won admission and its receipt must be allowed to settle. */
    fun retire(): Boolean = state.compareAndSet(State.PENDING, State.RETIRED) || state.get() == State.RETIRED
}
