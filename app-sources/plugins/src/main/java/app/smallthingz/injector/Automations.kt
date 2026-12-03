package app.smallthingz.injector

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal const val MIN_AUTOMATION_INTERVAL_MINUTES = 15
internal const val MAX_AUTOMATION_INTERVAL_MINUTES = 7 * 24 * 60
internal const val MAX_AUTOMATIONS = 16
internal const val MAX_AUTOMATION_ID = 0xffff

internal sealed interface AutomationAction {
    data class LaunchApp(val packageName: String) : AutomationAction
    data class ScreenTimeout(val seconds: Int) : AutomationAction
    data class Haptics(val enabled: Boolean) : AutomationAction
}

internal data class LauncherApp(val packageName: String, val label: String)

internal data class Automation(
    val id: Int,
    val action: AutomationAction,
    val intervalMinutes: Int,
    val enabled: Boolean,
)

internal enum class AutomationSchedule { DISABLED, SCHEDULED, NOT_SCHEDULED }
internal data class AutomationResult(val timestampMillis: Long, val message: String)
internal data class AutomationStatus(
    val automation: Automation,
    val schedule: AutomationSchedule,
    val lastResult: AutomationResult?,
)

internal fun automationIntervalMillis(minutes: Int): Long {
    require(minutes in MIN_AUTOMATION_INTERVAL_MINUTES..MAX_AUTOMATION_INTERVAL_MINUTES) {
        "Choose an interval of 15 minutes to 7 days."
    }
    return minutes * 60_000L
}

private val packageNamePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)*")

private fun validPackageName(name: String) = name.length in 1..255 && packageNamePattern.matches(name)

private fun AutomationAction.validate() {
    when (this) {
        is AutomationAction.LaunchApp -> require(validPackageName(packageName)) { "Choose an installed launcher app." }
        is AutomationAction.ScreenTimeout -> require(seconds in 15..600) { "Choose a timeout of 15 to 600 seconds." }
        is AutomationAction.Haptics -> Unit
    }
}

internal data class AutomationRecord(
    val automation: Automation,
    val version: Int = 0,
    val lastResult: AutomationResult? = null,
) {
    fun withEnabled(enabled: Boolean): AutomationRecord {
        if (automation.enabled == enabled) return this
        check(version < Int.MAX_VALUE) { "This workflow can no longer be changed. Create a new one." }
        return copy(automation = automation.copy(enabled = enabled), version = version + 1)
    }

    fun acceptsJob(jobVersion: Int?) = automation.enabled && jobVersion == version

    fun status(jobVersion: Int?) = AutomationStatus(
        automation,
        when {
            !automation.enabled -> AutomationSchedule.DISABLED
            acceptsJob(jobVersion) -> AutomationSchedule.SCHEDULED
            else -> AutomationSchedule.NOT_SCHEDULED
        },
        lastResult,
    )
}

