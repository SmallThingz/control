package dev.aicore.app.phone

import android.content.Context
import dev.aicore.app.R
import java.util.concurrent.atomic.AtomicReference

internal enum class QuickLinkPhase(val closing: Boolean, val feedbackResource: Int? = null) {
    CREATING(false),
    READY(false),
    STOP_REQUESTED(true),
    CREATION_FAILED(true, R.string.rc_cloudflare_quick_start_failed),
    RATE_LIMITED(true, R.string.rc_cloudflare_quick_rate_limited),
    CONNECTION_LOST(true, R.string.rc_diag_bridge_disconnected);

    fun feedback(context: Context): String = feedbackResource?.let { context.getString(it) }.orEmpty()
}

/** One generation. Stop can arrive on main while the tunnel worker checks readiness or reaps the child. */
internal class QuickLinkProgress {
    private val current = AtomicReference(QuickLinkPhase.CREATING)
    val phase: QuickLinkPhase get() = current.get()

    fun markReady(): Boolean =
        current.compareAndSet(QuickLinkPhase.CREATING, QuickLinkPhase.READY) || phase == QuickLinkPhase.READY

    fun close(requested: Boolean, rateLimited: Boolean = false): QuickLinkPhase = current.updateAndGet { previous ->
        when {
            previous.closing -> previous
            requested -> QuickLinkPhase.STOP_REQUESTED
            previous == QuickLinkPhase.READY -> QuickLinkPhase.CONNECTION_LOST
            rateLimited -> QuickLinkPhase.RATE_LIMITED
            else -> QuickLinkPhase.CREATION_FAILED
        }
    }
}
