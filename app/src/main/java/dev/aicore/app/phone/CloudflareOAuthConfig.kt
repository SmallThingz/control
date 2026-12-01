package dev.aicore.app.phone

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/** Independent public OAuth configuration. Never use a pairing or local MCP bearer as its owner key. */
internal class CloudflareOAuthConfig private constructor(val publicOrigin: String, val ownerKey: String) {
    val serverUrl: String get() = "$publicOrigin/mcp"

    companion object {
        const val SCOPE = "remote-control"
        const val REDIRECT_URI = "https://chatgpt.com/connector_platform_oauth_redirect"

        /** Public PKCE client ID. The native listener uses the same generation and encoding. */
        fun fallbackClientId(generation: String): String {
            val input = "control:oauth:public-client:v1\n$generation".toByteArray(Charsets.UTF_8)
            return "control-" + MessageDigest.getInstance("SHA-256").digest(input).toHexString()
        }

        fun validOrigin(value: String): Boolean = runCatching {
            if (value.length !in 9..2048 || value.any { it.code !in 33..126 }) return false
            val uri = URI(value)
            if (uri.scheme != "https" || uri.host.isNullOrEmpty() || uri.rawUserInfo != null ||
                !uri.rawPath.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null ||
                (uri.port != -1 && uri.port !in 1..65535)) return false
            // Native compares the serialized URL origin byte-for-byte. Reject aliases before Apply/import,
            // rather than rewriting an origin that identifies an existing durable OAuth token generation.
            val url = value.toHttpUrlOrNull() ?: return false
            url.toString() == "$value/" && canonicalNumericHost(url.host)
        }.getOrDefault(false)

        private fun canonicalNumericHost(host: String): Boolean {
            // Rust URL treats a numeric final label as IPv4, including shortened, octal and hex forms.
            // OkHttp leaves those spellings alone; only exact four-part decimal IPv4 is shared by both.
            if (':' in host) return true
            val last = host.removeSuffix(".").substringAfterLast('.')
            if (!Regex("[0-9]+|0x[0-9a-f]*").matches(last)) return true
            val parts = host.split('.')
            return parts.size == 4 && parts.all { part ->
                val number = part.toIntOrNull()
                number != null && number in 0..255 && number.toString() == part
            }
        }

        fun validOwnerKey(value: String): Boolean =
            value.length in 32..256 && value.all { it.code in 33..126 }

        fun fromFields(origin: String, ownerKey: String): CloudflareOAuthConfig? =
            if (validOrigin(origin) && validOwnerKey(ownerKey)) CloudflareOAuthConfig(origin, ownerKey) else null
    }
}

/** The token snapshot belongs to this exact configuration generation, never to settings backup/rollback. */
internal class StoredCloudflareOAuth(val config: CloudflareOAuthConfig, val generation: String) {
    val fallbackClientId: String get() = CloudflareOAuthConfig.fallbackClientId(generation)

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
