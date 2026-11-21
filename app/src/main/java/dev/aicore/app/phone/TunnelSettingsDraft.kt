package dev.aicore.app.phone

internal class TunnelSettingsDraft(
    private val credentialsPresent: (TunnelProvider) -> Boolean,
    private val clearCredentials: (TunnelProvider) -> Unit,
) {
    private var pendingProvider: TunnelProvider? = null
    val hasProviderChange get() = pendingProvider != null

    fun provider(saved: TunnelProvider) = pendingProvider ?: saved

    fun select(provider: TunnelProvider, saved: TunnelProvider): Boolean {
        if (provider == this.provider(saved)) return false
        pendingProvider = provider.takeUnless { it == saved }
        return true
    }

    fun containsCredentials() = TunnelProvider.entries.any(credentialsPresent)

    fun isDirty() = hasProviderChange || containsCredentials()

    fun canApply(saved: TunnelProvider) = hasProviderChange || credentialsPresent(provider(saved))

    fun applied(provider: TunnelProvider) {
        pendingProvider = null
        clearCredentials(provider)
    }

    fun onPause(retainDraft: Boolean) {
        if (!retainDraft) discard()
    }

    fun discard() {
        pendingProvider = null
        TunnelProvider.entries.forEach(clearCredentials)
    }
}

internal fun tunnelInputsChanged(saved: List<String>, edited: List<CharSequence>): Boolean =
    saved.size != edited.size || saved.indices.any { !saved[it].contentEquals(edited[it]) }

internal fun applyTunnelSettingsChange(
    provider: TunnelProvider,
    saved: TunnelProvider,
    persistCredentials: () -> Boolean,
    persistProvider: (TunnelProvider) -> Unit,
    refresh: () -> Unit,
): Boolean {
    if (!persistCredentials()) return false
    if (provider != saved) persistProvider(provider) else refresh()
    return true
}

internal fun ChatGptTunnelConfig.keepOrganizationFrom(stored: ChatGptTunnelConfig?): ChatGptTunnelConfig {
    val organization = stored?.takeIf { it.tunnelId == tunnelId }?.organizationId ?: return this
    return requireNotNull(ChatGptTunnelConfig.fromFields(tunnelId, apiKey, organization))
}
