package app.smallthingz.injector

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.util.Log
import app.smallthingz.mcp.provider.McpProviderService
import app.smallthingz.mcp.provider.McpTool
import smallthingz.ui.components.NativeDisplayNightObserver
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.graphics.NoiseUiLifecycle
import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Native UI/session ownership in the application's main process. */
public object PluginHost {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var installation: Installation? = null

    /**
     * Install from Application.onCreate; repeated calls keep the original callbacks.
     * Off-main calls enqueue installation on main. Other processes remain inert.
     * Both callbacks run on main, and only after user unlock. Control owns the hosted
     * theme mirror, display observation, shared NoiseUiLifecycle and provider/consent UI.
     * Existing CE-reading job/session/recovery services must remain non-directBootAware
     * in the consuming manifest; installation's unlock gate does not guard those services.
     */
    public fun install(application: Application, themeMode: (Context) -> NativeThemeMode,
        canEnter: (Activity) -> Boolean) {
        install(application, hosted = true, themeMode, canEnter)
    }

    /**
     * Explicit destination only: no initialization or task flags.
     * The consuming manifest MUST declare PluginEntryActivity android:exported="false";
     * an Intent cannot enforce nonexported semantics.
     */
    public fun entryIntent(context: Context): Intent = Intent(context, PluginEntryActivity::class.java)

    internal fun installStandalone(application: Application) {
        install(application, hosted = false, { NativeThemeMode.SYSTEM }, { true })
    }

