package dev.aicore.app.phone

/** Each service start has its own admission, including repeated starts for the same profile. */
internal class BackgroundControllerAdmission(private val profileId: String) {
    fun current(active: BackgroundControllerAdmission?, optedInProfileId: String?): Boolean =
        active === this && optedInProfileId == profileId

    fun accepts(profile: RememberedControllerProfile): Boolean =
        profile.id == profileId && profile.kind == RememberedControllerKind.ON_DEVICE_MCP
}

/** A failed listener attempt releases partial standby state before the service retries. */
internal fun checkBackgroundListener(attempt: () -> Boolean, release: () -> Unit): Boolean = try {
    attempt()
} catch (_: Exception) {
    runCatching(release)
    false
}
