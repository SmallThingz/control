package dev.aicore.app.phone

/** An owned immutable appearance snapshot. Consult live configuration only for
 * equality; never retain the mutable configuration supplied by Resources. */
internal data class AgentRequestAppearance<Mode, Config>(
    val mode: Mode,
    val configuration: Config,
    val widthPixels: Int,
    val density: Float,
) {
    inline fun replacement(mode: Mode, configuration: Config, widthPixels: Int, density: Float,
        copyConfiguration: (Config) -> Config): AgentRequestAppearance<Mode, Config>? {
        // Data-class Float equality is compareTo, including signed zero and NaN.
        if (this.mode == mode && this.configuration == configuration &&
            this.widthPixels == widthPixels && this.density.compareTo(density) == 0) return null
        return AgentRequestAppearance(mode, copyConfiguration(configuration), widthPixels, density)
    }
}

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
        submit(fromGeneration) { response(); AgentRequestCommit.COMMITTED }
    }

    /** Only the live store owner can explicitly permit another attempt; stale callbacks stay retired. */
    fun submit(fromGeneration: Long, response: () -> AgentRequestCommit) {
        if (!active || fromGeneration != generation) return
        // A rejected/stale response must not be made actionable again by a later appearance change.
        phase = Phase.ANSWERED
        dispatchingResponse = true
        var disposition = AgentRequestCommit.UNAVAILABLE
        try { disposition = response() } finally {
            dispatchingResponse = false
            if (phase == Phase.ANSWERED && disposition == AgentRequestCommit.RETRYABLE) phase = Phase.ACTIVE
        }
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
