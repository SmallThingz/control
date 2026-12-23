package app.smallthingz.injector

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.WorkerThread
import java.io.Closeable
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal enum class Capability(val title: String, val description: String) {
    WRITE_SETTINGS("Modify system settings", "Change screen timeout and touch haptics."),
    USAGE_STATS("Usage access", "Allow injector to query app usage for local automation."),
    DEVICE_ADMIN("Legacy device admin", "Allow injector to lock the screen. Device ownership stays with its current owner."),
    ROOT("Root", "Check root access using the installed superuser manager. The result shows the last check."),
    SHIZUKU("Shizuku", "Authorize injector through the running Shizuku service."),
    DHIZUKU("Dhizuku", "Authorize delegated access through the Dhizuku device owner."),
    OVERLAY("Display over other apps", "Allow Caffeine to keep the screen awake across apps and display floating automation controls."),
    BATTERY_OPTIMIZATION("Battery optimization exemption", "Review whether Android can defer injector's background work."),
    POST_NOTIFICATIONS("Notifications", "Show notifications for scheduled automations that need your attention.")
}

internal enum class CapabilityState { GRANTED, NEEDS_CONSENT, UNAVAILABLE, DENIED, UNKNOWN }

internal data class CapabilityOverview(val capability: Capability, val state: CapabilityState) {
    val title get() = capability.title
    val description get() = capability.description
}

internal object CapabilityAccess {
    const val NOTIFICATION_REQUEST = 1941
    private const val NOTIFICATION_REQUESTED = "notification_consent_requested"
    private const val ROOT_OPT_IN = "root_manager_opt_in"
    private val rootWorker = Executors.newSingleThreadExecutor()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val observers = CopyOnWriteArraySet<(CapabilityState) -> Unit>()
    private var rootAccess: RootAccess? = null

    @Synchronized private fun root(context: Context): RootAccess = rootAccess ?: run {
        val app = context.applicationContext
        RootAccess(rootWorker, { DeviceTweaks.prefs(app).getBoolean(ROOT_OPT_IN, false) },
            { DeviceTweaks.prefs(app).edit().putBoolean(ROOT_OPT_IN, true).apply() },
            ::suExecutable, ::checkRootIdentity, SystemClock::elapsedRealtime) {
            main.post { observers.forEach { it(root(app).state()) } }
        }.also { rootAccess = it }
    }

    /** Cached observation only; preserves RootAccess TTL without scheduling a check or request. */
    fun rootState(context: Context): CapabilityState = root(context).state()

    fun observeRoot(context: Context, onChange: (CapabilityState) -> Unit): Closeable {
        observers.add(onChange)
        onChange(root(context).state())
        return Closeable { observers.remove(onChange) }
    }

    fun refreshRoot(context: Context, request: RootAccess.Request = RootAccess.Request.SETTINGS,
                    beforeDispatch: (() -> Unit)? = null,
                    onFinished: (Exception?) -> Unit = {},
                    onResult: (CapabilityState) -> Unit = {}) {
        val access = root(context)
        access.refresh(request, beforeDispatch).whenComplete { state, failure ->
            try {
                // Also retire a rejected request's UI pending state; never treat rejection as a grant.
                main.post { onResult(state ?: access.state()) }
            } finally {
                // Job ownership is independent of the Activity and delivery of its UI callback.
                onFinished(failure as? Exception)
            }
        }
    }

    fun observePendingRoot(context: Context, onResult: (CapabilityState) -> Unit) {
        root(context).pendingResult()?.thenAccept { state -> main.post { onResult(state) } }
    }

    @WorkerThread fun pluginRootReady(context: Context): Boolean = rootReady(context, RootAccess.Request.PLUGIN)

    @WorkerThread fun existingRootReady(context: Context): Boolean =
        DeviceTweaks.prefs(context).getBoolean(ROOT_OPT_IN, false) && rootReady(context, RootAccess.Request.SETTINGS)

