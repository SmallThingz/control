package dev.aicore.app.phone.browser

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** A visible overview owns one batch. Retiring it only skips disposable preview reads,
 * not the serial worker's persistent capture or cleanup work. */
internal class BrowserPreviewReadLease {
    private val retired = AtomicBoolean(false)
    val active: Boolean get() = !retired.get()
    fun retire() { retired.set(true) }
}

/** Main-thread owner: repeated visible/layout callbacks cannot enqueue a
 * second batch, and a retired lease can never become current again. */
internal class BrowserPreviewReadOwner {
    private var current: BrowserPreviewReadLease? = null

    fun begin(): BrowserPreviewReadLease? {
        if (current != null) return null
        return BrowserPreviewReadLease().also { current = it }
    }

    fun owns(lease: BrowserPreviewReadLease): Boolean = current === lease && lease.active

    fun retire() {
        current?.retire()
        current = null
    }
}

/** Check admission both before the expensive decode and at the main-thread
 * handoff. Until delivery, the result belongs exclusively to this request. */
internal fun <T : Any> queueBrowserPreviewRead(
    worker: Executor,
    lease: BrowserPreviewReadLease,
    decode: () -> T?,
    post: (Runnable) -> Boolean,
    discard: (T) -> Unit,
    deliver: (T?) -> Unit,
) {
    if (!lease.active) return
    worker.execute {
        if (!lease.active) return@execute
        val value = decode()
        if (!lease.active) {
            value?.let(discard)
            return@execute
        }
        val posted = post(Runnable {
            if (lease.active) deliver(value) else value?.let(discard)
        })
        if (!posted) value?.let(discard)
    }
}
