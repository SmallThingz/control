package dev.aicore.app.phone

import java.net.URI
import org.json.JSONObject

/** Local listener and optional client-facing origin. Parsing never resolves a hostname. */
internal data class LocalMcpEndpoint(val host: String, val port: Int, val publicOrigin: String? = null) {
    init {
        require(validHost(host))
        require(port in 1024..65535)
        require(publicOrigin == null || canonicalOrigin(publicOrigin) == publicOrigin)
    }

    val serverUrl: String get() = "${publicOrigin ?: "http://$host:$port"}/mcp"

    /** A backup can retain a port reserved by a different build variant. */
    fun forListener(): LocalMcpEndpoint = apply {
        require(validPort(port)) { "Local MCP port conflicts with the pairing port" }
    }

    companion object {
        val default get() = LocalMcpEndpoint("127.0.0.1", PhoneRuntimeEndpoints.current.mcpPort)
        private val dnsLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val numericLabel = Regex("[0-9]+|0x[0-9a-f]*")

        fun validHost(host: String): Boolean {
            val octets = host.split('.')
            return octets.size == 4 && octets.all { part ->
                val value = part.toIntOrNull()
                value != null && value in 0..255 && value.toString() == part
            } && octets.first().toInt() in 1..223
        }

        private fun validPort(port: Int) = port in 1024..65535 && port != PhoneRuntimeEndpoints.current.pairPort

        fun parsePort(text: String): Int? = text.toIntOrNull()?.takeIf { it.toString() == text && validPort(it) }

        private fun canonicalOrigin(text: String): String? {
            if (text.length !in 8..300 || text.any { it.code !in 33..126 }) return null
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            if (uri.rawUserInfo != null || uri.rawPath !in setOf("", "/") ||
                uri.rawQuery != null || uri.rawFragment != null) return null
            val host = uri.host?.lowercase() ?: return null
            val labels = host.split('.')
            if (!validHost(host) && (host.length > 253 || labels.any { !dnsLabel.matches(it) } ||
                    numericLabel.matches(labels.last()))) return null
            val port = uri.port
            if (port != -1 && port !in 1..65535) return null
            val authority = if (port == -1) host else "$host:$port"
            if (!authority.equals(uri.rawAuthority, ignoreCase = true)) return null
            val standardPort = if (scheme == "https") 443 else 80
            return "$scheme://${if (port == standardPort) host else authority}"
        }

        fun fromFields(host: String, port: String, publicOrigin: String = ""): LocalMcpEndpoint? {
            val number = parsePort(port) ?: return null
            if (!validHost(host)) return null
            val origin = if (publicOrigin.isEmpty()) null else canonicalOrigin(publicOrigin) ?: return null
            return LocalMcpEndpoint(host, number, origin)
        }
    }
}

internal fun LocalMcpEndpoint.toSettingsJson(): JSONObject =
    JSONObject().put("host", host).put("port", port).put("publicOrigin", publicOrigin)

internal fun JSONObject.toLocalMcpEndpoint() = LocalMcpEndpoint(
    get("host") as String,
    get("port") as Int,
    if (has("publicOrigin")) get("publicOrigin") as String else null,
)
