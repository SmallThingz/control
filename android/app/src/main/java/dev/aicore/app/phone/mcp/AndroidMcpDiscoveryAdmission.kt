package dev.aicore.app.phone.mcp

/** Revalidate every captured installation after potentially blocking provider work, before publication. */
internal fun <T> completeAndroidMcpDiscovery(
    routes: List<AndroidMcpRoute>,
    isAllowed: () -> Boolean,
    installedIdentities: () -> Map<String, String>,
    isCurrent: (AndroidMcpRoute) -> Boolean,
    collect: () -> T,
): T {
    fun requireAllowed() {
        if (!isAllowed()) throw AndroidMcpException("provider_forbidden")
    }
    requireAllowed()
    val result = collect()
    requireAllowed()
    if (routes.isEmpty()) return result
    val installed = installedIdentities()
    for (route in routes) {
        requireAllowed()
        if (!isCurrent(route)) throw AndroidMcpException("provider_disabled")
        if (installed[route.providerId] != route.identity) throw AndroidMcpException("provider_changed")
    }
    requireAllowed()
    return result
}
