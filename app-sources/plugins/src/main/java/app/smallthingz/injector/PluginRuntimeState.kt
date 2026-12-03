package app.smallthingz.injector

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

data class PluginReceipt(
    val key: String, val id: String, val event: String, val status: String, val message: String,
    val revision: Long = 0,
    /** Existing journal provenance; null for legacy or synthetic receipts. */
    val generation: String? = null,
)

data class PluginRuntimeState(
    val id: String,
    val installationId: String?,
    val enabled: Boolean,
    val receipt: PluginReceipt?,
    val inputRevision: Long = 0,
    val refreshSuppressed: Boolean = false,
    val restoreAvailable: Boolean = false,
    val refreshIssue: String? = null,
) {
    internal inline fun <T> withRestoreApproval(generation: String, revision: Long?, plugin: InstalledPlugin?,
                                               readApproval: (String) -> String?, disable: () -> T): T {
        check(restoreAvailable && installationId == generation && plugin?.installationId == generation && receipt?.revision == revision) {
            "Plugin state changed. Reopen its actions."
        }
        check(plugin.approvedBy(readApproval(id))) { "Restore requires execution approval. Review and approve this installation in injector first." }
        return disable()
    }

    val requestedEnabled: Boolean? get() = when (receipt?.event) {
        "enable" -> true
        "disable" -> false
        else -> null
    }
    val busy: Boolean get() = receipt?.status == "running"
    val waiting: Boolean get() = receipt?.status == "waiting"
    val error: Boolean get() = receipt?.status in setOf("fail", "unknown")
}

/** Called under the runtime lock. Closing also fences notifications already queued on main. */
internal class PluginRuntimeEvents(private val post: (() -> Unit) -> Unit) {
    private class Observer(val id: String?, val receive: (PluginRuntimeState) -> Unit) {
        val active = AtomicBoolean(true)
    }
    private val observers = mutableListOf<Observer>()
    private val requests = mutableMapOf<String, MutableList<(PluginReceipt) -> Unit>>()

    fun request(key: String, callback: (PluginReceipt) -> Unit) {
        requests.getOrPut(key) { mutableListOf() }.add(callback)
    }

    fun observe(id: String?, initial: List<PluginRuntimeState>, receive: (PluginRuntimeState) -> Unit): Closeable {
        val observer = Observer(id, receive)
        synchronized(observers) { observers.add(observer) }
        initial.forEach { deliver(observer, it) }
        return Closeable {
            observer.active.set(false)
            synchronized(observers) { observers.remove(observer) }
        }
    }

    fun emit(state: PluginRuntimeState, request: PluginReceipt? = state.receipt) {
        val listeners = synchronized(observers) { observers.filter { it.id == null || it.id == state.id } }
        listeners.forEach { deliver(it, state) }
        request?.let { receipt ->
            val callbacks = if (receipt.status in setOf("running", "waiting"))
                requests[receipt.key]?.toList().orEmpty()
            else requests.remove(receipt.key).orEmpty()
            callbacks.forEach { callback -> post { callback(receipt) } }
        }
    }

    private fun deliver(observer: Observer, state: PluginRuntimeState) {
        post { if (observer.active.get()) observer.receive(state) }
    }
}
