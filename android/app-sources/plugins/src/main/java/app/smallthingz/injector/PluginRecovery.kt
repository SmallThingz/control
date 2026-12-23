package app.smallthingz.injector

import android.app.ApplicationExitInfo
import android.content.Context
import android.util.Log
import app.smallthingz.injector.awake.ScreenAwakeCapability
import java.io.File
import java.util.UUID
import org.json.JSONObject

internal data class DesiredSession(
    val generation: String, val owner: String, val request: String,
    val boot: Int, val deadline: Long, val recordedAt: Long, val process: String, val deferred: Boolean = false,
    val nativeDuration: String? = null, val screenOffBehavior: String? = null, val pausedRemainingMs: Long? = null,
) {
    val restoreKey get() = "@recovery/$owner/restore"
    val serviceStopKey get() = "@session/$owner/service-stop"
    val startKey get() = "@recovery/$owner/start"

    private fun isDeferredNativeStart(receipt: PluginReceipt): Boolean =
        receipt.event in setOf("enable", "run") && receipt.status == "cancelled" &&
            (receipt.key == startKey || receipt.key.startsWith("$startKey/") &&
                receipt.key.removePrefix("$startKey/").toLongOrNull() != null)

    // Preserve the confirmed acquisition event, including across successive process deaths.
    // A bare enabled flag or unconfirmed request never supplies Run authority.
    fun nativeStartEvent(history: List<PluginReceipt>): String = requireNotNull(history.singleOrNull {
        it.key == request && it.status == "success" && it.event in setOf("enable", "run")
    }) { "Missing confirmed native acquisition." }.event

    fun nativeStartKey(history: List<PluginReceipt>): String =
        history.filter(::isDeferredNativeStart).maxOfOrNull { it.revision }?.let { "$startKey/$it" } ?: startKey

    fun step(current: String, approved: Boolean, currentBoot: Int, now: Long,
             history: List<PluginReceipt>, root: Boolean, journalOwner: String?, rootChecked: Boolean = false): RecoveryStep {
        if (deferred || generation != current || !approved || boot != currentBoot ||
            deadline < 0 || deadline != 0L && now >= deadline || !validNativeLease())
            return RecoveryStep.STOP
        val confirmed = history.find {
            it.key == request && it.status == "success" &&
                (it.event == "enable" || it.event == "run" || (root && it.event == "configure"))
        } ?: return RecoveryStep.STOP
        val later = history.filter { it.revision > confirmed.revision &&
            !(it.event == "configure" && it.status in setOf("success", "fail", "cancelled")) }
        if (later.any { it.key != restoreKey && it.key != serviceStopKey &&
                !(it.key == "@session/$owner/lost/${it.id}" && it.status == "unknown") &&
                (root || !isDeferredNativeStart(it)) })
            return RecoveryStep.STOP
        if (!root) return RecoveryStep.START
        val restoration = later.find { it.key == restoreKey } ?: later.find { it.key == serviceStopKey }
        return when {
            restoration == null && journalOwner == owner -> if (rootChecked) RecoveryStep.RESTORE else RecoveryStep.CHECK_ROOT
            restoration?.status == "success" && journalOwner == null -> if (rootChecked) RecoveryStep.START else RecoveryStep.CHECK_ROOT
            else -> RecoveryStep.STOP
        }
    }
    internal fun validNativeLease(): Boolean {
        if (nativeDuration == null && screenOffBehavior == null && pausedRemainingMs == null) return true
        val original = when (nativeDuration) {
            "indefinite" -> 0L
            "300", "900", "1800", "3600", "18000" -> nativeDuration.toLong() * 1000
            else -> return false
        }
        if (screenOffBehavior !in setOf("turn_off", "pause", "restart")) return false
        val remaining = pausedRemainingMs
        if (remaining == null) return if (original == 0L) deadline == 0L else deadline > 0
        return deadline == 0L && if (original == 0L) remaining == 0L else remaining in 1..original
    }

}

internal fun recoveryRequestGenerationMatches(recordedGeneration: String?, desired: DesiredSession, root: Boolean,
                                             journalGeneration: String?, journalOwner: String?,
                                             restoredGeneration: String?): Boolean =
    if (recordedGeneration != null) recordedGeneration == desired.generation
    else root && (journalGeneration == desired.generation && journalOwner == desired.owner ||
        restoredGeneration == desired.generation)

/** The lightweight entry-point gate never converts an enabled flag into a new request. */
internal fun recoveryHostNeeded(desired: List<DesiredSession>, process: String, boot: Int, now: Long,
                                sdk: Int, exits: List<RecoveryExit>): Boolean = desired.any {
    it.process != process && it.boot == boot && it.deadline >= 0 && (it.deadline == 0L || now < it.deadline) &&
        it.validNativeLease() && exitDecision(sdk, exits, it) == ExitDecision.CONTINUE
}

