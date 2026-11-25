package dev.aicore.app.phone

/** Main-thread presentation lifetime, separate from the store's request and response capability. */
internal class AgentRequestOverlayLifetime<Appearance>(initialAppearance: Appearance) {
    private enum class Phase { NEW, ACTIVE, REPLACING, ANSWERED, CLOSED }
    private var phase = Phase.NEW
    private var dispatchingResponse = false
    var appearance = initialAppearance
        private set
    var generation = 0L
        private set
    // An attempted add can throw after attaching. Only a successful removal releases this slot.
    var windowReleased = true
        private set
    val active get() = phase == Phase.ACTIVE
    // The one synchronous response callback still undergoes AgentRequests.resolve validation.
    val canRespond get() = active || phase == Phase.ANSWERED && dispatchingResponse

    fun addingWindow() {
        check(phase == Phase.NEW && windowReleased)
        windowReleased = false
    }

    fun windowAdded() {
        check(phase == Phase.NEW && !windowReleased)
        phase = Phase.ACTIVE
    }

    fun respond(fromGeneration: Long, response: () -> Unit) {
        if (!active || fromGeneration != generation) return
        // A rejected/stale response must not be made actionable again by a later appearance change.
        phase = Phase.ANSWERED
        dispatchingResponse = true
        try { response() } finally { dispatchingResponse = false }
    }

    fun refresh(next: Appearance, retire: () -> Unit, install: (Long) -> Unit) {
        if (!active || next == appearance) return
        phase = Phase.REPLACING
        generation++
        try {
            retire()
            if (phase != Phase.REPLACING) return
            install(generation)
            if (phase != Phase.REPLACING) return
            appearance = next
            phase = Phase.ACTIVE
        } catch (failure: RuntimeException) {
            phase = Phase.CLOSED
            throw failure
        }
    }

    fun close(retire: () -> Unit, removeWindow: () -> Boolean) {
        phase = Phase.CLOSED
        try {
            retire()
        } finally {
            if (!windowReleased && removeWindow()) windowReleased = true
        }
    }
}

/** Reconstruction cannot turn a hidden, superseded or terminal request back into an overlay. */
internal fun agentRequestOverlayMatches(
    original: AgentRequestSnapshot,
    pending: AgentRequestSnapshot?,
    originalToken: String,
    currentToken: String?,
): Boolean = original.state == "pending" && original.delivery == "overlay" &&
    pending == original && originalToken == currentToken
