package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap

/**
 * Process-owned grain retirement, including service request windows. Install from Application
 * creation to observe every Activity start. Late registration stays conservative until a genuine
 * UI_HIDDEN establishes a known epoch; a subset of observed Activities is not global visibility.
 * All callbacks run on main. Retirement drops references, never recycles published pixels.
 */
internal class AgentRequestUiResources(
    application: Application,
    private val retainsWindow: () -> Boolean,
    private val release: () -> Unit,
    private var activityStartsKnown: Boolean = false,
) : Application.ActivityLifecycleCallbacks, ComponentCallbacks2 {
    private val started = Collections.newSetFromMap(IdentityHashMap<Activity, Boolean>())
    private val awaitingStart = Collections.newSetFromMap(IdentityHashMap<Activity, Boolean>())
    private val main = Handler(Looper.getMainLooper())
    private var activitiesHidden = false
    private var pending: Runnable? = null
    private var generation = 0L

    init {
        application.registerActivityLifecycleCallbacks(this)
        application.registerComponentCallbacks(this)
    }

    override fun onTrimMemory(level: Int) {
        if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || hasObservedActivity()) return
        activityStartsKnown = true
        // Keep the quick-return grace; stronger background pressure may shorten it.
        if (pending != null && level < ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) return
        cancelRelease()
        activitiesHidden = true
        onWindowsChanged()
    }

    fun onWindowsChanged() {
        if (activitiesHidden && !hasObservedActivity() && !retainsWindow()) release()
    }

    private fun hasObservedActivity() = started.isNotEmpty() || awaitingStart.isNotEmpty()

    private fun visible(activity: Activity, starting: Boolean) {
        activitiesHidden = false
        cancelRelease()
        if (starting) {
            awaitingStart.remove(activity)
            started.add(activity)
        } else if (activity !in started) awaitingStart.add(activity)
    }

    private fun cancelRelease() {
        generation++
        pending?.let(main::removeCallbacks)
        pending = null
    }

    private fun releaseAfterGrace() {
        cancelRelease()
        activitiesHidden = false
        val epoch = generation
        val task = Runnable {
            if (generation != epoch || pending == null) return@Runnable
            pending = null
            if (!activityStartsKnown || hasObservedActivity()) return@Runnable
            activitiesHidden = true
            // Keep hidden admission if an overlay blocks retirement; confirmed removal retries it.
            onWindowsChanged()
        }
        pending = task
        if (!main.postDelayed(task, BACKGROUND_GRACE_MILLIS)) pending = null
    }

    override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = visible(activity, false)
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = visible(activity, false)
    override fun onActivityStarted(activity: Activity) = visible(activity, true)
    override fun onActivityResumed(activity: Activity) = visible(activity, false)
    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) {
        val observedStart = started.remove(activity)
        awaitingStart.remove(activity)
        if (observedStart && activityStartsKnown && !hasObservedActivity()) releaseAfterGrace()
    }

    override fun onActivityDestroyed(activity: Activity) = onActivityStopped(activity)
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onConfigurationChanged(newConfig: Configuration) = Unit
    @Suppress("DEPRECATION")
    override fun onLowMemory() = Unit

    companion object {
        private const val BACKGROUND_GRACE_MILLIS = 10_000L
        private val observers = WeakHashMap<Application, AgentRequestUiResources>()

        /** Host bootstrap only, before any Activity creation. Never upgrade an already-late owner. */
        fun installFromApplicationCreate(application: Application) = obtain(application, true)

        /** Lazy request-manager access cannot assert that earlier Activity starts were observed. */
        fun get(application: Application) = obtain(application, false)

        private fun obtain(application: Application, fromApplicationCreate: Boolean): AgentRequestUiResources {
            check(Looper.myLooper() === Looper.getMainLooper())
            return observers.getOrPut(application) {
                AgentRequestUiResources(application, { AgentRequests.retainsUiWindow() },
                    { smallthingz.ui.graphics.NoiseTexture.releaseUiResources() }, fromApplicationCreate)
            }
        }
    }
}
