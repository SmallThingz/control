package app.smallthingz.injector

import org.json.JSONObject
import java.util.UUID

internal const val VERIFY_RESTORATION = "verify-restoration"

/** The current native worker supplies its own read-only inspector; older workers use the pinned fallback. */
internal fun supportsBatteryRestorationVerification(manifest: PluginManifest): Boolean =
    BatteryRestorationInspection.supports(manifest) ||
        (manifest.id == "battery-charge-limit" && manifest.backend == "root" && manifest.runtime == "binary" &&
            manifest.session == PluginSessionSpec("stdin-lease-v1", "native-charge") &&
            manifest.hooks.inspect == "native-charge")

internal data class BatteryRestorationVerification private constructor(
    val generation: String,
    val nonce: String,
    val ownerRecord: String,
    val recoveryRecord: String?,
    val startRequest: String?,
) {
    fun matches(
        generation: String?, live: Boolean, owner: String?, recovery: String?, revision: Long?, expectedRevision: Long,
    ): Boolean = !live && this.generation == generation && ownerRecord == owner &&
        recoveryRecord == recovery && revision == expectedRevision

    fun ownedRequests(id: String): List<String?> = listOf(
        startRequest, "@session/$nonce/lost/$id", "@session/$nonce/service-stop", "@recovery/$nonce/restore",
    )

    companion object {
        fun capture(generation: String, ownerRecord: String?, recoveryRecord: String?): BatteryRestorationVerification {
            val record = JSONObject(checkNotNull(ownerRecord) { "No recorded Battery session is available." })
            check(record.optString("generation") == generation) { "Session installation changed." }
            val nonce = record.optString("nonce")
            check(runCatching { UUID.fromString(nonce).toString() }.getOrNull() == nonce) {
                "The recorded Battery session identity is invalid."
            }
            check(recoveryRecord == null || JSONObject(recoveryRecord).optString("owner") == nonce) {
                "Battery recovery belongs to another session."
            }
            val request = record.optString("request").takeIf { it.isNotEmpty() }
            return BatteryRestorationVerification(generation, nonce, ownerRecord, recoveryRecord, request)
        }
    }
}

internal fun verifyBatteryRestoration(
    checkCurrent: () -> Unit,
    rootReady: () -> Boolean,
    inspect: () -> SessionInspection,
    settle: () -> Unit,
) {
    checkCurrent()
    check(rootReady()) { "Previously authorized root is unavailable." }
    checkCurrent()
    inspect().reconcile(hasLiveOwner = false, recordRestoration = settle)
}
