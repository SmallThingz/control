package app.smallthingz.injector

import java.util.UUID

internal data class PackageRefreshBatch(val id: String, val generation: String, val key: String, val slot: Int) {
    val isInventoryRetry get() = isInventoryRetryKey(key, generation)
    val minimumLatencyMs get() = if (isInventoryRetry) 30_000L else 2_000L
}

internal fun isInventoryRetryKey(key: String, generation: String) = key.startsWith("@job/$generation/packages/retry/")

/** Pending hints coalesce; a hint during execution needs one later inventory scan. */
internal class PackageRefreshQueue(
    private val schedule: (PackageRefreshBatch) -> Unit,
    private val restore: (String) -> PackageRefreshBatch? = { null },
    private val nonce: () -> String = { UUID.randomUUID().toString() },
) {
    private class State(var queued: PackageRefreshBatch? = null) {
        var active: PackageRefreshBatch? = null
        var dirtyGeneration: String? = null
        var slot = queued?.slot ?: 9
    }
    private val states = mutableMapOf<String, State>()

    @Synchronized fun changed(id: String, generation: String) {
        val state = states.getOrPut(id) { State(restore(id)) }
        if (state.queued?.generation == generation) return
        if (state.active != null) {
            state.dirtyGeneration = generation
            return
        }
        enqueue(id, generation, state, "@job/$generation/packages/${nonce()}")
    }

    /** A confirmed pre-write deferral gets one delayed successor, even without a newer hint. */
    @Synchronized fun inventoryDeferred(id: String, generation: String, completedKey: String): Boolean {
        if (isInventoryRetryKey(completedKey, generation)) return false // Periodic reconciliation remains armed.
        // Reconstruct the same fresh successor after losing either side of the DB/JobScheduler handoff.
        val retryId = UUID.nameUUIDFromBytes(completedKey.toByteArray(Charsets.UTF_8))
        val key = "@job/$generation/packages/retry/$retryId"
        val state = states.getOrPut(id) { State(restore(id)) }
        if (state.active?.generation?.let { it != generation } == true ||
            state.dirtyGeneration?.let { it != generation } == true ||
            state.queued?.generation?.let { it != generation } == true) return false
        if (state.active?.key == key || state.queued?.isInventoryRetry == true) return true
        enqueue(id, generation, state, key)
        state.dirtyGeneration = null
        return true
    }

    private fun enqueue(id: String, generation: String, state: State, key: String) {
        // Replacing a queued job is safe. A running job always uses the other slot.
        val slot = state.queued?.slot ?: if (state.slot == 8) 9 else 8
        val batch = PackageRefreshBatch(id, generation, key, slot)
        schedule(batch)
        state.queued = batch
    }

    @Synchronized fun started(batch: PackageRefreshBatch): Boolean {
        val state = states.getOrPut(batch.id) { State(restore(batch.id)) }
        if (state.active != null || state.queued?.let { it != batch } == true) return false
        state.queued = null
        state.active = batch
        state.slot = batch.slot
        return true
    }

    @Synchronized fun waitingForActive(batch: PackageRefreshBatch): Boolean =
        states[batch.id]?.let { it.active != null && it.queued == batch } == true

    @Synchronized fun finished(batch: PackageRefreshBatch, success: Boolean) {
        val state = states[batch.id] ?: return
        if (state.active != batch) return
        state.active = null
        val generation = state.dirtyGeneration
        state.dirtyGeneration = null
        // A lost/failed controller outcome must never create an automatic fresh request.
        if (success && generation != null) changed(batch.id, generation)
    }

    @Synchronized fun cancel(id: String) {
        states[id]?.apply { queued = null; dirtyGeneration = null }
    }
}

internal fun acceptsPackageHint(action: String?, scheme: String?, name: String?, replacing: Boolean): Boolean =
    scheme == "package" && !name.isNullOrBlank() && when (action) {
        // Updated packages emit ADDED as well as REPLACED; use only the completed REPLACED.
        "android.intent.action.PACKAGE_ADDED", "android.intent.action.PACKAGE_REMOVED" -> !replacing
        "android.intent.action.PACKAGE_REPLACED", "android.intent.action.PACKAGE_CHANGED" -> true
        else -> false
    }

internal fun packageRefreshEligible(plugin: InstalledPlugin?, generation: String, approved: Boolean,
                                    blocked: Boolean): Boolean = plugin != null &&
    plugin.installationId == generation && plugin.requestedOn && plugin.manifest.triggers.packageChanges &&
    plugin.manifest.session == null && plugin.manifest.runtime != "native" && approved && !blocked

internal fun isPackageRefresh(key: String, generation: String) = key.startsWith("@job/$generation/packages/")

internal fun isScheduledRefresh(key: String, generation: String, event: String): Boolean {
    val prefix = "@job/$generation/$event/"
    if (!key.startsWith(prefix)) return false
    val slot = key.substring(prefix.length)
    return slot.isNotEmpty() && slot.all { it in '0'..'9' }
}

/** MIUI's automatic hooks invoke the same controller refresh as a package event. */
internal fun usesPackageRefreshBarrier(plugin: InstalledPlugin, event: String, key: String): Boolean {
    val generation = plugin.installationId
    val manifest = plugin.manifest
    return isPackageRefresh(key, generation) || (event == "interval" || event == "boot") &&
        manifest.id == MIUI_RETENTION_ID && manifest.backend == "root" && manifest.runtime == "shell" &&
        manifest.triggers.packageChanges && isScheduledRefresh(key, generation, event)
}

/** No lock is held across the root check; admission must still hold when it returns. */
internal fun <T> dispatchPackageRefresh(validate: () -> Unit, rootReady: () -> Boolean, dispatch: () -> T): T {
    validate()
    check(rootReady()) { "Previously authorized root access is unavailable." }
    validate()
    return dispatch()
}

/** A failed one-shot must neither lose the periodic fallback nor starve another plugin. */
internal fun schedulePackageRefreshes(plugins: List<InstalledPlugin>, oneShot: (InstalledPlugin) -> Unit,
                                     periodic: (InstalledPlugin) -> Unit, failed: (Exception) -> Unit) {
    for (plugin in plugins) {
        try { oneShot(plugin) } catch (error: Exception) { failed(error) }
        try { periodic(plugin) } catch (error: Exception) { failed(error) }
    }
}
