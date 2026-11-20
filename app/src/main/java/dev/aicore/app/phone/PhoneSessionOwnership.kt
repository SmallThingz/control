package dev.aicore.app.phone

import java.util.concurrent.atomic.AtomicBoolean

/** Main-thread ownership. Workers only read the atomic revocation flag. */
internal class PhoneSessionOwnership<Presentation : Any> {
    private val active = AtomicBoolean(true)
    val isActive: Boolean get() = active.get()
    var presentation: Presentation? = null
        private set
    var service: Any? = null
        private set

    fun attach(presentation: Presentation): Boolean {
        if (!isActive || this.presentation?.let { it !== presentation } == true) return false
        this.presentation = presentation
        return true
    }

    fun detach(presentation: Presentation): Boolean {
        if (this.presentation !== presentation) return false
        this.presentation = null
        return true
    }

    fun transferTo(service: Any): Boolean {
        if (!isActive || this.service?.let { it !== service } == true) return false
        this.service = service
        return true
    }

    fun canDispatch(unlocked: Boolean, targetAvailable: Boolean, foregroundFocused: Boolean,
        backgroundPromoted: Boolean, requiresVisible: Boolean): Boolean = isActive && unlocked && targetAvailable &&
        (presentation != null && foregroundFocused || service != null && backgroundPromoted && !requiresVisible)

    fun revoke(): Boolean {
        if (!active.compareAndSet(true, false)) return false
        service = null
        return true
    }
}
