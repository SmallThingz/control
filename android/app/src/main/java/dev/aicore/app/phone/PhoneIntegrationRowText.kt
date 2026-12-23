package dev.aicore.app.phone

import dev.aicore.app.phone.mcp.normalizeAndroidMcpDescription

/** Compact Settings copy is either provider text or package identity, never both. */
internal data class PhoneIntegrationRowText(val summary: String, val description: String)

internal fun phoneIntegrationRowText(description: String, packageName: String): PhoneIntegrationRowText {
    val plain = normalizeAndroidMcpDescription(description)
    return PhoneIntegrationRowText(plain.ifEmpty { packageName }, plain)
}