internal data class AutomationStore(
    val nextId: Int = 1,
    val records: List<AutomationRecord> = emptyList(),
) {
    fun add(action: AutomationAction, intervalMinutes: Int): AutomationStore {
        action.validate()
        automationIntervalMillis(intervalMinutes)
        check(records.size < MAX_AUTOMATIONS) { "Remove a workflow before adding another." }
        check(nextId <= MAX_AUTOMATION_ID) { "There are no more available workflow IDs." }
        val record = AutomationRecord(Automation(nextId, action, intervalMinutes, enabled = false))
        return AutomationStore(nextId + 1, records + record)
    }

    fun requireRecord(id: Int): AutomationRecord =
        checkNotNull(records.firstOrNull { it.automation.id == id }) { "The workflow no longer exists." }

    fun replace(record: AutomationRecord) = copy(records = records.map {
        if (it.automation.id == record.automation.id) record else it
    })

    fun remove(id: Int): AutomationStore {
        val record = requireRecord(id)
        return copy(records = records - record)
    }

    fun encode(): String = JSONObject()
        .put("nextId", nextId)
        .put("workflows", JSONArray().apply {
            for (record in records) {
                val automation = record.automation
                val action = when (val action = automation.action) {
                    is AutomationAction.LaunchApp -> JSONObject().put("launchApp", action.packageName)
                    is AutomationAction.ScreenTimeout -> JSONObject().put("screenTimeout", action.seconds)
                    is AutomationAction.Haptics -> JSONObject().put("haptics", action.enabled)
                }
                put(JSONObject()
                    .put("id", automation.id)
                    .put("action", action)
                    .put("minutes", automation.intervalMinutes)
                    .put("enabled", automation.enabled)
                    .put("version", record.version)
                    .put("last", record.lastResult?.let {
                        JSONObject().put("timestamp", it.timestampMillis).put("message", it.message)
                    } ?: JSONObject.NULL))
            }
        }).toString()

    companion object {
        fun decode(raw: String): AutomationStore {
            require(raw.length <= 16_384)
            val parser = JSONTokener(raw)
            val root = parser.nextValue() as? JSONObject ?: throw IllegalArgumentException()
            require(parser.nextClean() == '\u0000')
            root.requireKeys("nextId", "workflows")
            val nextId = root.get("nextId") as? Int ?: throw IllegalArgumentException()
            require(nextId in 1..(MAX_AUTOMATION_ID + 1))
            val entries = root.getJSONArray("workflows")
            require(entries.length() <= MAX_AUTOMATIONS)
            val ids = mutableSetOf<Int>()
            val records = List(entries.length()) { index ->
                val entry = entries.getJSONObject(index)
                entry.requireKeys("id", "action", "minutes", "enabled", "version", "last")
                val id = entry.get("id") as? Int ?: throw IllegalArgumentException()
                require(id in 1 until nextId && ids.add(id))
                val minutes = entry.get("minutes") as? Int ?: throw IllegalArgumentException()
                automationIntervalMillis(minutes)
                val enabled = entry.get("enabled") as? Boolean ?: throw IllegalArgumentException()
                val version = entry.get("version") as? Int ?: throw IllegalArgumentException()
                require(version >= 0 && enabled == (version % 2 == 1))
                val actionObject = entry.getJSONObject("action")
                val action = when (actionObject.keys().asSequence().singleOrNull()) {
                    "launchApp" -> AutomationAction.LaunchApp(actionObject.get("launchApp") as? String
                        ?: throw IllegalArgumentException())
                    "screenTimeout" -> AutomationAction.ScreenTimeout(actionObject.get("screenTimeout") as? Int
                        ?: throw IllegalArgumentException())
                    "haptics" -> AutomationAction.Haptics(actionObject.get("haptics") as? Boolean
                        ?: throw IllegalArgumentException())
                    else -> throw IllegalArgumentException()
                }
                action.validate()
                val lastResult = if (entry.isNull("last")) null else {
                    val last = entry.getJSONObject("last")
                    last.requireKeys("timestamp", "message")
                    val timestamp = when (val value = last.get("timestamp")) {
                        is Int -> value.toLong()
                        is Long -> value
                        else -> throw IllegalArgumentException()
                    }
                    val message = last.get("message") as? String ?: throw IllegalArgumentException()
                    require(timestamp >= 0 && message.length in 1..160)
                    AutomationResult(timestamp, message)
                }
                AutomationRecord(Automation(id, action, minutes, enabled), version, lastResult)
            }
            return AutomationStore(nextId, records)
        }
    }
}

private fun JSONObject.requireKeys(vararg names: String) {
    require(length() == names.size && names.all { has(it) })
}

