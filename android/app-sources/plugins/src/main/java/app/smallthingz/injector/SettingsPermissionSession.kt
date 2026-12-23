package app.smallthingz.injector

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import app.smallthingz.injector.PermissionPromptSequence.Prompt
import app.smallthingz.injector.PermissionPromptSequence.State
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class SettingsPermissionRowState(
    val capability: Capability, val state: CapabilityState, val busy: Boolean, val enabled: Boolean,
)

internal data class SettingsPermissionPresentation(
    val rows: List<SettingsPermissionRowState> = emptyList(),
    val recovery: Boolean = false,
    val notice: String? = null,
    val blocked: Boolean = false,
)

/** One permission visit. Pause retains requests; close permanently retires this visit's callbacks. */
internal class SettingsPermissionSession(
    private val activity: ComponentActivity,
    private val root: View,
    private val resultHost: SettingsPermissionHost,
    private val onboarding: Boolean = false,
    private val page: () -> Int = { 0 },
    savedState: Bundle? = null,
    publish: (SettingsPermissionPresentation) -> Unit,
    private val settingsDiagnostic: SettingsThemeDiagnostic.Phases? = null,
    private val readOverview: () -> List<CapabilityOverview> = overviewReader(activity, onboarding),
    private val overviewExecutor: Executor = overviewWorker,
    private val readRootState: () -> CapabilityState = { CapabilityAccess.rootState(activity.applicationContext) },
) : AutoCloseable {
    val visitId: String = savedState?.getString("settings_permission_visit_id") ?: UUID.randomUUID().toString()
    private val prefs = DeviceTweaks.prefs(activity)
    private var closed = false
    private var initialized = false
    private var presentation: ((SettingsPermissionPresentation) -> Unit)? = publish
    private var lastPresentation = SettingsPermissionPresentation()
    private var lastDeliveredPresentation: SettingsPermissionPresentation? = null
    private var overviewFailed = false
    private var actionMessage: String? = null
    private var resumed = false
    private var paused = false
    var externalReview = false
        private set
    private var leftForReview = false
    private var rootObservation: java.io.Closeable? = null
    var applyingGrants = false
        private set
    private var setupGrantAttempted = false
    private var restoredPending = false
    private var automaticPromptsSuspended = false
    private lateinit var sequence: PermissionPromptSequence
    private lateinit var backends: PrivilegedBackends
    private lateinit var setupGrants: SetupGrants
    private val backendStates = mutableMapOf<PrivilegedBackends.Backend, PrivilegedBackends.Status>()
    private val backendFeedback = PermissionBackendFeedback()
    private var currentStates = if (onboarding) emptyMap() else unknownStates()
    private val main = Handler(Looper.getMainLooper())
    // Main-thread ownership. A visit has one read in flight and at most one coalesced successor.
    private var overviewGeneration = 0L
    private var overviewTask: FutureTask<Unit>? = null
    private val pump = Runnable { advancePrompts() }
    private val statusRefresh = CoalescedUiRefresh(
        post = { root.post(it) }, remove = { root.removeCallbacks(it) },
        refresh = { if (resumed && !closed && !activity.isFinishing && !activity.isDestroyed) sampleOverview() })

    val pending: Prompt? get() = sequence.pending
    val blocked: Boolean get() = sequence.pending != null || applyingGrants || externalReview
    val canDispatchControl: Boolean get() = !closed && resumed && activity.hasWindowFocus() &&
        ::backends.isInitialized && !blocked

    init {
        val attempted = prefs.getStringSet("setup_prompt_attempts", emptySet()).orEmpty()
            .mapNotNull { name -> Prompt.entries.firstOrNull { it.name == name } }.toSet()
        val pending = prefs.getString("setup_prompt_pending", null)
            ?.let { name -> Prompt.entries.firstOrNull { it.name == name } }
        sequence = PermissionPromptSequence(attempted, pending)
        restoredPending = pending != null
        automaticPromptsSuspended = savedState?.getBoolean("automatic_prompts_suspended") ?: false
        setupGrantAttempted = savedState?.getBoolean("grant_attempted")
            ?: prefs.getBoolean("setup_grants_attempted", false)
        resultHost.attach(this)
        if (!onboarding) lastPresentation = permissionPresentation()
    }

    /** Call after the host has built its presentation, preserving sticky-provider callback order. */
    fun initialize() {
        if (closed || initialized) return
        initialized = true
        backends = PrivilegedBackends(activity) { backend, status ->
            if (closed) return@PrivilegedBackends
            backendStates[backend] = status
            backendFeedback.onStatusChanged(backend, status)
            if (status.state != PrivilegedBackends.State.REQUESTING &&
                (!restoredPending || status.state == PrivilegedBackends.State.GRANTED)) {
                completePrompt(if (backend == PrivilegedBackends.Backend.SHIZUKU) Prompt.SHIZUKU else Prompt.DHIZUKU)
            }
            refreshObservedStatus()
        }
        setupGrants = SetupGrants(activity)
        if (sequence.pending == Prompt.ROOT) CapabilityAccess.observePendingRoot(activity) {
            if (!closed && !activity.isDestroyed) { completePrompt(Prompt.ROOT); refreshObservedStatus() }
        }
    }

    fun setPresentation(publish: ((SettingsPermissionPresentation) -> Unit)?) {
        if (closed) return
        presentation = publish
        // Explicit binding may replay cached local reconciliation even while paused.
        lastDeliveredPresentation = if (publish != null) lastPresentation else null
        publish?.invoke(lastPresentation)
    }

    fun clearActionMessage() { actionMessage = null }

    fun recover() {
        if (closed || presentation == null) return
        sequence.pending?.let { prompt ->
            automaticPromptsSuspended = true
            showNotice(null)
            completePrompt(prompt)
            refresh()
        }
    }

    fun onStart() {
        if (closed || rootObservation != null) return
        rootObservation = CapabilityAccess.observeRoot(activity) { refreshObservedStatus() }
        if (!onboarding) CapabilityAccess.refreshRoot(activity)
    }

    fun onStop() {
        rootObservation?.close()
        rootObservation = null
    }

    fun onResume(beforeRefresh: () -> Unit = {}) {
        if (closed) return
        resumed = true
        paused = false
        beforeRefresh()
        if (leftForReview) { externalReview = false; leftForReview = false }
        if (::backends.isInitialized) backends.refresh()
        refreshObservedStatus()
    }

    fun onPause() {
        resumed = false
        paused = true
        if (!onboarding) overviewGeneration++
        statusRefresh.cancel()
        if (externalReview) leftForReview = true
        root.removeCallbacks(pump)
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!closed && hasFocus) schedulePrompts()
    }

    fun saveState(outState: Bundle) {
        outState.putString("settings_permission_visit_id", visitId)
        outState.putBoolean("grant_attempted", setupGrantAttempted)
        outState.putBoolean("automatic_prompts_suspended", automaticPromptsSuspended)
    }

    internal fun onBatteryResult() {
        if (closed) return
        completePrompt(Prompt.BATTERY)
        refresh()
    }

    internal fun onNotificationResult() {
        if (closed) return
        completePrompt(Prompt.NOTIFICATIONS)
        refresh()
    }

    fun refreshObservedStatus() {
        if (closed) return
        if (!onboarding && BuildConfig.DEBUG) settingsDiagnostic?.requestRefresh()
        refresh(allowInitialPublication = false)
    }

    /** Explicit pre-reveal refresh may bind before the first resume; passive observations may not. */
    fun refresh() = refresh(allowInitialPublication = true)

    private fun refresh(allowInitialPublication: Boolean) {
        if (closed) return
        if (!onboarding) {
            // Invalidate immediately, before the coalesced callback. A completion already queued
            // on main must not paint an older observation as current while a new read is pending.
            overviewGeneration++
            // Provider observations are already owned/current; only resampled grants are unknown.
            currentStates = mergeBackendStates(unknownStates())
            measureRefresh { publishCurrentStates(allowInitialPublication) }
            if (!closed) statusRefresh.request()
            return
        }
        // Setup keeps its synchronous read -> publication -> prompt-pump ordering.
        statusRefresh.cancel()
        measureRefresh { publishOverview(readOverview()) }
    }

    private fun sampleOverview() {
        if (overviewTask != null) return
        val generation = overviewGeneration
        val owner = WeakReference(this)
        val reader = readOverview
        val handler = main
        // The worker retains only the application reader and a weak visit reference. Binder
        // cancellation is not reliable, so a closed Activity must not wait for or be held by it.
        val task = FutureTask({
            val overview = try {
                reader()
            } catch (_: RuntimeException) {
                // Distinguish a whole-read failure from a successful indeterminate observation.
                null
            }
            handler.post { owner.get()?.completeOverview(generation, overview) }
        }, Unit)
        overviewTask = task
        try {
            overviewExecutor.execute(task)
        } catch (_: RejectedExecutionException) {
            task.cancel(false)
            completeOverview(generation, null)
        }
    }

    private fun completeOverview(generation: Long, overview: List<CapabilityOverview>?) {
        overviewTask = null
        if (closed || !resumed || activity.isFinishing || activity.isDestroyed) return
        if (generation != overviewGeneration) {
            statusRefresh.request()
            return
        }
        // Only an accepted outcome may set/clear the failure notice.
        overviewFailed = overview == null
        // Provider callbacks, prompt gates and presentation tokens remain main-owned.
        measureRefresh { publishOverview(overview) }
    }

    private fun publishOverview(overview: List<CapabilityOverview>?) {
        currentStates = mergeBackendStates(overview?.associate { it.capability to it.state } ?: unknownStates())
            .toMutableMap().apply {
                // Root.state() is a cheap cached read with the existing TTL, not a probe/request.
                // A binder stall after the worker's ROOT entry must not extend a grant's lifetime.
                if (!onboarding) put(Capability.ROOT, readRootState())
            }
        publishCurrentStates()
    }

    private fun mergeBackendStates(states: Map<Capability, CapabilityState>) = states.toMutableMap().apply {
        backendStates.forEach { (backend, status) ->
            put(if (backend == PrivilegedBackends.Backend.SHIZUKU) Capability.SHIZUKU else Capability.DHIZUKU, when (status.state) {
                PrivilegedBackends.State.GRANTED -> CapabilityState.GRANTED
                PrivilegedBackends.State.NEEDS_PERMISSION -> CapabilityState.NEEDS_CONSENT
                PrivilegedBackends.State.DENIED -> CapabilityState.DENIED
                PrivilegedBackends.State.UNAVAILABLE -> CapabilityState.UNAVAILABLE
                else -> CapabilityState.UNKNOWN
            })
        }
    }

    private fun permissionPresentation() = SettingsPermissionPresentation(
        rows = (services + androidPermissions).map { capability ->
            SettingsPermissionRowState(capability, currentStates.getValue(capability),
                sequence.pending != null && sequence.pending == capability.prompt, !blocked)
        },
        recovery = restoredPending && sequence.pending != null,
        notice = resolvedNotice(),
        blocked = blocked,
    )

    private fun publishCurrentStates(allowInitialPublication: Boolean = false) {
        lastPresentation = permissionPresentation()
        deliverPresentation(allowInitialPublication)
        schedulePrompts()
    }

    private fun deliverPresentation(allowInitialPublication: Boolean = false) {
        // Passive observations must not allocate standalone recovery UI during creation or
        // touch its retained sink after pause. Reconciliation still updates the cached state.
        if (!onboarding && (paused || (!resumed && !allowInitialPublication))) return
        val publish = presentation ?: return
        val next = lastPresentation
        if (onboarding || next != lastDeliveredPresentation) {
            lastDeliveredPresentation = next
            publish(next)
        }
    }

    private inline fun measureRefresh(action: () -> Unit) {
        // This diagnostic measures main-thread refresh work, not background binder latency.
        val diagnostic = if (BuildConfig.DEBUG) settingsDiagnostic else null
        val diagnosticRefreshStartNs = diagnostic?.beginRefresh() ?: 0L
        try {
            action()
        } finally {
            if (BuildConfig.DEBUG && diagnosticRefreshStartNs != 0L)
                diagnostic?.endRefresh(diagnosticRefreshStartNs)
        }
    }

    private fun schedulePrompts() {
        root.removeCallbacks(pump)
        if (!closed && onboarding && resumed && activity.hasWindowFocus() && !activity.isFinishing) root.post(pump)
    }

    private fun advancePrompts() {
        if (closed || !onboarding || automaticPromptsSuspended || !resumed || !activity.hasWindowFocus() || activity.isFinishing || externalReview || applyingGrants || sequence.pending != null) return
        // Wait for both providers' first observation before deciding which fallback is useful.
        if (backendStates.size < 2) return
        if (startSetupGrants()) return
        val privileged = currentStates[Capability.SHIZUKU] == CapabilityState.GRANTED || currentStates[Capability.ROOT] == CapabilityState.GRANTED
        val allowed = if (page() == 0) {
            if (privileged) emptySet() else setOf(Prompt.SHIZUKU, Prompt.ROOT, Prompt.DHIZUKU)
        } else setOf(Prompt.NOTIFICATIONS, Prompt.BATTERY)
        val status = currentStates.mapNotNull { (capability, state) -> capability.prompt?.let { prompt ->
            prompt to when (state) {
                CapabilityState.GRANTED -> State.GRANTED
                CapabilityState.UNAVAILABLE -> State.UNAVAILABLE
                CapabilityState.DENIED -> State.DENIED
                CapabilityState.NEEDS_CONSENT -> State.MISSING
                CapabilityState.UNKNOWN -> State.UNKNOWN
            }
        } }.toMap()
        sequence.claimNext(status, allowed, true)?.let { prompt ->
            if (saveAttempt(prompt)) dispatch(prompt, automatic = true)
        }
    }

    private fun saveAttempt(prompt: Prompt): Boolean {
        if (prefs.edit().putStringSet("setup_prompt_attempts", sequence.attempted.map { it.name }.toSet())
                .putString("setup_prompt_pending", prompt.name).commit()) return true
        restoredPending = true
        automaticPromptsSuspended = true
        showNotice("Setup could not be saved. Retry from Settings.")
        refresh()
        return false
    }

    private fun completePrompt(prompt: Prompt) {
        if (sequence.pending != prompt) return
        if (!prefs.edit().remove("setup_prompt_pending").commit()) {
            restoredPending = true
            automaticPromptsSuspended = true
            showNotice("Setup could not be saved. Check the request before continuing.")
            return
        }
        sequence.complete(prompt)
        restoredPending = false
    }

    fun requestManually(capability: Capability) = requestManually(capability, null) {}

    fun requestManually(capability: Capability, beforeDispatch: (() -> Unit)?, onFinished: (Exception?) -> Unit) {
        var deferred = false
        var claimed: Prompt? = null
        try {
            if (closed || presentation == null || sequence.pending != null || applyingGrants || externalReview) return
            beforeDispatch?.invoke()
            val prompt = capability.prompt
            val backend = capability.backend
            if (backend != null) backendFeedback.clear(backend)
            showNotice(null)
            if (backend != null && backendStates[backend]?.canRequest != true) {
                val packageName = if (backend == PrivilegedBackends.Backend.SHIZUKU) "moe.shizuku.privileged.api" else "com.rosan.dhizuku"
                val launch = activity.packageManager.getLaunchIntentForPackage(packageName)
                if (launch == null) showNotice("No app available to open ${capability.shortTitle}.")
                else openExternal { activity.startActivity(launch); true }
            } else if (prompt != null) {
                if (sequence.claimManual(prompt, resumed && activity.hasWindowFocus()) && saveAttempt(prompt)) {
                    claimed = prompt
                    deferred = dispatch(prompt, beforeDispatch = beforeDispatch, onFinished = onFinished)
                }
            } else openExternal { CapabilityAccess.openSettings(activity, capability) }
        } catch (failure: Exception) {
            deferred = true // Report the error before retiring ownership, exactly once.
            try { if (beforeDispatch != null) claimed?.let(::completePrompt) }
            finally { onFinished(failure) }
            throw failure
        } finally {
            if (!deferred) onFinished(null)
        }
    }

    @SuppressLint("BatteryLife")
    private fun dispatch(prompt: Prompt, automatic: Boolean = false,
        beforeDispatch: (() -> Unit)? = null, onFinished: (Exception?) -> Unit = {}): Boolean {
        refresh()
        if (prompt != Prompt.ROOT) beforeDispatch?.invoke()
        when (prompt) {
            Prompt.SHIZUKU -> backends.requestPermission(PrivilegedBackends.Backend.SHIZUKU)
            Prompt.DHIZUKU -> backends.requestPermission(PrivilegedBackends.Backend.DHIZUKU)
            Prompt.ROOT -> {
                val request = if (automatic) RootAccess.Request.SETUP else RootAccess.Request.EXPLICIT
                CapabilityAccess.refreshRoot(activity, request, beforeDispatch, onFinished) {
                    if (!closed && !activity.isDestroyed) {
                        completePrompt(Prompt.ROOT)
                        refresh()
                    }
                }
                return true
            }
            Prompt.NOTIFICATIONS -> if (!resultHost.requestNotificationConsent(this)) {
                completePrompt(prompt)
                if (!automatic) openExternal { CapabilityAccess.openSettings(activity, Capability.POST_NOTIFICATIONS) }
                refresh()
            }
            Prompt.BATTERY -> try {
                resultHost.launchBattery(this, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${activity.packageName}")))
            } catch (_: RuntimeException) {
                completePrompt(prompt)
                showNotice("Background access needs Android Settings.")
                refresh()
            }
        }
        return false
    }

    private fun startSetupGrants(): Boolean {
        if (setupGrantAttempted || !::setupGrants.isInitialized) return false
        val backend = when {
            currentStates[Capability.SHIZUKU] == CapabilityState.GRANTED -> SetupGrants.Backend.SHIZUKU
            currentStates[Capability.ROOT] == CapabilityState.GRANTED -> SetupGrants.Backend.ROOT
            else -> return false
        }
        setupGrantAttempted = true
        if (!prefs.edit().putBoolean("setup_grants_attempted", true).commit()) {
            showNotice("Setup could not be saved. Use the permission rows below.")
            return false
        }
        applyingGrants = true
        showNotice("Applying access…")
        refresh()
        setupGrants.run(backend) { result ->
            if (!closed && !activity.isDestroyed) {
                applyingGrants = false
                refresh()
                showNotice(setupNotice(result.message))
            }
        }
        return true
    }

    private fun openExternal(action: () -> Boolean) {
        externalReview = true
        val opened = try { action() } catch (_: RuntimeException) { false }
        if (!opened) {
            externalReview = false
            showNotice("Open this permission in Android Settings.")
        }
        refresh()
    }

    private fun showNotice(text: String?) {
        actionMessage = text
        publishNotice()
    }

    private fun resolvedNotice() = actionMessage
        ?: backendFeedback.message.takeUnless { onboarding && page() != 0 }
        ?: OVERVIEW_FAILURE_NOTICE.takeIf { !onboarding && overviewFailed && !blocked }

    private fun publishNotice() {
        lastPresentation = lastPresentation.copy(notice = resolvedNotice())
        deliverPresentation()
    }

    override fun close() {
        if (closed) return
        closed = true
        overviewFailed = false
        lastDeliveredPresentation = null
        overviewGeneration++
        // Retire queued work without interrupting an Android binder call already in progress.
        overviewTask?.let {
            it.cancel(false)
            (overviewExecutor as? ThreadPoolExecutor)?.remove(it)
        }
        overviewTask = null
        presentation = null
        statusRefresh.cancel()
        root.removeCallbacks(pump)
        onStop()
        resultHost.detach(this)
        if (::setupGrants.isInitialized) setupGrants.close()
        if (::backends.isInitialized) backends.close()
    }

    companion object {
        private const val OVERVIEW_FAILURE_NOTICE = "Could not check access. Reopen Settings to check again."
        // Shared and serial: repeated visits cannot create unbounded binder-reader threads.
        private val overviewWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            LinkedBlockingQueue<Runnable>())
        private fun unknownStates() = Capability.entries.associateWith { CapabilityState.UNKNOWN }
        private fun overviewReader(context: Context, onboarding: Boolean): () -> List<CapabilityOverview> {
            val owner = if (onboarding) context else context.applicationContext
            return { CapabilityAccess.overview(owner) }
        }
        val services = listOf(Capability.SHIZUKU, Capability.ROOT, Capability.DHIZUKU)
        val androidPermissions = listOf(Capability.POST_NOTIFICATIONS, Capability.BATTERY_OPTIMIZATION,
            Capability.WRITE_SETTINGS, Capability.OVERLAY, Capability.USAGE_STATS, Capability.DEVICE_ADMIN)
    }
}

