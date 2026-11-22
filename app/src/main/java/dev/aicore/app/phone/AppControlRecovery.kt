package dev.aicore.app.phone

/** Owner-thread state. A lost reply retains the exact transition for idempotent retry. */
internal class AppControlRecovery {
    data class Transition(val enabled: Boolean, val epoch: Long)

    var admitted = false
        private set
    var needsPersistence = false
        private set
    var epoch = 0L
        private set
    var enabled = false
        private set
    var pending: Transition? = null
        private set
    private var desired = false
    private var suspendRequired = false
    private var revoked = false
    private var retryDelay = 1000L

    val agentApprovalReady: Boolean get() = enabled && desired && !suspendRequired && pending == null && !revoked

    fun canRetryReadiness(interactive: Boolean): Boolean = admitted && !revoked && interactive

    fun shouldRetryAfterWake(pendingRetry: Boolean, background: Boolean): Boolean =
        pendingRetry || background && admitted && !revoked

    fun nextRetryDelay(): Long = retryDelay.also { retryDelay = (it * 2L).coerceAtMost(30_000L) }

    fun resetRetryDelay() { retryDelay = 1000L }

    fun acknowledgeInitial(enabled: Boolean, epoch: Long, authorizedDormant: Boolean = false,
        requiresPersistence: Boolean = false) {
        require(enabled || authorizedDormant)
        require(!enabled || !requiresPersistence)
        check(this.epoch == 0L && epoch > 0)
        this.epoch = epoch
        this.enabled = enabled
        admitted = !revoked
        needsPersistence = requiresPersistence && !revoked
        desired = enabled && !revoked
    }

    fun confirmPersistence() { needsPersistence = false }

    fun want(enabled: Boolean) { desired = enabled && admitted && !needsPersistence }

    fun suspend() {
        desired = false
        suspendRequired = true
    }

    fun revoke() {
        admitted = false
        needsPersistence = false
        revoked = true
        suspend()
    }

    fun next(): Transition? {
        pending?.let { return it }
        if (epoch == 0L) return null
        val target = desired && admitted && !suspendRequired
        if (enabled == target) {
            if (!enabled && suspendRequired) {
                suspendRequired = false
                return next()
            }
            return null
        }
        return Transition(target, epoch).also { pending = it }
    }

    fun acknowledge(sent: Transition, enabled: Boolean, epoch: Long) {
        check(pending == sent && enabled == sent.enabled && epoch == Math.addExact(sent.epoch, 1L))
        this.epoch = epoch
        this.enabled = enabled
        pending = null
        if (!enabled) suspendRequired = false
    }
}


/** Tracks changes to actual Android permission, independent of the settings entry point. */
internal class AppControlPermissionEdge(initial: Boolean?) {
    private var previous = initial
    var generation = 0L
        private set

    fun observe(granted: Boolean?): Boolean {
        if (granted == null) return false
        val newlyGranted = granted && previous == false
        if (granted != previous) generation++
        previous = granted
        return newlyGranted
    }

    fun acceptsGrant(sentGeneration: Long, granted: Boolean?) =
        sentGeneration == generation && previous == true && granted == true
}

/** Keeps this Activity's existing pairing alive for its own Android Settings launch. */
internal class AppControlSettingsVisit<P : Any>(private val owner: P, private val until: Long) {
    var leftControl = false
        private set

    fun markLeft() { leftControl = true }

    fun covers(presentation: P?, now: Long) = presentation === owner && now < until
}
