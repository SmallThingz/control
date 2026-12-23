package app.smallthingz.injector

/** Durable revisions order transitions across callbacks, reopen snapshots and different requests. */
internal fun acceptDetailReceipt(current: PluginReceipt?, next: PluginReceipt, freshSnapshot: Boolean = false): Boolean {
    if (current == null) return true
    if (current.revision != 0L || next.revision != 0L) return next.revision > current.revision
    if (current.key != next.key) return true
    if (current.status !in setOf("running", "waiting")) return false
    return current.status == "running" || next.status != "running" || freshSnapshot
}