    private fun rootReady(context: Context, request: RootAccess.Request): Boolean = try {
        root(context).refresh(request).get() == CapabilityState.GRANTED
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    /** Safe to render as-is. Reads grants only; manager adapters supply their own live states. */
    fun overview(
        context: Context,
        shizuku: CapabilityState = CapabilityState.UNAVAILABLE,
        dhizuku: CapabilityState = CapabilityState.UNAVAILABLE
    ): List<CapabilityOverview> = Capability.entries.map { capability ->
        val state = try {
            when (capability) {
                Capability.WRITE_SETTINGS -> grant(Settings.System.canWrite(context))
                Capability.USAGE_STATS -> usageState(context)
                Capability.DEVICE_ADMIN -> adminState(context)
                Capability.ROOT -> root(context).state()
                Capability.SHIZUKU -> shizuku
                Capability.DHIZUKU -> dhizuku
                Capability.OVERLAY -> grant(Settings.canDrawOverlays(context))
                Capability.POST_NOTIFICATIONS -> context.getSystemService(NotificationManager::class.java)?.let {
                    grant(it.areNotificationsEnabled())
                } ?: CapabilityState.UNAVAILABLE
                Capability.BATTERY_OPTIMIZATION -> context.getSystemService(PowerManager::class.java)?.let {
                    grant(it.isIgnoringBatteryOptimizations(context.packageName))
                } ?: CapabilityState.UNAVAILABLE
            }
        } catch (_: SecurityException) {
            CapabilityState.UNKNOWN
        }
        CapabilityOverview(capability, state)
    }

    /** Call on a user gesture. A successful launch still requires a fresh overview on resume. */
    fun openSettings(activity: Activity, capability: Capability): Boolean {
        val packageUri = Uri.fromParts("package", activity.packageName, null)
        val intents = when (capability) {
            Capability.WRITE_SETTINGS -> appThenList(Settings.ACTION_MANAGE_WRITE_SETTINGS, packageUri)
            Capability.OVERLAY -> appThenList(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri)
            Capability.USAGE_STATS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appThenList(Settings.ACTION_USAGE_ACCESS_SETTINGS, packageUri)
            } else listOf(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            Capability.BATTERY_OPTIMIZATION -> listOf(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            Capability.POST_NOTIFICATIONS -> {
                if (requestNotificationConsent(activity)) return true
                listOf(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
            }
            Capability.DEVICE_ADMIN -> when (adminState(activity)) {
                CapabilityState.GRANTED -> listOf(Intent(Settings.ACTION_SECURITY_SETTINGS))
                CapabilityState.NEEDS_CONSENT -> listOf(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                    .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent(activity))
                    .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, activity.getString(R.string.injector_admin_description)))
                else -> return false
            }
            Capability.ROOT, Capability.SHIZUKU, Capability.DHIZUKU -> return false
        }
        return intents.any { intent ->
            try {
                activity.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
    }

    private fun appThenList(action: String, packageUri: Uri) = listOf(Intent(action, packageUri), Intent(action))

    fun requestNotificationConsent(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return false
        val preferences = DeviceTweaks.prefs(activity)
        if (preferences.getBoolean(NOTIFICATION_REQUESTED, false) && !activity.shouldShowRequestPermissionRationale(permission)) return false
        activity.requestPermissions(arrayOf(permission), NOTIFICATION_REQUEST)
        preferences.edit().putBoolean(NOTIFICATION_REQUESTED, true).apply()
        return true
    }

    private fun checkRootIdentity(su: File, awaitExit: WaitForRootExit): CapabilityState {
        val process = ProcessBuilder(su.path, "-c", "test \"$(/system/bin/id -u)\" = 0")
            .redirectInput(File("/dev/null"))
            .redirectErrorStream(true)
            .redirectOutput(File("/dev/null"))
            .start()
        return try {
            when {
                !awaitExit { process.waitFor(it, TimeUnit.MILLISECONDS) } -> CapabilityState.UNKNOWN
                process.exitValue() == 0 -> CapabilityState.GRANTED
                else -> CapabilityState.DENIED
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    /** Call only after confirming an immediate screen lock in Injector. */
    fun lockScreen(context: Context): Boolean {
        val manager = context.getSystemService(DevicePolicyManager::class.java) ?: return false
        return try {
            if (!manager.isAdminActive(adminComponent(context))) return false
            manager.lockNow()
            true
        } catch (_: SecurityException) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun usageState(context: Context): CapabilityState {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return CapabilityState.UNAVAILABLE
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return grant(when (mode) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT -> context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
            else -> false
        })
    }

    private fun adminComponent(context: Context) = ComponentName(context, InjectorDeviceAdminReceiver::class.java)

    private fun adminState(context: Context): CapabilityState {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN)) return CapabilityState.UNAVAILABLE
        val manager = context.getSystemService(DevicePolicyManager::class.java) ?: return CapabilityState.UNAVAILABLE
        return grant(manager.isAdminActive(adminComponent(context)))
    }

    private fun grant(allowed: Boolean) = if (allowed) CapabilityState.GRANTED else CapabilityState.NEEDS_CONSENT

    private fun suExecutable(): File? = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
        .asSequence().map(::File).filter { it.isAbsolute }.map { File(it, "su") }.firstOrNull { it.isFile && it.canExecute() }
}
