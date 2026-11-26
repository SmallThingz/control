package dev.aicore.app.phone

/** Activity-retained facts, never a Boolean-only grant or a serialized provider credential. */
internal data class RetainedSettingsIntegrationConsent(
    val choices: Map<String, Boolean>,
    val approvedIdentities: Map<String, String>,
)

/** Enabling becomes a draft only after AndroidMcpClient has verified the target's access grant. */
internal class SettingsIntegrationConsentDraft {
    private val choices = SettingsIntegrationDraft()
    private val approved = linkedMapOf<String, String>()
    val isDirty get() = choices.isDirty

    fun displayed(id: String, saved: Boolean) = choices.displayed(id, saved)

    fun displayedForInstallation(id: String, saved: Boolean, currentIdentity: String?): Boolean {
        val checked = displayed(id, saved)
        return checked && (saved || (currentIdentity != null && approved[id] == currentIdentity))
    }

    /** Package/component IDs survive reinstall; approval of a prior installation does not. */
    fun reconcileInstallations(currentIdentities: Map<String, String?>): Boolean {
        val stale = approved.keys.filter { id ->
            currentIdentities[id].isNullOrBlank() || approved[id] != currentIdentities[id]
        }
        stale.forEach(::rejectEnable)
        return stale.isNotEmpty()
    }

    fun changesForInstallations(saved: Map<String, Boolean>, currentIdentities: Map<String, String?>): Map<String, String?>? {
        if (approved.any { (id, identity) -> currentIdentities[id] != identity }) return null
        return changes(saved)
    }

    fun edit(id: String, saved: Boolean, enabled: Boolean): Boolean {
        // A toggle or Activity result is a request, not authorization to show a new opt-in.
        if (enabled && !saved) return false
        approved.remove(id)
        return choices.edit(id, saved, enabled)
    }

    fun approvedEnable(id: String, saved: Boolean, identity: String): Boolean {
        require(identity.isNotBlank())
        if (saved) approved.remove(id) else approved[id] = identity
        return choices.edit(id, saved, true)
    }

    fun rejectEnable(id: String): Boolean {
        approved.remove(id)
        return if (choices.retain()[id] == true) choices.edit(id, false, false) else false
    }

    fun changes(saved: Map<String, Boolean>): Map<String, String?>? {
        val result = linkedMapOf<String, String?>()
        for ((id, enabled) in choices.retain()) {
            val current = saved[id] ?: return null
            if (current == enabled) continue
            result[id] = if (enabled) approved[id] ?: return null else null
        }
        return result
    }

    fun retain() = RetainedSettingsIntegrationConsent(choices.retain(), approved.toMap())

    fun restore(retained: RetainedSettingsIntegrationConsent) {
        clear()
        // Configuration recreation may retain verified identities; a naked true never enables.
        val accepted = retained.choices.filter { (id, enabled) ->
            !enabled || !retained.approvedIdentities[id].isNullOrBlank()
        }
        choices.restore(accepted)
        accepted.filterValues { it }.keys.forEach { id ->
            approved[id] = retained.approvedIdentities.getValue(id)
        }
    }

    fun clear() {
        choices.clear()
        approved.clear()
    }
}
