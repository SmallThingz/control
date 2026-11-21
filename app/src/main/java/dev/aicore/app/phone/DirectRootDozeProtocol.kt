package dev.aicore.app.phone

internal const val ROOT_DOZE_VERIFIED = "control-idle-uid=0"

internal class DirectRootDozeProtocol(private val exchange: (String, () -> Boolean) -> String?) {
    var verified = false
        private set

    fun verify(proof: String?): Boolean {
        verified = proof == ROOT_DOZE_VERIFIED
        return verified
    }

    fun limit(approved: () -> Boolean): Long? =
        reply("limit", approved)?.takeIf { it.startsWith("limit:") }?.removePrefix("limit:")?.replace('|', '\n')?.let(::backgroundDozeLimit)

    fun apply(duration: Long, approved: () -> Boolean): Boolean =
        validBackgroundDozeLimit(duration) && reply("renew:$duration", approved) == "applied"

    private fun reply(request: String, approved: () -> Boolean): String? {
        if (!verified || !approved()) return null
        val reply = exchange(request, approved)
        if (reply == null) verified = false
        return reply?.takeIf { approved() }
    }
}
