package dev.aicore.app.phone

import android.content.Context

internal enum class TunnelProvider { CHATGPT, CLOUDFLARE }
internal class ChatGptTunnelConfig(val tunnelId: String, val apiKey: String, val organizationId: String?)

internal class TunnelConfigStore(context: Context) {
    private val app = context.applicationContext
    private val storage = ControlStorage(app)

    fun chatGpt(): ChatGptTunnelConfig? = synchronized(lock) {
        runCatching {
            val supplied = bundledChatGpt()
            val saved = runCatching { storage.read("control-chatgpt", maxLength) }.getOrNull()
            val bytes = supplied ?: saved ?: return@synchronized null
            val parsed = parseChatGpt(bytes) ?: return@synchronized null
            if (supplied != null && saved?.contentEquals(supplied) != true) storage.write("control-chatgpt", supplied)
            parsed
        }.getOrNull()
    }

    fun chatGptForExport(): ChatGptTunnelConfig? = synchronized(lock) {
        (bundledChatGpt() ?: storage.read("control-chatgpt", maxLength))?.let { requireNotNull(parseChatGpt(it)) }
    }

    fun cloudflareToken(): String? = synchronized(lock) {
        runCatching { storage.read("control-cloudflare", maxLength)?.toString(Charsets.US_ASCII)?.takeIf(token::matches) }.getOrNull()
    }

    fun cloudflareTokenForExport(): String? = synchronized(lock) {
        storage.read("control-cloudflare", maxLength)?.toString(Charsets.US_ASCII)?.also { require(token.matches(it)) }
    }

    fun saveCloudflare(rawToken: String): Boolean = synchronized(lock) {
        val value = rawToken.trim()
        if (!token.matches(value)) return@synchronized false
        runCatching { storage.write("control-cloudflare", value.toByteArray(Charsets.US_ASCII)) }.isSuccess
    }

    private fun bundledChatGpt(): ByteArray? = runCatching {
        app.assets.open("control-chatgpt-tunnel").use { readControlBytes(it, maxLength) }
    }.getOrNull()

    private fun parseChatGpt(bytes: ByteArray): ChatGptTunnelConfig? {
        if (bytes.any { it.toInt() != 10 && it.toInt() !in 33..126 }) return null
        val fields = bytes.toString(Charsets.US_ASCII).removeSuffix("\n").split('\n')
        if (fields.size !in 2..3 || !id.matches(fields[0]) || !key.matches(fields[1])) return null
        val organization = fields.getOrNull(2)
        if (organization != null && !org.matches(organization)) return null
        return ChatGptTunnelConfig(fields[0], fields[1], organization)
    }

    private companion object {
        val lock = Any()
        const val maxLength = 8192
        val id = Regex("tunnel_[A-Za-z0-9_-]{1,240}")
        val key = Regex("[A-Za-z0-9_-]{1,4096}")
        val org = Regex("[A-Za-z0-9_-]{1,256}")
        val token = Regex("[A-Za-z0-9+/_-]{16,8190}={0,2}")
    }
}
