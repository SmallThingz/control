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

    fun externalAddress(address: URI): Boolean =
        address.scheme == "https" && address.host != null && address.rawUserInfo == null &&
            (address.port == -1 || address.port in 1..65535) &&
            !address.host.trimEnd('.').endsWith(".invalid", ignoreCase = true)
}