    private fun install(application: Application, hosted: Boolean,
        themeMode: (Context) -> NativeThemeMode, canEnter: (Activity) -> Boolean) {
        if (Application.getProcessName() != application.packageName) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { install(application, hosted, themeMode, canEnter) }
            return
        }
        if (installation != null) return
        val owner = Installation(application, hosted, themeMode, canEnter)
        installation = owner
        application.registerActivityLifecycleCallbacks(owner)
        owner.prepareUnlocked()
    }

    private fun owner(context: Context): Installation? = installation?.takeIf {
        context.applicationContext === it.application &&
            Application.getProcessName() == it.application.packageName
    }

    internal fun isHosted(context: Context): Boolean = owner(context)?.hosted == true

    internal fun isUserUnlocked(context: Context): Boolean = try {
        context.getSystemService(UserManager::class.java)?.isUserUnlocked == true
    } catch (_: RuntimeException) { false }

    /** Pure admission guard: never initializes owners, opens storage or launches consent. */
    internal fun canEnter(activity: Activity): Boolean = onMain(false) {
        val owner = owner(activity) ?: return@onMain false
        if (!isUserUnlocked(activity)) return@onMain false
        val allowed = !owner.hosted || try {
            owner.entryPolicy(activity)
        } catch (error: RuntimeException) {
            Log.w("PluginHost", "Host entry policy unavailable", error)
            false
        }
        allowed && isUserUnlocked(activity)
    }

    internal fun themeMode(context: Context): NativeThemeMode = onMain(NativeThemeMode.SYSTEM) {
        val owner = owner(context) ?: return@onMain NativeThemeMode.SYSTEM
        if (!isUserUnlocked(context)) return@onMain NativeThemeMode.SYSTEM
        if (owner.hosted) owner.readHostedTheme(context)
        else if (owner.prepareUnlocked()) owner.themeController?.mode ?: NativeThemeMode.SYSTEM
        else NativeThemeMode.SYSTEM
    }

    internal fun themeController(context: Context): InjectorThemeController? = onMain(null) {
        val owner = owner(context) ?: return@onMain null
        if (owner.hosted || !owner.prepareUnlocked()) null else owner.themeController
    }

    internal fun displayNightObserver(context: Context): NativeDisplayNightObserver? = onMain(null) {
        val owner = owner(context) ?: return@onMain null
        if (owner.hosted || !owner.prepareUnlocked()) null else owner.displayNightObserver
    }

    // Provider workers resolve the window before taking the management lock.
    internal fun visibleSessionActivity(context: Context): Activity? = onMain(null) {
        owner(context)?.selectVisibleSessionActivity()
    }

    internal fun standaloneControlTools(context: Context): List<McpTool> {
        val tools = onMain<List<McpTool>?>(null) {
            val owner = owner(context) ?: return@onMain null
            if (owner.hosted || !owner.prepareUnlocked()) null else owner.controlTools
        }
        return checkNotNull(tools) { "Standalone control tools require an installed, unlocked standalone host." }
    }

    private fun <T> onMain(fallback: T, action: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return action()
        val result = CompletableFuture<T>()
        if (!main.post {
                if (!result.isCancelled) {
                    try { result.complete(action()) }
                    catch (error: Exception) { result.completeExceptionally(error) }
                }
            }) return fallback
        return try {
            result.get(2, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            result.cancel(false)
            fallback
        } catch (_: ExecutionException) {
            fallback
        } catch (_: InterruptedException) {
            result.cancel(false)
            Thread.currentThread().interrupt()
            fallback
        }
    }

    private class Installation(val application: Application, val hosted: Boolean,
        val readTheme: (Context) -> NativeThemeMode, val entryPolicy: (Activity) -> Boolean) :
        Application.ActivityLifecycleCallbacks {
        private val startedPluginActivities = mutableListOf<WeakReference<Activity>>()
        private val recoveryWatches = mutableMapOf<Activity, RecoveryWatch>()
        private var packageCatchUp = false
        private var initialized = false
        private var initializing = false
        private var unlockReceiver: BroadcastReceiver? = null
        private var lastHostedThemeMode = NativeThemeMode.SYSTEM
        private var hostedThemeFailureLogged = false
        var themeController: InjectorThemeController? = null
            private set
        var displayNightObserver: NativeDisplayNightObserver? = null
            private set
        var controlTools: List<McpTool>? = null
            private set

        fun readHostedTheme(context: Context): NativeThemeMode = try {
            readTheme(context).also {
                lastHostedThemeMode = it
                hostedThemeFailureLogged = false
            }
        } catch (error: RuntimeException) {
            if (!hostedThemeFailureLogged) {
                hostedThemeFailureLogged = true
                Log.w("PluginHost", "Host theme mode unavailable", error)
            }
            lastHostedThemeMode
        }

        /** No CE access while locked, including package observer registration. Main only. */
        fun prepareUnlocked(): Boolean {
            if (!isUserUnlocked(application)) {
                awaitUnlock()
                return false
            }
            unlockReceiver?.let { application.unregisterReceiver(it); unlockReceiver = null }
            if (initialized || initializing) return true
            initializing = true
            try {
                if (!hosted) {
                    val control = ControlOperations(application)
                    val tools = ControlToolCatalog.create(application, control::dispatch)
                    controlTools = tools
                    McpProviderService.initialize(application, ControlProvider::class.java, tools)
                    // Control owns the process-global summary when hosted. Without our token,
                    // loss diagnostics can remain unknown; do not overwrite Control's summary.
                    SessionLossDiagnostics.register(application)
                    NoiseUiLifecycle.install(application) { it is InjectorActivity }
                    try {
                        displayNightObserver = NativeDisplayNightObserver.create(application)
                    } catch (error: RuntimeException) {
                        Log.w("InjectorTheme", "Independent display night observation unavailable", error)
                    }
                    val themeWorker = idleUiExecutor { task ->
                        Thread(task, "injector-theme").apply { isDaemon = true }
                    }
                    val preferences = DeviceTweaks.prefs(application)
                    themeController = InjectorThemeController(
                        initialMode = InjectorThemePreferences.read(preferences),
                        persist = { previous, selected -> InjectorThemePreferences.persist(preferences, previous, selected) },
                        mirror = { applyInjectorLaunchTheme(application, it, displayNightObserver != null) },
                        execute = { themeWorker.execute(it) },
                        dispatch = { action -> main.post { action() } },
                        onMirrorFailure = { Log.w("InjectorTheme", "Unable to apply starting-window theme", it) },
                    ).also { it.reconcileLaunch() }
                }
                PluginPackageChanges.register(application)
                initialized = true
            } finally { initializing = false }
            return true
        }

        private fun awaitUnlock() {
            if (unlockReceiver != null) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != Intent.ACTION_USER_UNLOCKED || !isUserUnlocked(application)) return
                    if (prepareUnlocked()) recoveryWatches.values.toList().forEach { it.sample() }
                }
            }
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= 33) {
                application.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else application.registerReceiver(receiver, filter)
            unlockReceiver = receiver
            // Cover unlock between the first check and registration without starting recovery.
            if (isUserUnlocked(application)) prepareUnlocked()
        }

        private fun eligibleType(activity: Activity): Boolean =
            activity is MainActivity || activity is PluginDetailActivity

        private fun admitted(activity: Activity): Boolean =
            eligibleType(activity) && (activity as InjectorActivity).entryAdmitted &&
                !activity.isFinishing && !activity.isDestroyed &&
                canEnter(activity) && isUserUnlocked(application)

        private fun usable(activity: Activity, requireResumed: Boolean = false): Boolean =
            admitted(activity) && activity.isSessionWindowUsable(requireResumed)

        fun selectVisibleSessionActivity(): Activity? =
            startedPluginActivities.asReversed().asSequence().mapNotNull { it.get() }
                .firstOrNull { usable(it) }

        private fun forgetPluginActivity(activity: Activity) {
            startedPluginActivities.removeAll { reference -> reference.get().let { it == null || it === activity } }
        }

        override fun onActivityResumed(activity: Activity) {
            recoveryWatches.remove(activity)?.close()
            if (!admitted(activity) || !prepareUnlocked()) return
            if (!hosted) ControlAccess.refreshClients(application)
            val watch = RecoveryWatch(activity)
            recoveryWatches[activity] = watch
            watch.attach()
        }

        private inner class RecoveryWatch(activity: Activity) {
            private val foreground = WeakReference(activity)
            private val tree = activity.window.decorView.viewTreeObserver
            private var closed = false
            private val watch = RecoveryFocus({ foreground.get()?.let { usable(it, requireResumed = true) } == true }, ::dispatch)

            fun attach() {
                tree.addOnWindowFocusChangeListener(watch)
                tree.addOnPreDrawListener(watch)
                sample()
            }

            fun sample() = watch.sample()

            private fun dispatch() {
                // finished() may dispatch a pending sample long after resume. Recheck the live
                // host policy on main, unlock, admission and geometry before EVERY enqueue.
                val activity = foreground.get()
                if (closed || activity == null || !prepareUnlocked() || !usable(activity, requireResumed = true)) {
                    main.post { watch.sample(); watch.finished() }
                    return
                }
                DeviceTweaks.worker.execute {
                    var catchUpStarted = false
                    try {
                        // No runtime/management lock is held while consulting the host on main.
                        val catchUp = onMain<Boolean?>(null) {
                            if (closed || foreground.get()?.let { usable(it, requireResumed = true) } != true) null
                            else !packageCatchUp
                        } ?: return@execute
                        if (!isUserUnlocked(application)) return@execute
                        // Service-only installation and unlock never initiate this catch-up.
                        if (catchUp) {
                            catchUpStarted = true
                            PluginPackageChanges.catchUp(application)
                        }
                        // Catch-up may outlast this window's admission. Consult the live host
                        // again before constructing the runtime or starting recovery.
                        if (!onMain(false) {
                                !closed && foreground.get()?.let { usable(it, requireResumed = true) } == true
                            } || !isUserUnlocked(application)) return@execute
                        PluginRuntime(application).recoverDesired(foreground, PluginRecoveryCoordinator.exits(application))
                    } catch (error: Exception) {
                        Log.w("InjectorRecovery", "Unable to reconcile foreground sessions", error)
                    } finally {
                        // This serial worker posts completion before the next queued gate.
                        main.post {
                            if (catchUpStarted) packageCatchUp = true
                            watch.finished()
                        }
                    }
                }
            }

            fun close() {
                closed = true
                watch.pause()
                val observer = if (tree.isAlive) tree else foreground.get()?.window?.decorView?.viewTreeObserver
                if (observer?.isAlive == true) {
                    observer.removeOnWindowFocusChangeListener(watch)
                    observer.removeOnPreDrawListener(watch)
                }
            }
        }

        override fun onActivityPaused(activity: Activity) { recoveryWatches.remove(activity)?.close() }
        override fun onActivityCreated(activity: Activity, state: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {
            if (!eligibleType(activity)) return
            forgetPluginActivity(activity)
            startedPluginActivities += WeakReference(activity)
        }
        override fun onActivityStopped(activity: Activity) { forgetPluginActivity(activity) }
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {
            forgetPluginActivity(activity)
            recoveryWatches.remove(activity)?.close()
        }
    }
}
