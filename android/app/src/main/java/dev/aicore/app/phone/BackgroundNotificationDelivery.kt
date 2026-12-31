package dev.aicore.app.phone

import java.util.UUID

/** Main-thread projection of the foreground service's exact last delivered
 * notification. This owns presentation only; never owns the background grant,
 * wake lock, authorization, service reachability or observer notifications. */
internal class BackgroundNotificationDelivery {
    private data class Delivery(val message: Int, val grant: UUID?)
    private var last: Delivery? = null

    fun needsDelivery(message: Int, grant: UUID?, force: Boolean = false): Boolean {
        if (force) clear()
        return last?.let { it.message == message && it.grant == grant } != true
    }

    fun delivered(message: Int, grant: UUID?) {
        last = Delivery(message, grant)
    }

    fun clear() { last = null }
}
