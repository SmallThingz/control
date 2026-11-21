package dev.aicore.app.phone

import android.content.Context

internal enum class TunnelProvider { CHATGPT, CLOUDFLARE }
internal class ChatGptTunnelConfig private constructor(val tunnelId: String, val apiKey: String, val organizationId: String?) {
    fun encode(): ByteArray = listOfNotNull(tunnelId, apiKey, organizationId).joinToString("\n").toByteArray(Charsets.US_ASCII)

    companion object {
        private val id = Regex("tunnel_[A-Za-z0-9_-]{1,240}")
        private val key = Regex("[A-Za-z0-9_-]{1,4096}")
        private val org = Regex("[A-Za-z0-9_-]{1,256}")

        fun fromFields(tunnelId: String, apiKey: String, organizationId: String?): ChatGptTunnelConfig? {
            if (!id.matches(tunnelId) || !key.matches(apiKey) || (organizationId != null && !org.matches(organizationId))) return null
            return ChatGptTunnelConfig(tunnelId, apiKey, organizationId)
        }

        fun decode(bytes: ByteArray): ChatGptTunnelConfig? {
            if (bytes.any { it.toInt() != 10 && it.toInt() !in 33..126 }) return null
            val fields = bytes.toString(Charsets.US_ASCII).removeSuffix("\n").split('\n')
            if (fields.size !in 2..3) return null
            return fromFields(fields[0], fields[1], fields.getOrNull(2))
        }
    }
}

internal class TunnelConfigStore(context: Context) {
    private val app = context.applicationContext
    private val storage = ControlStorage(app)

    fun seedPrivateChatGpt() {
        synchronized(lock) {
            runCatching {
                seedPrivateChatGptTunnel(
                    alreadySeeded = storage.exists(privateSeedRecord),
                    hasConfig = storage.exists(chatGptRecord),
                    readBootstrap = { app.assets.open("control-chatgpt-tunnel").use { readControlBytes(it, maxLength) } },
                    save = { storage.write(chatGptRecord, it) },
                    markSeeded = { storage.write(privateSeedRecord, byteArrayOf(1)) },
                )
            }
        }
    }

    fun chatGpt(): ChatGptTunnelConfig? = synchronized(lock) {
        runCatching {
            storage.read(chatGptRecord, maxLength)?.decodeChatGpt()
        }.getOrNull()
    }

    fun <T> withTransferRecords(action: (Map<String, Int>) -> T): T = synchronized(lock) {
        action(mapOf(chatGptRecord to maxLength, cloudflareRecord to maxLength))
    }

    fun chatGptForExport(): ChatGptTunnelConfig? = synchronized(lock) {
        storage.read(chatGptRecord, maxLength)?.let { requireNotNull(it.decodeChatGpt()) }
    }

    fun saveChatGpt(config: ChatGptTunnelConfig): Boolean = synchronized(lock) {
        val bytes = config.encode()
        try { runCatching { storage.write(chatGptRecord, bytes) }.isSuccess }
        finally { bytes.fill(0) }
    }

    private fun ByteArray.decodeChatGpt(): ChatGptTunnelConfig? = try { ChatGptTunnelConfig.decode(this) }
    finally { fill(0) }

    fun cloudflareToken(): String? = synchronized(lock) {
        runCatching { storage.read(cloudflareRecord, maxLength)?.toString(Charsets.US_ASCII)?.takeIf(token::matches) }.getOrNull()
    }

    fun cloudflareTokenForExport(): String? = synchronized(lock) {
        storage.read(cloudflareRecord, maxLength)?.toString(Charsets.US_ASCII)?.also { require(token.matches(it)) }
    }

    fun saveCloudflare(rawToken: String): Boolean = synchronized(lock) {
        val value = rawToken.trim()
        if (!validCloudflareToken(value)) return@synchronized false
        runCatching { storage.write(cloudflareRecord, value.toByteArray(Charsets.US_ASCII)) }.isSuccess
    }

    companion object {
        fun validCloudflareToken(value: String): Boolean = token.matches(value)

        private val lock = Any()
        private const val cloudflareRecord = "control-cloudflare"
        private const val chatGptRecord = "control-chatgpt"
        private const val privateSeedRecord = "control-chatgpt-seeded"
        private const val maxLength = 8192
        private val token = Regex("[A-Za-z0-9+/_-]{16,8190}={0,2}")
    }
}

internal fun seedPrivateChatGptTunnel(
    alreadySeeded: Boolean,
    hasConfig: Boolean,
    readBootstrap: () -> ByteArray,
    save: (ByteArray) -> Unit,
    markSeeded: () -> Unit,
) {
    if (alreadySeeded) return
    if (!hasConfig) {
        val bytes = readBootstrap()
        try {
            if (ChatGptTunnelConfig.decode(bytes) == null) return
            save(bytes)
        } finally { bytes.fill(0) }
    }
    markSeeded()
}
