package dev.aicore.app.phone.browser

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

internal object BrowserAddress {
    const val MAX_RETAINED_ADDRESS_CHARS = 64 * 1024
    private val schemePrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")

    fun fromInput(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val address = if (schemePrefix.containsMatchIn(trimmed)) trimmed else "https://$trimmed"
        return navigationUri(address)?.toASCIIString()
    }

    fun navigationUri(address: String): URI? {
        val uri = try {
            URI(address)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || uri.port !in -1..65535) return null
        return uri
    }

    fun httpsOrigin(address: String): String? {
        val uri = navigationUri(address) ?: return null
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        return "https://${uri.host.lowercase(Locale.ROOT)}$port"
    }

    fun restorableUrl(address: String?): String? =
        address?.takeIf { it.length <= MAX_RETAINED_ADDRESS_CHARS && navigationUri(it) != null }

    fun hasDraft(text: CharSequence?, boundPageUrl: String?, retainedDraft: Boolean): Boolean =
        retainedDraft || !boundPageUrl.orEmpty().contentEquals(text ?: "")
}

internal class BrowserAdRules(private val domains: Set<String> = builtInDomains) {
    fun blocks(host: String?, isMainFrame: Boolean): Boolean {
        if (isMainFrame || host.isNullOrEmpty()) return false
        val normalized = host.removeSuffix(".").lowercase(Locale.ROOT)
        return domains.any { rule ->
            val start = normalized.length - rule.length
            (start == 0 || start > 0 && normalized[start - 1] == '.') && normalized.startsWith(rule, start)
        }
    }

    private companion object {
        val builtInDomains = setOf(
            "adnxs.com",
            "adsrvr.org",
            "adservice.google.com",
            "amazon-adsystem.com",
            "criteo.com",
            "criteo.net",
            "doubleclick.net",
            "googlesyndication.com",
            "pubmatic.com",
            "rubiconproject.com",
        )
    }
}
