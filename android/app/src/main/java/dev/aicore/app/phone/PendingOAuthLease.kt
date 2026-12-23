package dev.aicore.app.phone

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Immutable native ownership receipt. Do not reconstruct from settings, intents or tunnel output. */
internal class PendingOAuthLease internal constructor(
    internal val nativeLease: String,
    internal val generation: Long,
    val mcpPort: Int,
    val pairPort: Int,
    internal val storageDirectory: File? = null,
) {
    init {
        require(nativeLease.matches(Regex("[0-9a-f]{64}")) && generation > 0)
        require(mcpPort in 1024..65535 && pairPort in 1024..65535 && mcpPort != pairPort)
    }
    val mcpOrigin = "http://127.0.0.1:$mcpPort"
    val pairOrigin = "http://127.0.0.1:$pairPort"
    val mcpUrl = "$mcpOrigin/mcp"
    // Quick setup creates one directory per token generation. Named leases have no temporary directory.
    val quickFallbackClientId = storageDirectory?.let { CloudflareOAuthConfig.fallbackClientId(it.name) }
    internal val closed = AtomicBoolean(false)
}

internal enum class OAuthActivationResult { READY, STALE, ALREADY_USED, INVALID_ORIGIN, PREPARE_FAILED }

/** A private app capability, never a URL parameter or agent tool result. */
internal class PendingOAuthConsent internal constructor(
    internal val lease: PendingOAuthLease,
    internal val transaction: String,
    internal val capability: String,
    val session: String,
    val clientId: String,
    val origin: String,
    val resource: String,
    val redirectUri: String,
    val scope: String,
    val expiresAtElapsedRealtimeMillis: Long,
)
