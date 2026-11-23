package dev.aicore.app.phone.browser.cdp

import java.util.concurrent.atomic.AtomicBoolean

/** A lost reply after a possible mutation is never permission to replay or switch transports. */
internal class CdpDispatchState(private val mutates: Boolean) {
    private val dispatched = AtomicBoolean()
    fun markDispatched() { dispatched.set(true) }
    fun failure(cancelled: Boolean): String =
        if (mutates && dispatched.get()) "unknown" else if (cancelled) "cancelled" else "unavailable"
}
