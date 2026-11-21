package dev.aicore.app.phone

/** Each service start has its own admission, including repeated starts for the same profile. */
internal class BackgroundControllerAdmission(private val profileId: String) {
    fun current(active: BackgroundControllerAdmission?, optedInProfileId: String?): Boolean =
        active === this && optedInProfileId == profileId

    fun accepts(profile: RememberedControllerProfile): Boolean =
        profile.id == profileId && profile.kind == RememberedControllerKind.ON_DEVICE_MCP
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