/** Keep one provider reason in the notice while the rows show the current grant state. */
internal class PermissionBackendFeedback {
    private val messages = linkedMapOf<PrivilegedBackends.Backend, String>()
    val message: String? get() = messages.values.lastOrNull()

    fun onStatusChanged(backend: PrivilegedBackends.Backend, status: PrivilegedBackends.Status) {
        val reason = when (status.state) {
            PrivilegedBackends.State.ERROR -> status.detail
            PrivilegedBackends.State.DENIED -> status.detail.takeUnless { it == "Shizuku did not grant access." }
            else -> null
        }
        if (messages[backend] == reason) return
        clear(backend)
        if (!reason.isNullOrBlank()) messages[backend] = reason
    }

    fun clear(backend: PrivilegedBackends.Backend) {
        messages.remove(backend)
    }
}

/** These two setup summaries restate the permission rows; transport/verification reasons do not. */
internal fun setupNotice(message: String?): String? = message?.takeUnless {
    it == "Permissions enabled." || it == "Some permissions need manual approval."
}

private val Capability.prompt: Prompt? get() = when (this) {
    Capability.ROOT -> Prompt.ROOT
    Capability.SHIZUKU -> Prompt.SHIZUKU
    Capability.DHIZUKU -> Prompt.DHIZUKU
    Capability.POST_NOTIFICATIONS -> Prompt.NOTIFICATIONS
    Capability.BATTERY_OPTIMIZATION -> Prompt.BATTERY
    else -> null
}
private val Capability.backend: PrivilegedBackends.Backend? get() = when (this) {
    Capability.SHIZUKU -> PrivilegedBackends.Backend.SHIZUKU
    Capability.DHIZUKU -> PrivilegedBackends.Backend.DHIZUKU
    else -> null
}
