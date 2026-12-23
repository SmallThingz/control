package dev.aicore.app.phone

import java.util.concurrent.atomic.AtomicBoolean

/** Maintains one protection lease for the acknowledged session owned by the foreground service. */
internal class BackgroundSessionProtection<Session : Any>(private val acquireWake: () -> AutoCloseable?) {
    class Lease<Session : Any>(val session: Session, private val wake: AutoCloseable?) : AutoCloseable {
        private val active = AtomicBoolean(true)
        fun isActive(): Boolean = active.get()

        override fun close() {
            if (active.getAndSet(false)) wake?.close()
        }
    }

    private var current: Lease<Session>? = null

    // The foreground service serializes ownership on the main thread.
    fun update(owner: Session?, admitted: Boolean = true): Lease<Session>? {
        val session = owner?.takeIf { admitted }
        if (current?.session === session) return current
        clear()
        return session?.let { Lease(it, acquireWake()).also { lease -> current = lease } }
    }

    fun leaseFor(session: Session): Lease<Session>? = current?.takeIf { it.session === session }

    fun clear() {
        val previous = current
        current = null
        previous?.close()
    }
}
