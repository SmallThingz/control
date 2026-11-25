package dev.aicore.app.phone

internal fun shouldClearSettingsDraftStatus(
    current: CharSequence,
    discardWarning: CharSequence,
    integrationApplyFailure: CharSequence,
    applyFailure: CharSequence,
    draftChanged: Boolean,
): Boolean = discardWarning.contentEquals(current) || (draftChanged &&
    (integrationApplyFailure.contentEquals(current) || applyFailure.contentEquals(current)))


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


internal class SettingsIntegrationVerification {
    private val verified = linkedMapOf<String, String?>()

    fun contains(id: String) = verified.containsKey(id)

    fun record(id: String, identity: String?) { verified[id] = identity }

    fun finish(success: Boolean): Map<String, String?>? =
        verified.toMap().takeIf { success }.also { clear() }

    fun clear() = verified.clear()
}


internal class SettingsApplyOperation {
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

