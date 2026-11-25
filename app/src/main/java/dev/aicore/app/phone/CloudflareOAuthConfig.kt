package dev.aicore.app.phone

import java.net.URI
import java.util.UUID

/** Independent public OAuth configuration. Never use a pairing or local MCP bearer as its owner key. */
internal class CloudflareOAuthConfig private constructor(val publicOrigin: String, val ownerKey: String) {
    val serverUrl: String get() = "$publicOrigin/mcp"

    companion object {
        const val CLIENT_ID = "remote-control"
        const val SCOPE = "remote-control"
        const val REDIRECT_URI = "https://chatgpt.com/connector_platform_oauth_redirect"

        fun validOrigin(value: String): Boolean = runCatching {
            if (value.length !in 9..2048 || value.any { it.code !in 33..126 }) return false
            val uri = URI(value)
            uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.rawUserInfo == null &&
                uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null &&
                (uri.port == -1 || uri.port in 1..65535)
        }.getOrDefault(false)

        fun validOwnerKey(value: String): Boolean =
            value.length in 32..256 && value.all { it.code in 33..126 }

        fun fromFields(origin: String, ownerKey: String): CloudflareOAuthConfig? =
            if (validOrigin(origin) && validOwnerKey(ownerKey)) CloudflareOAuthConfig(origin, ownerKey) else null
    }
}

/** The token snapshot belongs to this exact configuration generation, never to settings backup/rollback. */
internal class StoredCloudflareOAuth(val config: CloudflareOAuthConfig, val generation: String) {
    init { require(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(generation)) }

    companion object {
        fun forCommit(config: CloudflareOAuthConfig, previous: StoredCloudflareOAuth?, imported: Boolean,
            newGeneration: () -> String = { UUID.randomUUID().toString() }): StoredCloudflareOAuth {
            val unchanged = !imported && previous != null && previous.config.publicOrigin == config.publicOrigin &&
                previous.config.ownerKey == config.ownerKey
            return StoredCloudflareOAuth(config, if (unchanged) requireNotNull(previous).generation else newGeneration())
        }
    }
}
