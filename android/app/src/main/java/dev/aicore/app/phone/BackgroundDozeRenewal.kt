package dev.aicore.app.phone

private const val MAX_BACKGROUND_DOZE_MILLIS = 300_000L
private const val DOZE_RETRY_MILLIS = 60_000L
private const val idleLimitReadComplete = "control-doze-read-complete"
private val idleLimitLine = Regex("""\s*max_temp_app_(?:allowlist_duration_ms|whitelist_duration)=(.+)""")
private val idleExpiryLine = Regex("""UID=\d+:\s+(\S+)(?: - .*)?""")
private val androidDuration = Regex("""\+?(?:(\d{1,2})m)?(?:(\d{1,2})s)?(?:(\d{1,3})ms)?""")

internal fun validBackgroundDozeLimit(duration: Long) = duration in 5_000..MAX_BACKGROUND_DOZE_MILLIS

internal fun backgroundDozeLimitCommand(appId: Int) =
    "{ /system/bin/dumpsys -t 2 deviceidle && printf '%s\n' '$idleLimitReadComplete'; } | " +
        "/system/bin/grep -E '^ *(max_temp_app_(allowlist_duration_ms|whitelist_duration)=|UID=$appId:|$idleLimitReadComplete$)'"

/** Use the effective platform cap and respect a longer entry issued before a cap change. */
internal fun backgroundDozeLimit(output: String): Long? {
    val lines = output.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.lastOrNull() != idleLimitReadComplete) return null
    val value = lines.mapNotNull(idleLimitLine::matchEntire).singleOrNull()?.groupValues?.get(1)?.trim() ?: return null
    val limit = androidDurationMillis(value)?.takeIf(::validBackgroundDozeLimit) ?: return null
    val entries = lines.filter { it.startsWith("UID=") }
    if (entries.isEmpty()) return limit
    val expiry = entries.singleOrNull()?.let(idleExpiryLine::matchEntire)?.groupValues?.get(1) ?: return null
    val remaining = androidDurationMillis(expiry) ?: return null
    return limit.takeIf { remaining <= limit }
}

private fun androidDurationMillis(value: String): Long? {
    val fields = androidDuration.matchEntire(value.removePrefix("-"))?.groupValues ?: return null
    if (fields.drop(1).all(String::isEmpty)) return null
    val minutes = fields[1].toLongOrNull() ?: 0L
    val seconds = fields[2].toLongOrNull() ?: 0L
    val millis = fields[3].toLongOrNull() ?: 0L
    val duration = minutes * 60_000 + seconds * 1000 + millis
    return if (value.startsWith("-")) -duration else duration
}

/** Each renewal captures one live privilege grant for both the lookup and the applied lease. */
internal class BackgroundDozeRenewal(
    private val active: () -> Boolean,
    private val authorization: () -> (() -> Boolean)?,
    private val readLimit: (() -> Boolean, (Long?) -> Unit) -> Unit,
    private val applyLease: (Long, () -> Boolean, (Boolean) -> Unit) -> Unit,
    private val schedule: (Long, () -> Unit) -> Unit,
) {
    fun renew() {
        if (!active()) return
        val granted = authorization()
        if (granted == null) {
            scheduleNext(DOZE_RETRY_MILLIS)
            return
        }
        val approved = { active() && granted() }
        readLimit(approved) { limit ->
            if (!active()) return@readLimit
            if (!approved() || limit == null) {
                scheduleNext(DOZE_RETRY_MILLIS)
                return@readLimit
            }
            applyLease(limit, approved) { applied ->
                scheduleNext(if (applied && approved()) limit * 2 / 3 else DOZE_RETRY_MILLIS)
            }
        }
    }

    private fun scheduleNext(delay: Long) {
        if (active()) schedule(delay, ::renew)
    }
}
