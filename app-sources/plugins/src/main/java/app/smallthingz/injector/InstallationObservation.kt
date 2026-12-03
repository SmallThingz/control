package app.smallthingz.injector

import java.io.Closeable

/**
 * UI-owned lifetime for a registration that performs synchronous reads on [execute].
 * start/close and runtime events belong to the UI thread; subscribe runs on the worker.
 * The runtime already posts events to main, including initial events before subscribe returns.
 */
internal class InstallationObservation(
    private val execute: (() -> Unit) -> Unit,
    private val dispatch: (() -> Unit) -> Unit,
    private val subscribe: ((PluginRuntimeState) -> Unit) -> Closeable,
    private val receive: (PluginRuntimeState) -> Unit,
    private val onRegistered: () -> Unit,
    private val onFailure: (Exception) -> Unit,
) : Closeable {
    private val lock = Any()
    @Volatile private var closed = false
    private var started = false
    private var handle: Closeable? = null

    fun start() {
        synchronized(lock) {
            if (closed || started) return
            started = true
        }
        try { execute(::register) } catch (failure: Exception) { failed(failure) }
    }

    private fun register() {
        if (closed) return
        val registered = try {
            subscribe { state -> if (!closed) receive(state) }
        } catch (failure: Exception) {
            failed(failure)
            return
        }
        val adopted = synchronized(lock) {
            if (closed) false else {
                handle = registered
                true
            }
        }
        // Stop may have retired the pending registration while subscribe held the runtime lock.
        if (!adopted) registered.close() else dispatch {
            // Initial runtime events were posted before subscribe returned; keep their FIFO order.
            if (!closed) onRegistered()
        }
    }

    private fun failed(failure: Exception) {
        dispatch {
            if (!closed) {
                close()
                onFailure(failure)
            }
        }
    }

    override fun close() {
        val registered = synchronized(lock) {
            if (closed) return
            closed = true
            handle.also { handle = null }
        }
        registered?.close()
    }
}
