package dev.aicore.app.phone

import java.util.concurrent.atomic.AtomicBoolean

/** A swipe-only keyguard can be showing while the user and their app storage are unlocked. */
internal fun phoneActionUnlocked(
    userUnlocked: Boolean,
    deviceLocked: Boolean,
    keyguardShowing: Boolean,
    keyguardSecure: Boolean,
    allowNonsecureKeyguard: Boolean,
): Boolean = userUnlocked && !deviceLocked &&
    (!keyguardShowing || allowNonsecureKeyguard && !keyguardSecure)

/** The live service lease grants command access after the Android user first unlocks. */
internal class PhoneCommandAdmission(
    private val sessionActive: () -> Boolean,
    private val userUnlocked: () -> Boolean,
    private val presentationUnlocked: () -> Boolean,
    private val backgroundLease: (() -> Boolean)?,
) {
    fun isAllowed(): Boolean =
        sessionActive() && userUnlocked() && (backgroundLease?.invoke() ?: presentationUnlocked())
}

/** Main-thread ownership. Workers only read the atomic revocation flag. */
internal class PhoneSessionOwnership<Presentation : Any> {
    class AppearanceRecreation<P : Any>(internal val previous: P, internal val expiresAt: Long)

    private val active = AtomicBoolean(true)
    val isActive: Boolean get() = active.get()
    var presentation: Presentation? = null
        private set
    var service: Any? = null
        private set
    var appearanceRecreation: AppearanceRecreation<Presentation>? = null
        private set

    fun beginAppearanceRecreation(previous: Presentation, expiresAt: Long): AppearanceRecreation<Presentation>? {
        if (!isActive || presentation !== previous || appearanceRecreation != null) return null
        return AppearanceRecreation(previous, expiresAt).also { appearanceRecreation = it }
    }

    fun isRecreatingAppearance(now: Long) = isActive && appearanceRecreation?.let { now < it.expiresAt } == true

    fun ownsAppearanceRecreation(token: AppearanceRecreation<Presentation>, previous: Presentation, now: Long) =
        appearanceRecreation === token && token.previous === previous && isRecreatingAppearance(now)

    fun finishAppearanceRecreation(token: AppearanceRecreation<Presentation>, next: Presentation, now: Long): Boolean {
        if (appearanceRecreation !== token || !isRecreatingAppearance(now) || presentation != null) return false
        appearanceRecreation = null
        return attach(next)
    }

    fun clearAppearanceRecreation(token: AppearanceRecreation<Presentation>): Boolean {
        if (appearanceRecreation !== token) return false
        appearanceRecreation = null
        return true
    }

    fun attach(presentation: Presentation): Boolean {
        if (!isActive || appearanceRecreation != null ||
            this.presentation?.let { it !== presentation } == true) return false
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

    fun dispatchRejection(unlocked: Boolean, targetAvailable: Boolean, foregroundFocused: Boolean,
        backgroundPromoted: Boolean, requiresVisible: Boolean): String? = when {
        !targetAvailable -> "unavailable"
        isActive && unlocked && (presentation != null && foregroundFocused ||
            service != null && backgroundPromoted && !requiresVisible) -> null
        else -> "cancelled"
    }

    fun revoke(): Boolean {
        if (!active.compareAndSet(true, false)) return false
        service = null
        appearanceRecreation = null
        return true
    }
}
