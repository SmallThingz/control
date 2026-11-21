package dev.aicore.app.phone

import smallthingz.ui.components.NativeThemeMode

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


// This object is Android non-configuration state only. It is never serialized to a Bundle.
internal class RetainedPhoneSettingsDraft(
    val theme: NativeThemeMode?,
    val provider: TunnelProvider?,
    val credentials: Map<TunnelProvider, List<String>>,
    val integrations: Map<String, Boolean>,
)
