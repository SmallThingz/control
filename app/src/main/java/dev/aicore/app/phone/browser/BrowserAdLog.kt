package dev.aicore.app.phone.browser

/** In-memory counts keyed by the matched built-in domain, never by the request URL or host. */
internal class BrowserAdLog {
    private val counts = linkedMapOf<String, Long>()

    @Synchronized
    fun record(ruleDomain: String) {
        counts[ruleDomain] = counts.getOrDefault(ruleDomain, 0L) + 1L
    }

    @Synchronized
    fun snapshot(): Map<String, Long> = counts.toMap()

    @Synchronized
    fun clear() = counts.clear()
}