internal data class LauncherTarget(val app: LauncherApp, val component: ComponentName) {
    fun intent(): Intent = Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

@Suppress("DEPRECATION")
internal fun Context.launcherTargets(packageName: String? = null): List<LauncherTarget> {
    val manager = packageManager
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
    return manager.queryIntentActivities(query, 0).mapNotNull { resolved ->
        val activity = resolved.activityInfo ?: return@mapNotNull null
        val target = activity.packageName
        val permission = activity.permission
        if (!validPackageName(target) || (packageName != null && target != packageName) ||
            !activity.exported || !activity.enabled || !activity.applicationInfo.enabled ||
            (permission != null && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
        ) return@mapNotNull null
        LauncherTarget(LauncherApp(target, resolved.loadLabel(manager).toString()), ComponentName(target, activity.name))
    }
}


internal class Automations(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("automations", Context.MODE_PRIVATE)
    private val scheduler = AutomationScheduler(app)

    fun list(): List<AutomationStatus> = synchronized(lock) {
        load().records.map { record ->
            record.status(if (record.automation.enabled) scheduler.pendingVersion(record.automation) else null)
        }
    }

    fun launcherApps(): List<LauncherApp> = try {
        app.launcherTargets().map { it.app }.distinctBy { it.packageName }.sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { item: LauncherApp -> item.label }
                .thenBy { it.packageName },
        )
    } catch (_: RuntimeException) {
        emptyList()
    }

    fun add(action: AutomationAction, intervalMinutes: Int = MIN_AUTOMATION_INTERVAL_MINUTES): AutomationStatus =
        synchronized(lock) {
            val updated = load().add(action, intervalMinutes)
            if (action is AutomationAction.LaunchApp) {
                val target = try {
                    launchTarget(action.packageName)
                } catch (_: RuntimeException) {
                    throw IllegalStateException("Installed launcher apps could not be checked.")
                }
                require(target != null) { "Choose an installed launcher app." }
            }
            save(updated)
            updated.records.last().status(null)
        }

    fun setEnabled(id: Int, enabled: Boolean): AutomationStatus = synchronized(lock) {
        val store = load()
        val record = store.requireRecord(id).withEnabled(enabled)
        try {
            save(store.replace(record))
        } finally {
            if (!enabled) scheduler.cancel(id)
        }
        if (!enabled) return@synchronized record.status(null)
        val pendingVersion = scheduler.pendingVersion(record.automation)
        if (record.acceptsJob(pendingVersion)) return@synchronized record.status(pendingVersion)
        scheduler.schedule(record)
        record.status(scheduler.pendingVersion(record.automation))
    }

    fun remove(id: Int) = synchronized(lock) {
        val updated = load().remove(id)
        try {
            save(updated)
        } finally {
            scheduler.cancel(id)
        }
    }

    /** Launches require a direct user action while the activity has focus. */
    fun runNow(activity: Activity, id: Int, onResult: (AutomationResult) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            app.mainExecutor.execute { runNow(activity, id, onResult) }
            return
        }
        val action = try {
            synchronized(lock) { load().requireRecord(id).automation.action }
        } catch (ex: IllegalStateException) {
            onResult(result(ex.message ?: "The workflow could not be read."))
            return
        }
        if (action !is AutomationAction.LaunchApp) {
            runOnWorker(id, onResult) { applyTweak(it.automation.action) }
            return
        }
        val result = executeAndRecord(id) {
            if (activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus()) {
                "Bring injector to the foreground to open the app."
            } else {
                val target = launchTarget(action.packageName)
                if (target == null) {
                    "The selected app is unavailable."
                } else {
                    activity.startActivity(target.intent())
                    "Launch requested."
                }
            }
        }
        onResult(result)
    }

    /** Provider has revalidated its management grant immediately around this operation. */
    internal fun executeFromControl(id: Int, restore: Boolean, activity: Activity?): AutomationResult =
        executeAndRecord(id) { record ->
            val action = record.automation.action
            if (restore) {
                val setting = action.setting()
                when {
                    setting == null -> "App launches have no setting to restore."
                    record.automation.enabled -> "Disable the workflow before restoring the setting."
                    else -> restoreTweak(setting.first, setting.second)
                }
            } else if (action is AutomationAction.LaunchApp) {
                if (activity == null || activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus())
                    "Bring injector to the foreground to open the app."
                else {
                    val target = launchTarget(action.packageName)
                    if (target == null) "The selected app is unavailable."
                    else { activity.startActivity(target.intent()); "Launch requested." }
                }
            } else applyTweak(action)
        }

    fun restore(id: Int, onResult: (AutomationResult) -> Unit) = runOnWorker(id, onResult) { record ->
        val setting = record.automation.action.setting()
        when {
            setting == null -> "App launches have no setting to restore."
            record.automation.enabled -> "Disable the workflow before restoring the setting."
            else -> restoreTweak(setting.first, setting.second)
        }
    }