/** Recheck a reserved recovery operation without treating its own running receipt as a rival.
 * Every other receipt (including another recovery attempt) retains the ordinary replay fence. */
internal fun recoveryDispatchStep(desired: DesiredSession, persisted: DesiredSession?, foreground: Boolean,
                                 generation: String, approved: Boolean, boot: Int, now: Long,
                                 history: List<PluginReceipt>, root: Boolean, journalOwner: String?,
                                 operation: PluginReceipt): RecoveryStep {
    if (!foreground || persisted != desired || operation.status != "running") return RecoveryStep.STOP
    val prior = history.filterNot { it.key == operation.key }
    val expected = when (operation.event) {
        "disable" -> if (root) desired.restoreKey else return RecoveryStep.STOP
        "enable", "run" -> {
            if (root) {
                if (operation.event != "enable") return RecoveryStep.STOP
                desired.startKey
            } else {
                if (runCatching { desired.nativeStartEvent(prior) }.getOrNull() != operation.event) return RecoveryStep.STOP
                desired.nativeStartKey(prior)
            }
        }
        else -> return RecoveryStep.STOP
    }
    if (operation.key != expected || history.none { it == operation }) return RecoveryStep.STOP
    return desired.step(generation, approved, boot, now, prior, root, journalOwner, rootChecked = true)
}

internal enum class RecoveryStep { STOP, CHECK_ROOT, RESTORE, START }

internal enum class ExitDecision { CONTINUE, DEFER, CLEAR }

internal data class RecoveryExit(val reason: Int, val timestamp: Long)

internal fun exitDecision(sdk: Int, exits: List<RecoveryExit>, desired: DesiredSession): ExitDecision {
    var defer = desired.deferred
    // API 28–29 lack process exit history. Explicit in-app stops still clear durable intent.
    if (sdk >= 30) for (exit in exits) {
        if (exit.timestamp < desired.recordedAt) continue
        when (exit.reason) {
            ApplicationExitInfo.REASON_USER_STOPPED -> return ExitDecision.CLEAR
            ApplicationExitInfo.REASON_USER_REQUESTED -> {
                if (sdk >= 34) return ExitDecision.CLEAR
                defer = true // Also reported for package updates before API 34.
            }
        }
    }
    return if (defer) ExitDecision.DEFER else ExitDecision.CONTINUE
}

internal object PluginRecovery {
    val processId = UUID.randomUUID().toString()
    private val nativeRecoveryFence = NativeRecoveryFence()
    private fun prefs(context: Context) = context.getSharedPreferences("plugin-desired-sessions", Context.MODE_PRIVATE)

    @Synchronized fun get(context: Context, generation: String): DesiredSession? =
        prefs(context).getString(generation, null)?.let { raw ->
            runCatching {
                val json = JSONObject(raw)
                val owner = json.getString("owner")
                if (nativeRecoveryFence.blocks(context.noBackupFilesDir, owner)) return@runCatching null
                val remaining = json.opt("pausedRemainingMs")
                require(remaining == null || remaining is Int || remaining is Long)
                DesiredSession(generation, owner, json.getString("request"), json.getInt("boot"),
                    json.getLong("deadline"), json.getLong("recordedAt"), json.getString("process"), json.optBoolean("deferred", false),
                    if (json.has("nativeDuration")) json.get("nativeDuration") as String else null,
                    if (json.has("screenOffBehavior")) json.get("screenOffBehavior") as String else null,
                    (remaining as Number?)?.toLong()).takeIf { it.validNativeLease() }
            }.getOrNull()
        }

    /** Linearization point shared by root/native publication, notification Stop and host expiry.
     * The caller retains Runtime.lock and its full receipt/generation admission checks. Throwing
     * here enters the caller's existing exact-owner restoration/rollback path. */
    @Synchronized fun publishSuccessor(context: Context, expected: DesiredSession?, host: RecoveryForeground?,
                                      owner: String, request: String, stop: () -> Unit, publish: () -> Unit) {
        check(host == null || expected != null) { "Missing recovery intent." }
        if (expected != null) {
            check(get(context, expected.generation) == expected && host?.active != false) {
                "Recovery intent was revoked or changed before publication."
            }
            // Register before persistence so Stop also covers a partially completed publication.
            host?.published(expected, owner, request, stop)
        }
        publish()
    }

    @Synchronized fun remember(context: Context, generation: String, owner: String, request: String, deadline: Long) {
        val json = record(context, owner, request).put("deadline", deadline)
        check(prefs(context).edit().putString(generation, json.toString()).commit())
    }

    @Synchronized fun rememberNative(context: Context, request: String, event: ScreenAwakeCapability.Event) {
        val json = record(context, event.sessionId, request)
        writeNativeLease(json, event)
        check(prefs(context).edit().putString(event.installationId, json.toString()).commit())
    }

