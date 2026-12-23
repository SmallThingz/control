package app.smallthingz.injector

/** Only absence before dispatch selects fallback. A live failure is never retried as a restart. */
internal fun <T> applySessionSettings(live: (() -> T)?, restart: (() -> T)?): T {
    if (live != null) return live()
    return requireNotNull(restart) { "This plugin has no live settings handler." }.invoke()
}

internal fun <T> restartConfirmedSession(stop: () -> PluginSessionSupervisor.End, start: () -> T): T {
    val end = stop()
    if (!end.restored) throw PluginUnknown(end.summary, end.log.toByteArray(Charsets.UTF_8))
    return start()
}

/** Stop/owner loss and durable acceptance/publication make one ordered decision. */
internal fun commitSessionSettings(lock: Any, current: () -> Boolean, record: () -> Unit, publish: () -> Unit) =
    synchronized(lock) {
        if (!current()) throw PluginUnknown("Session ended before settings publication.")
        record()
        publish()
    }

internal fun requireSettingsRestart(sameInstallation: Boolean, approved: Boolean, requested: Boolean) {
    check(sameInstallation && approved) { "Settings admission changed." }
    check(requested) { "A newer lifecycle request cancelled settings restart." }
}

internal fun finishSessionSettings(claim: java.io.Closeable, settled: () -> Unit) {
    try { claim.close() } finally { settled() }
}

/** Configure has its own completion; ordinary Enable requests joining startup must still settle. */
internal class SessionStartRequests(receipt: PluginReceipt, private val settings: java.util.concurrent.CompletableFuture<Unit>?) {
    val requestKey = receipt.key
    val ordinary = mutableListOf<PluginReceipt>().apply { if (settings == null) add(receipt) }
    fun ready(complete: (PluginReceipt) -> Unit) {
        ordinary.forEach(complete)
        settings?.complete(Unit)
    }
    fun finish(complete: (PluginReceipt) -> Unit) = ordinary.forEach(complete)
}
