package dev.aicore.app.phone

/** Each service start has its own admission, including repeated starts for the same profile. */
internal class BackgroundControllerAdmission(private val profileId: String) {
    fun current(active: BackgroundControllerAdmission?, optedInProfileId: String?): Boolean =
        active === this && optedInProfileId == profileId

    fun accepts(profile: RememberedControllerProfile): Boolean =
        profile.id == profileId && profile.kind == RememberedControllerKind.ON_DEVICE_MCP
}

/** Runs on the service's main thread, with credential reads dispatched to its worker. */
internal class BackgroundControllerCredentialRecovery<T>(
    private val current: () -> Boolean,
    private val execute: (() -> Unit) -> Unit,
    private val schedule: (Long, () -> Unit) -> Unit,
    private val load: () -> RememberedControllerRead<T>,
    private val ready: (T) -> Unit,
    private val retrying: () -> Unit,
    private val failed: () -> Unit,
) {
    private var pending = false
    private var finished = false

    fun resume() {
        if (!pending && !finished && current()) attempt(1_000L)
    }

    private fun attempt(retryDelay: Long) {
        if (!current()) {
            pending = false
            return
        }
        pending = true
        execute {
            val result = if (current()) load() else RememberedControllerRead.Cancelled
            schedule(0) {
                pending = false
                if (!current()) return@schedule
                when (result) {
                    is RememberedControllerRead.Ready -> {
                        finished = true
                        ready(result.value)
                    }
                    RememberedControllerRead.Unavailable -> {
                        pending = true
                        retrying()
                        schedule(retryDelay) { attempt((retryDelay * 2).coerceAtMost(60_000L)) }
                    }
                    RememberedControllerRead.Changed, RememberedControllerRead.Missing -> {
                        finished = true
                        failed()
                    }
                    RememberedControllerRead.Cancelled -> Unit
                }
            }
        }
    }
}

/** The same background owner and grant must survive closing the expired pairing. */
internal fun <Session : Any> recoverExpiredBackgroundPairing(
    session: Session,
    ownedSession: () -> Session?,
    activeGrant: () -> BackgroundRunGrant?,
    release: (() -> Unit) -> Unit,
    restore: () -> Unit,
): Boolean {
    val grant = activeGrant() ?: return false
    if (ownedSession() !== session) return false
    release { if (ownedSession() === session && activeGrant() === grant) restore() }
    return true
}

/** A failed listener attempt releases partial standby state before the service retries. */
internal fun checkBackgroundListener(attempt: () -> Boolean, release: () -> Unit): Boolean = try {
    attempt()
} catch (_: Exception) {
    runCatching(release)
    false
}