    @Synchronized fun reuseNative(context: Context, request: String, event: ScreenAwakeCapability.Event): Boolean {
        val store = prefs(context)
        val saved = store.getString(event.installationId, null) ?: return false
        if (get(context, event.installationId)?.owner != event.sessionId) return false
        val json = JSONObject(saved).put("request", request)
        val committed = store.edit().putString(event.installationId, json.toString()).commit()
        if (!committed) {
            // SharedPreferences can publish the new value in memory before a failed disk write.
            store.edit().putString(event.installationId, saved).commit()
        }
        check(committed)
        return true
    }

    @JvmStatic fun ownsNativeLease(context: Context, generation: String, owner: String): Boolean =
        synchronized(this) { get(context, generation)?.owner == owner }

    @JvmStatic fun updateNativeLease(context: Context, event: ScreenAwakeCapability.Event) = synchronized(this) {
        val store = prefs(context)
        val raw = store.getString(event.installationId, null) ?: return@synchronized
        val json = JSONObject(raw)
        if (json.getString("owner") != event.sessionId) return@synchronized
        writeNativeLease(json, event)
        check(store.edit().putString(event.installationId, json.toString()).commit())
    }

    private fun record(context: Context, owner: String, request: String) =
        JSONObject().put("owner", owner).put("request", request).put("boot", PluginJobService.bootCount(context))
            .put("recordedAt", System.currentTimeMillis()).put("process", processId)

    private fun writeNativeLease(json: JSONObject, event: ScreenAwakeCapability.Event) {
        json.put("deadline", event.expiresAtElapsedRealtime).put("nativeDuration", event.duration)
            .put("screenOffBehavior", event.screenOffBehavior)
        if (event.pausedRemainingMs >= 0) json.put("pausedRemainingMs", event.pausedRemainingMs)
        else json.remove("pausedRemainingMs")
    }

    @Synchronized fun defer(context: Context, desired: DesiredSession) {
        val store = prefs(context)
        val raw = store.getString(desired.generation, null) ?: return
        val json = JSONObject(raw)
        if (json.getString("owner") != desired.owner || json.optBoolean("deferred", false)) return
        check(store.edit().putString(desired.generation, json.put("deferred", true).toString()).commit())
    }

    @JvmStatic fun forgetOwner(context: Context, owner: String?) = synchronized(this) {
        if (owner.isNullOrEmpty()) return@synchronized
        for (generation in prefs(context).all.keys) {
            stopNative(context, generation, owner)
        }
    }

    @JvmStatic fun stopNative(context: Context, generation: String, owner: String?) = synchronized(this) {
        val store = prefs(context)
        val raw = store.getString(generation, null) ?: return@synchronized
        val recordedOwner = runCatching { JSONObject(raw).getString("owner") }.getOrNull() ?: return@synchronized
        if (owner != null && recordedOwner != owner) return@synchronized
        nativeRecoveryFence.clear(context.noBackupFilesDir, recordedOwner) {
            store.edit().remove(generation).commit()
        }?.let {
            Log.e("InjectorRecovery", "Screen-awake recovery clear unconfirmed for $generation/$recordedOwner", it)
        }
    }

    @JvmStatic fun forget(context: Context, generation: String, owner: String?) = synchronized(this) {
        if (owner != null && get(context, generation)?.owner != owner) return@synchronized
        check(prefs(context).edit().remove(generation).commit())
    }

    @Synchronized fun restorationRecord(context: Context, generation: String): String? =
        prefs(context).getString(generation, null)

    @Synchronized fun settleVerifiedRestoration(context: Context, generation: String, expected: String?, disable: () -> Unit) {
        val store = prefs(context)
        check(store.getString(generation, null) == expected) { "Battery recovery intent changed during verification." }
        disable()
        if (expected != null && !store.edit().remove(generation).commit()) {
            if (!store.edit().putString(generation, expected).commit())
                throw PluginUnknown("Could not preserve Battery recovery intent.")
            error("Could not clear the verified Battery recovery intent.")
        }
    }
}

/** Called under the PluginRecovery lock. A failed clear must never authorize a stale session. */
internal class NativeRecoveryFence {
    private val uncertainOwners = mutableSetOf<String>()

    fun blocks(directory: File, owner: String): Boolean =
        owner in uncertainOwners || marker(directory, owner)?.exists() == true

    fun clear(directory: File, owner: String, remove: () -> Boolean): RuntimeException? {
        return try {
            check(remove()) { "Could not clear screen-awake recovery record." }
            null
        } catch (failure: RuntimeException) {
            uncertainOwners.add(owner)
            runCatching {
                val fence = checkNotNull(marker(directory, owner))
                check(fence.createNewFile() || fence.isFile) { "Could not persist screen-awake recovery fence." }
            }.exceptionOrNull()?.let(failure::addSuppressed)
            failure
        }
    }

    private fun marker(directory: File, owner: String): File? =
        if (runCatching { UUID.fromString(owner).toString() }.getOrNull() == owner)
            File(directory, "screen-awake-stop-$owner") else null
}
