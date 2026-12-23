package dev.aicore.app.phone

import dev.aicore.app.BuildConfig

/** Immutable build-variant endpoints; never sourced from settings, intents or an external host. */
internal class PhoneRuntimeEndpoints(val pairPort: Int, val mcpPort: Int) {
    init {
        require(pairPort in 1024..65535 && mcpPort in 1024..65535 && pairPort != mcpPort) {
            "Internal bridge ports must be distinct unprivileged TCP ports."
        }
    }

    val pairOrigin = "http://127.0.0.1:$pairPort"
    val mcpOrigin = "http://127.0.0.1:$mcpPort"
    val mcpUrl = "$mcpOrigin/mcp"

    companion object {
        val current = PhoneRuntimeEndpoints(BuildConfig.PHONE_PAIR_PORT, BuildConfig.PHONE_MCP_PORT)
    }
}
