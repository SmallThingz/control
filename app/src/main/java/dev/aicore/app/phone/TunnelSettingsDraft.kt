package dev.aicore.app.phone

internal class TunnelSettingsDraft {
    private var pendingProvider: TunnelProvider? = null
    val hasProviderChange get() = pendingProvider != null

    fun provider(saved: TunnelProvider) = pendingProvider ?: saved

    fun select(provider: TunnelProvider, saved: TunnelProvider): Boolean {
        if (provider == this.provider(saved)) return false
        pendingProvider = provider.takeUnless { it == saved }
        return true
    }

    fun discard() {
        pendingProvider = null
    }
}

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