    fun runScheduled(id: Int, version: Int, stopped: () -> Boolean) {
        if (stopped()) return
        executeAndRecord(id, shouldRun = { !stopped() && it.acceptsJob(version) }) { record ->
            when (val action = record.automation.action) {
                is AutomationAction.LaunchApp -> {
                    val target = launchTarget(action.packageName)
                    if (target == null) "The selected app is unavailable."
                    else scheduler.postLaunchNotification(id, target)
                }
                else -> applyTweak(action)
            }
        }
    }

    private fun runOnWorker(id: Int, onResult: (AutomationResult) -> Unit, work: (AutomationRecord) -> String) {
        DeviceTweaks.worker.execute {
            val result = executeAndRecord(id, work = work)
            app.mainExecutor.execute { onResult(result) }
        }
    }

    private fun executeAndRecord(
        id: Int,
        shouldRun: (AutomationRecord) -> Boolean = { true },
        work: (AutomationRecord) -> String,
    ): AutomationResult = synchronized(lock) {
        val store: AutomationStore
        val record: AutomationRecord
        try {
            store = load()
            record = store.requireRecord(id)
        } catch (ex: IllegalStateException) {
            return@synchronized result(ex.message ?: "The workflow could not be read.")
        }
        if (!shouldRun(record)) return@synchronized result("The scheduled run was skipped.")
        val finished = result(try {
            work(record)
        } catch (_: ActivityNotFoundException) {
            "The selected app is unavailable."
        } catch (_: SecurityException) {
            "Android denied permission to complete this workflow."
        } catch (_: RuntimeException) {
            "The workflow could not complete."
        })
        try {
            save(store.replace(record.copy(lastResult = finished)))
            finished
        } catch (_: IllegalStateException) {
            finished.copy(message = "${finished.message} The result could not be saved.")
        }
    }

    private fun applyTweak(action: AutomationAction): String {
        val (tweak, value) = checkNotNull(action.setting())
        if (!Settings.System.canWrite(app)) return "Allow injector to modify system settings."
        return DeviceTweaks.controller(app).apply(tweak, value).toMessage()
    }

    private fun restoreTweak(tweak: Tweak, value: String): String {
        val controller = DeviceTweaks.controller(app)
        val snapshot = controller.state(tweak)
        val change = snapshot.change ?: return "There is no saved setting to restore."
        if (change.applied != value) return "The saved change is for a different value."
        if (snapshot.active && !Settings.System.canWrite(app)) return "Allow injector to modify system settings."
        return controller.restore(tweak).toMessage()
    }

    private fun launchTarget(packageName: String): LauncherTarget? = app.launcherTargets(packageName).firstOrNull()

    private fun load(): AutomationStore = try {
        prefs.getString("workflows", null)?.let { AutomationStore.decode(it) } ?: AutomationStore()
    } catch (_: JSONException) {
        throw IllegalStateException("Saved workflows could not be read.")
    } catch (_: RuntimeException) {
        throw IllegalStateException("Saved workflows could not be read.")
    }

    private fun save(store: AutomationStore) {
        val committed = try {
            prefs.edit().putString("workflows", store.encode()).commit()
        } catch (_: RuntimeException) {
            false
        }
        check(committed) { "Workflow changes could not be saved." }
    }

    private companion object {
        // Serialize the consent check and job effect with disable and remove.
        val lock = Any()

        fun result(message: String) = AutomationResult(System.currentTimeMillis(), message)
    }
}

private fun AutomationAction.setting(): Pair<Tweak, String>? = when (this) {
    is AutomationAction.LaunchApp -> null
    is AutomationAction.ScreenTimeout -> Tweak.Timeout to (seconds * 1000).toString()
    is AutomationAction.Haptics -> Tweak.Haptics to if (enabled) "1" else "0"
}

private fun Outcome.toMessage() = when (this) {
    Outcome.Applied -> "Setting applied."
    Outcome.Restored -> "Original setting restored."
    Outcome.AlreadyMatches -> "Setting already matches."
    Outcome.Conflict -> "The saved change conflicts with the current or requested setting."
    Outcome.Failed -> "The setting change could not be verified."
}
