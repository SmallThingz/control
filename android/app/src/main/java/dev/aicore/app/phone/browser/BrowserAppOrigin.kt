package dev.aicore.app.phone.browser

import java.net.URI

private val storedOriginId = Regex("[0-9a-f]{32}")

/** Shared with the management surface so API authors can configure exact CORS. */
internal fun browserAppHost(originId: String): String {
    require(storedOriginId.matches(originId))
    return "$originId-control-app.invalid"
}

internal class BrowserAppOrigin(originId: String) {
    private val host = browserAppHost(originId)
    val entry = "https://$host/"

    fun isEntry(address: URI): Boolean =
        address.scheme == "https" && address.rawAuthority == host &&
            (address.rawPath == "/" || address.rawPath == "/index.html")

    fun assetPath(address: URI): String? {
        if (address.scheme != "https" || address.rawAuthority != host) return null
        val raw = address.rawPath
        if (!raw.startsWith("/") || raw.contains("%2f", ignoreCase = true)) return null
        val path = address.path.removePrefix("/")
        if (path.split('/').any { it.isEmpty() || it.startsWith(".") } ||
            path.any { it == '\\' || it.isISOControl() }) return null
        return path.takeIf { browserAppAssetMime(it) != null }
    }

    fun externalAddress(address: URI): Boolean =
        address.scheme == "https" && address.host != null && address.rawUserInfo == null &&
            (address.port == -1 || address.port in 1..65535) &&
            !localOAuthCallbackShape(address) &&
            !address.host.trimEnd('.').endsWith(".invalid", ignoreCase = true)
}

internal class BrowserAppNetworkBackend(port: Int?, approved: Boolean) {
    val authority = port?.takeIf { approved && it in 1024..65535 }?.let { "127.0.0.1:$it" }

    fun permits(address: URI) = authority != null && address.scheme == "http" && address.rawAuthority == authority
}

internal fun browserAppAssetMime(path: String): String? = when (path.substringAfterLast('.', "").lowercase()) {
    "css" -> "text/css"
    "js", "mjs" -> "application/javascript"
    "json" -> "application/json"
    "woff" -> "font/woff"
    "woff2" -> "font/woff2"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "svg" -> "image/svg+xml"
    "ico" -> "image/x-icon"
    "avif" -> "image/avif"
    else -> null
}
