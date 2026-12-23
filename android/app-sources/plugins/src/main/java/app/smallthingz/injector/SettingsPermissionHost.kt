package app.smallthingz.injector

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Eager Activity-owned result registration; a result belongs to its launch visit, never the latest UI. */
internal class SettingsPermissionHost(private val activity: ComponentActivity) {
    private val routes = SettingsPermissionResultRoutes()
    private var session: SettingsPermissionSession? = null
    private var restoredLiveVisit: String? = null
    private val batteryResult = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        deliver(SettingsPermissionResultRoutes.Kind.BATTERY)
    }

    /** A retired outstanding result requires the existing standalone Activity route for a new visit. */
    val canOpenVisit: Boolean get() = routes.canAttach(session?.visitId)

    fun restoreState(state: Bundle?) {
        val saved = state?.getBundle(STATE_KEY) ?: return
        check(session == null)
        restoredLiveVisit = saved.getString("live")
        SettingsPermissionResultRoutes.Kind.entries.forEach { kind ->
            val owner = saved.getString(kind.name) ?: return@forEach
            routes.restore(kind, owner, saved.getInt("${kind.name}_count", 1))
        }
    }

    fun saveState(state: Bundle) {
        state.putBundle(STATE_KEY, Bundle().apply {
            putString("live", session?.visitId ?: restoredLiveVisit)
            SettingsPermissionResultRoutes.Kind.entries.forEach { kind ->
                routes.owner(kind)?.let { owner ->
                    putString(kind.name, owner)
                    putInt("${kind.name}_count", routes.count(kind))
                }
            }
        })
    }

    internal fun attach(owner: SettingsPermissionSession) {
        check(session == null) { "Only one permission visit may own this Activity" }
        check(routes.canAttach(owner.visitId)) { "Retired permission result still owns this Activity route" }
        check(routes.canAttach(null) || restoredLiveVisit == owner.visitId) { "A retired visit cannot be reattached" }
        check(restoredLiveVisit == null || restoredLiveVisit == owner.visitId) { "Restore the original permission visit" }
        session = owner
        restoredLiveVisit = null
    }

    internal fun detach(owner: SettingsPermissionSession) {
        if (session === owner) session = null
        // Outstanding route IDs survive final dismissal until their own results arrive.
    }

    internal fun launchBattery(owner: SettingsPermissionSession, intent: Intent) {
        check(session === owner)
        routes.reserve(SettingsPermissionResultRoutes.Kind.BATTERY, owner.visitId)
        try { batteryResult.launch(intent) } catch (failure: RuntimeException) {
            routes.release(SettingsPermissionResultRoutes.Kind.BATTERY, owner.visitId)
            throw failure
        }
    }

    internal fun requestNotificationConsent(owner: SettingsPermissionSession): Boolean {
        check(session === owner)
        routes.reserve(SettingsPermissionResultRoutes.Kind.NOTIFICATIONS, owner.visitId)
        return try {
            CapabilityAccess.requestNotificationConsent(activity).also { requested ->
                if (!requested) routes.release(SettingsPermissionResultRoutes.Kind.NOTIFICATIONS, owner.visitId)
            }
        } catch (failure: RuntimeException) {
            routes.release(SettingsPermissionResultRoutes.Kind.NOTIFICATIONS, owner.visitId)
            throw failure
        }
    }

    fun onRequestPermissionsResult(requestCode: Int) {
        if (requestCode == CapabilityAccess.NOTIFICATION_REQUEST) deliver(SettingsPermissionResultRoutes.Kind.NOTIFICATIONS)
    }

    private fun deliver(kind: SettingsPermissionResultRoutes.Kind) {
        val visit = routes.complete(kind) ?: return
        val target = session?.takeIf { it.visitId == visit } ?: return
        when (kind) {
            SettingsPermissionResultRoutes.Kind.BATTERY -> target.onBatteryResult()
            SettingsPermissionResultRoutes.Kind.NOTIFICATIONS -> target.onNotificationResult()
        }
    }

    private companion object { const val STATE_KEY = "settings_permission_results" }
}

/**
 * No FIFO assumption across visits. Multiple launches by the same visit keep its slot occupied.
 * The registry may coalesce stopped-host results; an unobserved completion never silently frees a slot.
 */
internal class SettingsPermissionResultRoutes {
    enum class Kind { BATTERY, NOTIFICATIONS }
    private data class Slot(val owner: String, var count: Int)
    private val slots = mutableMapOf<Kind, Slot>()

    fun owner(kind: Kind): String? = slots[kind]?.owner
    fun count(kind: Kind): Int = slots[kind]?.count ?: 0
    fun canAttach(visit: String?): Boolean = slots.values.all { it.owner == visit }

    fun reserve(kind: Kind, visit: String) {
        val previous = slots[kind]
        check(previous == null || previous.owner == visit) { "An earlier visit still owns this result" }
        if (previous == null) slots[kind] = Slot(visit, 1) else previous.count++
    }

    fun release(kind: Kind, visit: String) {
        val slot = slots[kind] ?: return
        if (slot.owner != visit) return
        if (--slot.count == 0) slots.remove(kind)
    }

    fun complete(kind: Kind): String? = owner(kind)?.also { release(kind, it) }

    fun restore(kind: Kind, visit: String, count: Int) {
        check(kind !in slots)
        require(count > 0)
        slots[kind] = Slot(visit, count)
    }
}
