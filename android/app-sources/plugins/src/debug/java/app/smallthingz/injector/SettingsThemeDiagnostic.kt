package app.smallthingz.injector

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference
import androidx.core.view.doOnPreDraw
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.components.NativeColorScheme
import smallthingz.ui.components.NativeThemeMode
import smallthingz.ui.graphics.NoiseDrawable

/** Temporary bounded evidence; implementation and log strings are absent from release sources. */
internal object SettingsThemeDiagnostic {
    private const val TAG = "InjectThemeDiag"
    private const val COMPARE_LIGHT_SOFTWARE = "injector.debug.compare_light_software"

    // One immutable scalar receipt, published across the serial mirror worker and UI reader.
    // No Context, Activity, Throwable or history is retained.
    private data class MirrorReceipt(
        val sequence: Long,
        val mode: String,
        val independent: Boolean,
        val independentDark: Boolean?,
        val argument: Int,
        val beginNs: Long,
        val appUiModeBefore: Int?,
        val endNs: Long? = null,
        val appUiModeAfter: Int? = null,
        val outcome: String = "started",
        val errorClass: String? = null,
    ) {
        fun json() = JSONObject().put("sequence", sequence).put("mode", mode)
            .put("sdk", Build.VERSION.SDK_INT).put("independent", independent)
            .put("independent_dark", independentDark ?: JSONObject.NULL).put("argument", argument)
            .put("begin_ns", beginNs).put("end_ns", endNs ?: JSONObject.NULL)
            .put("app_ui_before", appUiModeBefore ?: JSONObject.NULL)
            .put("app_ui_after", appUiModeAfter ?: JSONObject.NULL)
            .put("outcome", outcome).put("error_class", errorClass ?: JSONObject.NULL)
    }

    private val mirrorLock = Any()
    private var mirrorSequence = 0L
    @Volatile private var latestMirror: MirrorReceipt? = null

    private fun appUiMode(context: Context): Int? = try {
        context.applicationContext.resources.configuration.uiMode
    } catch (_: Exception) { null }

    private fun independentDark(context: Context): Boolean? = try {
        PluginHost.displayNightObserver(context)?.dark?.value
    } catch (_: Exception) { null }

    fun beginMirror(context: Context, mode: NativeThemeMode, independent: Boolean, argument: Int): Long {
        return try {
            if (PluginHost.isHosted(context)) return 0L
            val beginNs = System.nanoTime()
            val dark = independentDark(context)
            val uiMode = appUiMode(context)
            val receipt = synchronized(mirrorLock) {
                MirrorReceipt(++mirrorSequence, mode.name, independent, dark, argument, beginNs, uiMode)
                    .also { latestMirror = it }
            }
            emitMirror("mirror_begin", receipt)
            receipt.sequence
        } catch (_: Exception) { 0L }
    }

    fun endMirror(sequence: Long, context: Context, failure: RuntimeException?) {
        if (sequence == 0L) return
        try {
            if (PluginHost.isHosted(context)) return
            val endNs = System.nanoTime()
            val uiMode = appUiMode(context)
            val receipt = synchronized(mirrorLock) {
                val current = latestMirror
                if (current == null || current.sequence != sequence) null
                else current.copy(endNs = endNs, appUiModeAfter = uiMode,
                    outcome = if (failure == null) "returned" else "threw",
                    errorClass = failure?.javaClass?.name).also { latestMirror = it }
            } ?: return
            emitMirror("mirror_end", receipt)
        } catch (_: Exception) { /* Diagnostics cannot change the platform call's outcome. */ }
    }

    private fun emitMirror(stage: String, receipt: MirrorReceipt) {
        try {
            val line = JSONObject().put("schema", 1).put("stage", stage)
                .put("mirror", receipt.json()).toString()
            if (line.length <= 1200) Log.i(TAG, line)
        } catch (_: Exception) { /* Keep the original setter/exception behavior. */ }
    }

    /** Main-thread scalars only; stop collecting at the first pre-draw callback entry. */
    class Phases {
        private val build = LongArray(6)
        private var frozenAt = 0L
        private var requests = 0
        private var refreshes = 0
        private var refreshNs = 0L
        private var lastRefreshEnd = 0L
        private var capped = false

        fun markBuild(index: Int) {
            if (frozenAt == 0L && index in build.indices && build[index] == 0L)
                build[index] = System.nanoTime()
        }

        fun requestRefresh() {
            if (frozenAt != 0L) return
            if (requests < 64) requests++ else capped = true
        }

        fun beginRefresh(): Long {
            if (frozenAt != 0L) return 0L
            if (refreshes >= 64) { capped = true; return 0L }
            refreshes++
            return System.nanoTime()
        }

        fun endRefresh(startNs: Long) {
            if (startNs == 0L || frozenAt != 0L) return
            val endNs = System.nanoTime()
            refreshNs += (endNs - startNs).coerceAtLeast(0L)
            lastRefreshEnd = endNs
        }

        fun freeze(eventNs: Long) { if (frozenAt == 0L) frozenAt = eventNs }

        fun appendTo(report: JSONObject, stage: String) {
            if (stage == "created") {
                report.put("build_enter_ns", build[0])
                    .put("toolbar_content_end_ns", build[1])
                    .put("capability_groups_end_ns", build[2])
                    .put("recovery_notice_end_ns", build[3])
                    .put("settings_sections_end_ns", build[4])
                    .put("scroll_attach_end_ns", build[5])
            } else if (stage == "first_pre_draw") {
                report.put("refresh_requests", requests).put("refresh_executions", refreshes)
                    .put("refresh_total_ns", refreshNs).put("refresh_last_end_ns", lastRefreshEnd)
                    .put("refresh_counts_capped", capped).put("refresh_through_ns", frozenAt)
            }
        }
    }

    fun install(activity: PermissionsActivity, root: View, scheme: NativeColorScheme,
        buildStartNs: Long, buildEndNs: Long, phases: Phases?) {
        // Hosted themes have no standalone controller or diagnostic listeners.
        if (PluginHost.themeController(activity) == null) return
        emit("created", activity, root, scheme, buildStartNs, buildEndNs, phases)
        root.doOnPreDraw {
            if (!activity.isDestroyed) {
                emit("first_pre_draw", activity, root, scheme, buildStartNs, buildEndNs, phases)
                if (Build.VERSION.SDK_INT >= 29 &&
                    PluginHost.themeController(activity)?.mode == NativeThemeMode.LIGHT) {
                    observeLightWindow(activity, root, "settings")
                }
            }
        }
    }

    /** The caller owns route admission; close before outgoing motion or retiring the visit. */
    fun observeLightWindow(activity: InjectorActivity, surface: View, screen: String): AutoCloseable? {
        if (Build.VERSION.SDK_INT < 29) return null
        val owner = PluginHost.themeController(activity) ?: return null
        if (owner.mode != NativeThemeMode.LIGHT) return null
        val sample = try { WindowPixelSample(activity, surface, screen) } catch (_: Exception) { return null }
        return sample.also {
            try { sample.start() } catch (failure: Exception) { sample.fail(failure) }
        }
    }

    /** One 4x4 own-window copy per Light build, after a hardware frame submission, not presentation.
     * No invalidation, retry, image file or platform color-policy change. An explicit debug Intent
     * opt-in adds one separate root-region software redraw after a successful current Window copy.
     */
    @android.annotation.TargetApi(29)
    private class WindowPixelSample(activity: InjectorActivity, root: View, screen: String) :
        LifecycleEventObserver, View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener, AutoCloseable {
        private val activityRef = WeakReference(activity)
        private val rootRef = WeakReference(root)
        private val compareLightSoftware = activity.intent.getBooleanExtra(COMPARE_LIGHT_SOFTWARE, false)
        private val handler = Handler(Looper.getMainLooper())
        private val report = JSONObject().put("schema", 1).put("stage", "light_window_pixelcopy")
            .put("screen", screen).put("surface_identity", System.identityHashCode(root))
            .put("surface_class", root.javaClass.name)
            .put("activity_identity", System.identityHashCode(activity)).put("task", activity.taskId)
            .put("window_identity", System.identityHashCode(activity.window))
            .put("decor_identity", System.identityHashCode(activity.window.decorView))
            .put("started_uptime_ms", SystemClock.uptimeMillis())
            .put("observation", "own window buffer; not screenshot, presentation or force-invert state")
        private var observer: ViewTreeObserver? = null
        private var awaitingFrame = false
        private var copyRequested = false
        private var closed = false
        private var windowReported = false
        private val deadline = SystemClock.uptimeMillis() + 2000L
        private val timeout = Runnable { finish("observation_timeout") }
        private val request = Runnable {
            if (!closed && !copyRequested) {
                copyRequested = true
                try { copyWindow() } catch (failure: Exception) { fail(failure) }
            }
        }
        private val frameCommitted = Runnable {
            // Public callback can arrive after cancellation; serialize all state on the main thread.
            handler.post(request)
        }

        fun start() {
            val activity = activityRef.get() ?: return finish("owner_gone")
            val root = rootRef.get() ?: return finish("root_gone")
            activity.lifecycle.addObserver(this)
            root.addOnAttachStateChangeListener(this)
            handler.postAtTime(timeout, deadline)
            observer = root.viewTreeObserver
            observer?.addOnPreDrawListener(this)
            // Standalone install already runs inside pre-draw; retain its current-frame request.
            onPreDraw()
        }

        override fun onPreDraw(): Boolean {
            if (!closed && !awaitingFrame) {
                try { awaitMeasuredFrame() } catch (failure: Exception) { fail(failure) }
            }
            return true
        }

        private fun awaitMeasuredFrame() {
            val root = rootRef.get() ?: return finish("root_gone")
            if (!root.isAttachedToWindow || !root.isLaidOut || root.width <= 0 || root.height <= 0 ||
                !root.isShown || !root.hasWindowFocus()) return
            if (!root.isHardwareAccelerated) return finish("no_attached_hardware_root")
            // Register for the measured traversal, never for the earlier focus-only callback.
            awaitingFrame = true
            observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            root.viewTreeObserver.removeOnPreDrawListener(this)
            observer = root.viewTreeObserver
            observer?.registerFrameCommitCallback(frameCommitted)
        }

        private fun admitted(activity: InjectorActivity, root: View): Boolean {
            val owner = PluginHost.themeController(activity) ?: return false
            return SystemClock.uptimeMillis() < deadline && !activity.isDestroyed && !activity.isFinishing &&
                activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                root.isAttachedToWindow && root.isLaidOut && root.width > 0 && root.height > 0 &&
                root.isShown && root.hasWindowFocus() &&
                root.isHardwareAccelerated && owner.mode == NativeThemeMode.LIGHT &&
                owner.committedState.value == NativeThemeMode.LIGHT
        }

        private fun copyWindow() {
            val activity = activityRef.get() ?: return finish("owner_gone")
            val root = rootRef.get() ?: return finish("root_gone")
            if (!admitted(activity, root)) return finish("window_not_current_light")
            val decor = activity.window.decorView
            val location = IntArray(2).also(root::getLocationInWindow)
            val screen = IntArray(2).also(root::getLocationOnScreen)
            val decorLocation = IntArray(2).also(decor::getLocationInWindow)
            // Settings has a padded content gutter. Record exact coordinates; do not infer that
            // another view cannot cover this region. Parent compares the same screenshot region.
            val x = root.paddingLeft + (2f * root.resources.displayMetrics.density).toInt()
            val y = root.paddingTop + (root.height - root.paddingTop - root.paddingBottom) / 2
            val area = Rect(location[0] + x, location[1] + y, location[0] + x + 4, location[1] + y + 4)
            val decorBounds = Rect(decorLocation[0], decorLocation[1],
                decorLocation[0] + decor.width, decorLocation[1] + decor.height)
            if (x < 0 || y < 0 || x + 4 > root.width || y + 4 > root.height || !decorBounds.contains(area))
                return finish("sample_outside_window")
            val width = root.width
            val height = root.height
            val token = root.windowToken
            report.put("after_frame_request_uptime_ms", SystemClock.uptimeMillis())
                .put("request_monotonic_ns", System.nanoTime())
                .put("root_size", JSONArray(listOf(width, height)))
                .put("window_rect", JSONArray(listOf(area.left, area.top, area.right, area.bottom)))
                .put("screen_rect", JSONArray(listOf(screen[0] + x, screen[1] + y,
                    screen[0] + x + 4, screen[1] + y + 4)))
                .put("root", view(root)).put("ui_mode", activity.resources.configuration.uiMode)
            val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
            fun sameCurrentGeometry(): Boolean {
                val currentActivity = activityRef.get() ?: return false
                val currentRoot = rootRef.get() ?: return false
                val position = IntArray(2).also(currentRoot::getLocationInWindow)
                val screenPosition = IntArray(2).also(currentRoot::getLocationOnScreen)
                return !closed && admitted(currentActivity, currentRoot) && currentRoot.width == width &&
                    currentRoot.height == height && currentRoot.windowToken === token &&
                    position.contentEquals(location) && screenPosition.contentEquals(screen)
            }
            try {
                PixelCopy.request(activity.window, area, bitmap, { result ->
                    // PixelCopy has no cancellation API. Never recycle a destination still in use:
                    // a timeout closes observation, while this callback alone releases its 64 bytes.
                    try {
                        if (!closed) {
                            report.put("pixelcopy_result", result).put("callback_monotonic_ns", System.nanoTime())
                            val current = sameCurrentGeometry()
                            report.put("same_current_light_geometry", current)
                            if (result == PixelCopy.SUCCESS) {
                                val pixels = IntArray(16)
                                bitmap.getPixels(pixels, 0, 4, 0, 0, 4, 4)
                                report.put("bitmap_color_space", bitmap.colorSpace?.name ?: "unknown")
                                    .put("argb_row_major", JSONArray(pixels.map { hex(it) }))
                            }
                            if (compareLightSoftware && current && result == PixelCopy.SUCCESS) {
                                // Preserve the actual buffer receipt before an opt-in View.draw can
                                // reentrantly retire this route. Keep lifecycle guards live for the draw.
                                publishWindow("copied")
                                try {
                                    rootRef.get()?.let { compareSoftwareRegion(it, x, y, ::sameCurrentGeometry) }
                                } catch (_: Exception) { /* Extra evidence cannot replace the Window receipt. */ }
                            }
                            finish(if (!current) "context_changed" else if (result == PixelCopy.SUCCESS)
                                "copied" else "pixelcopy_error")
                        }
                    } catch (failure: Exception) { fail(failure) }
                    finally { bitmap.recycle() }
                }, handler)
            } catch (failure: Exception) {
                bitmap.recycle()
                throw failure
            }
        }

        /** Extra draw, never a passive/timing probe or a whole-window/compositor equivalent. */
        private fun compareSoftwareRegion(root: View, x: Int, y: Int, current: () -> Boolean) {
            if (closed || !current()) return
            val software = JSONObject().put("schema", 1).put("stage", "light_root_software_compare")
                .put("activity_identity", report.getInt("activity_identity"))
                .put("surface_identity", report.getInt("surface_identity"))
                .put("root_rect", JSONArray(listOf(x, y, x + 4, y + 4)))
                .put("window_request_monotonic_ns", report.getLong("request_monotonic_ns"))
                .put("window_callback_monotonic_ns", report.getLong("callback_monotonic_ns"))
                .put("limitations", "opt-in extra root redraw; non-atomic; excludes ancestor/root transforms, siblings and window composition; software backend differs; not timing evidence")
            var bitmap: Bitmap? = null
            try {
                software.put("draw_begin_monotonic_ns", System.nanoTime())
                bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.translate(-x.toFloat(), -y.toFloat())
                root.draw(canvas)
                software.put("draw_end_monotonic_ns", System.nanoTime())
                if (closed) return
                val same = current()
                software.put("same_current_light_geometry", same)
                    .put("status", if (same) "drawn" else "context_changed")
                if (same) {
                    val pixels = IntArray(16)
                    bitmap.getPixels(pixels, 0, 4, 0, 0, 4, 4)
                    software.put("canvas_hardware", canvas.isHardwareAccelerated)
                        .put("bitmap_color_space", bitmap.colorSpace?.name ?: "unknown")
                        .put("argb_row_major", JSONArray(pixels.map { hex(it) }))
                }
            } catch (failure: Exception) {
                if (closed) return
                val same = current()
                software.put("draw_end_monotonic_ns", System.nanoTime())
                    .put("same_current_light_geometry", same)
                    .put("status", if (same) "draw_failed" else "context_changed")
                    .put("error_class", failure.javaClass.simpleName)
            } finally { bitmap?.recycle() }
            // A reentrant draw may retire its owner. Never publish its result into a later visit.
            if (!closed) {
                try {
                    val line = software.toString()
                    if (line.length <= 1600) Log.i(TAG, line)
                    else Log.i(TAG, "{\"status\":\"software_compare_output_bound\"}")
                } catch (_: Exception) { /* Keep the original Window receipt regardless of logging failure. */ }
            }
        }

        fun fail(failure: Exception) {
            report.put("error_class", failure.javaClass.simpleName)
            finish("diagnostic_failed")
        }

        private fun finish(status: String) {
            if (closed) return
            closed = true
            handler.removeCallbacks(timeout)
            handler.removeCallbacks(request)
            try {
                observer?.takeIf { it.isAlive }?.unregisterFrameCommitCallback(frameCommitted)
                observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                rootRef.get()?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                rootRef.get()?.removeOnAttachStateChangeListener(this)
                activityRef.get()?.lifecycle?.removeObserver(this)
            } catch (_: Exception) { /* An already-disposed owner must not break Settings. */ }
            finally {
                observer = null
                rootRef.clear()
                activityRef.clear()
            }
            publishWindow(status)
        }

        private fun publishWindow(status: String) {
            if (windowReported) return
            windowReported = true
            try {
                val line = report.put("status", status).put("end_uptime_ms", SystemClock.uptimeMillis()).toString()
                if (line.length <= 3500) Log.i(TAG, line)
                else Log.i(TAG, "{\"status\":\"pixelcopy_diagnostic_output_bound\"}")
            } catch (_: Exception) { /* Diagnostics cannot change Settings behavior. */ }
        }

        override fun close() = finish("route_inactive")
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = finish("root_detached")
        override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) finish("owner_inactive")
        }
    }

    /** One observation per resume, on an animation callback after window focus; not presentation. */
    fun observeContextsAfterResume(activity: InjectorActivity, root: View, screen: String) {
        if (PluginHost.themeController(activity) == null) return
        val sample = ContextSample(activity, root, screen)
        try { sample.start() } catch (_: Exception) { sample.close() }
    }

    private class ContextSample(activity: InjectorActivity, root: View, private val screen: String) :
        LifecycleEventObserver, ViewTreeObserver.OnWindowFocusChangeListener,
        View.OnAttachStateChangeListener, Runnable {
        private val activityRef = WeakReference(activity)
        private val rootRef = WeakReference(root)
        private var focusObserver: WeakReference<ViewTreeObserver>? = null
        private var queued = false
        private var closed = false

        fun start() {
            val activity = activityRef.get() ?: return close()
            val root = rootRef.get() ?: return close()
            activity.lifecycle.addObserver(this)
            root.addOnAttachStateChangeListener(this)
            root.viewTreeObserver.let {
                focusObserver = WeakReference(it)
                it.addOnWindowFocusChangeListener(this)
            }
            scheduleIfFocused()
        }

        private fun scheduleIfFocused() {
            val root = rootRef.get() ?: return close()
            if (!closed && !queued && root.isAttachedToWindow && root.hasWindowFocus()) {
                queued = true
                root.postOnAnimation(this)
            }
        }

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (hasFocus) scheduleIfFocused()
        }
        override fun onViewAttachedToWindow(view: View) = scheduleIfFocused()
        override fun onViewDetachedFromWindow(view: View) = close()
        override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) close()
        }

        override fun run() {
            if (closed) return
            val activity = activityRef.get()
            val root = rootRef.get()
            close()
            if (activity == null || root == null || activity.isFinishing || activity.isDestroyed ||
                !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                !root.isAttachedToWindow || !root.hasWindowFocus()) return
            emitContexts(activity, root, screen)
        }

        fun close() {
            if (closed) return
            closed = true
            val root = rootRef.get()
            root?.removeCallbacks(this)
            root?.removeOnAttachStateChangeListener(this)
            focusObserver?.get()?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
            // An unattached observer may have merged into the attached View's current observer.
            root?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
            activityRef.get()?.lifecycle?.removeObserver(this)
            focusObserver = null
            rootRef.clear()
            activityRef.clear()
        }
    }

    private fun contextState(context: Context): JSONObject {
        val theme = context.theme
        fun attribute(id: Int): JSONObject {
            val value = TypedValue()
            val found = theme.resolveAttribute(id, value, true)
            return JSONObject().put("found", found)
                .put("type", if (found) value.type else JSONObject.NULL)
                .put("data", if (found) value.data else JSONObject.NULL)
                .put("resource_id", if (found) value.resourceId else JSONObject.NULL)
        }
        return JSONObject().put("identity", System.identityHashCode(context))
            .put("class", context.javaClass.name)
            .put("resources_identity", System.identityHashCode(context.resources))
            .put("theme_identity", System.identityHashCode(theme))
            .put("ui_mode", context.resources.configuration.uiMode)
            .put("is_light_theme", attribute(android.R.attr.isLightTheme))
            .put("force_dark_allowed", attribute(android.R.attr.forceDarkAllowed))
    }

    private fun emitContexts(activity: InjectorActivity, root: View, screen: String) {
        val eventNs = System.nanoTime()
        try {
            val owner = PluginHost.themeController(activity) ?: return
            val decor = activity.window.decorView
            val report = JSONObject().put("schema", 1).put("stage", "public_context_after_focus_frame")
                .put("screen", screen).put("activity_identity", System.identityHashCode(activity))
                .put("task", activity.taskId).put("event_monotonic_ns", eventNs)
                .put("observation", "animation callback after focus; not settlement or presentation proof")
                .put("selected_mode", owner.mode.name).put("committed_mode", owner.committedState.value.name)
                .put("application_ui_mode", appUiMode(activity) ?: JSONObject.NULL)
                .put("activity_context", contextState(activity))
                .put("window_context", contextState(activity.window.context))
                .put("decor_context", contextState(decor.context))
                .put("window_identity", System.identityHashCode(activity.window))
                .put("decor_identity", System.identityHashCode(decor))
                .put("window_token_identity", decor.windowToken?.let { System.identityHashCode(it) } ?: JSONObject.NULL)
                .put("root", view(root)).put("decor", view(decor))
                .put("diagnostic_read_end_monotonic_ns", System.nanoTime())
            val line = report.toString()
            if (line.length <= 4000) Log.i(TAG, line)
            else Log.i(TAG, "{\"status\":\"context_diagnostic_output_bound\"}")
        } catch (failure: Exception) {
            Log.i(TAG, "{\"status\":\"context_diagnostic_failed\",\"error\":\"${failure.javaClass.simpleName}\"}")
        }
    }

    private fun hex(value: Int) = java.lang.String.format(java.util.Locale.ROOT, "#%08x", value)

    private fun palette(value: NativeColorScheme) = JSONObject()
        .put("background", hex(value.background)).put("ink", hex(value.ink))
        .put("card", hex(value.surfaceContainerHigh))

    private fun view(value: View): JSONObject = JSONObject()
        .put("attached", value.isAttachedToWindow).put("laid_out", value.isLaidOut)
        .put("measured_width", value.measuredWidth).put("measured_height", value.measuredHeight)
        .put("alpha", value.alpha).put("layer_type", value.layerType)
        .put("hardware_accelerated", value.isHardwareAccelerated).apply {
            if (Build.VERSION.SDK_INT >= 29) put("force_dark_allowed", value.isForceDarkAllowed)
            val background = value.background
            put("background_class", background?.javaClass?.name ?: "none")
            put("background_alpha", background?.alpha ?: -1)
            put("background_filter", background?.colorFilter?.javaClass?.name ?: "none")
            if (background is NoiseDrawable) {
                val range = background.paintedTextSurface
                put("painted_range_available", range != 0L)
                put("painted_darkest", hex((range ushr 32).toInt()))
                put("painted_lightest", hex(range.toInt()))
            }
        }

    private fun emit(stage: String, activity: PermissionsActivity, root: View,
        retained: NativeColorScheme, buildStartNs: Long, buildEndNs: Long, phases: Phases?) {
        // Capture callback-entry time before diagnostic formatting/resource reads.
        val eventNs = System.nanoTime()
        val uptimeMs = SystemClock.uptimeMillis()
        if (stage == "first_pre_draw") phases?.freeze(eventNs)
        try {
            val owner = PluginHost.themeController(activity) ?: return
            val resources = activity.resources
            val attr = TypedValue()
            val found = activity.theme.resolveAttribute(android.R.attr.forceDarkAllowed, attr, true)
            val lightAttr = TypedValue()
            val lightFound = activity.theme.resolveAttribute(android.R.attr.isLightTheme, lightAttr, true)
            val actual = JSONObject().put("packaged_light_background", hex(resources.getColor(
                smallthingz.ui.R.color.native_default_light_background, activity.theme)))
            if (Build.VERSION.SDK_INT >= 34) {
                actual.put("system_background_light", hex(resources.getColor(android.R.color.system_background_light, activity.theme)))
                    .put("system_on_surface_light", hex(resources.getColor(android.R.color.system_on_surface_light, activity.theme)))
                    .put("system_card_light", hex(resources.getColor(android.R.color.system_surface_container_high_light, activity.theme)))
            }
            val report = JSONObject().put("schema", 1).put("stage", stage)
                .put("activity_identity", System.identityHashCode(activity)).put("task", activity.taskId)
                .put("event_monotonic_ns", eventNs).put("event_uptime_ms", uptimeMs)
                .put("build_start_monotonic_ns", buildStartNs).put("build_end_monotonic_ns", buildEndNs)
                .put("selected_mode", owner.mode.name).put("committed_mode", owner.committedState.value.name)
                .put("ui_mode", resources.configuration.uiMode).put("resolved_dark", injectorDarkTheme(activity))
                .put("application_ui_mode", appUiMode(activity) ?: JSONObject.NULL)
                .put("independent_observer_present", PluginHost.displayNightObserver(activity) != null)
                .put("independent_dark", independentDark(activity) ?: JSONObject.NULL)
                .put("latest_mirror", latestMirror?.json() ?: JSONObject.NULL)
                .put("retained_scheme", palette(retained)).put("fresh_activity_scheme", palette(injectorColorScheme(activity)))
                .put("actual_activity_resources", actual)
                .put("theme_force_dark_present", found)
                .put("theme_force_dark_data", if (found) attr.data else JSONObject.NULL)
                .put("theme_is_light_present", lightFound)
                .put("theme_is_light_data", if (lightFound) lightAttr.data else JSONObject.NULL)
                .put("root", view(root)).put("decor", view(activity.window.decorView))
            phases?.appendTo(report, stage)
            // Observer cost is explicit; first pre-draw is not first display presentation.
            report.put("diagnostic_read_end_monotonic_ns", System.nanoTime())
            val line = report.toString()
            if (line.length <= 3500) Log.i(TAG, line)
            else Log.i(TAG, "{\"status\":\"diagnostic_output_bound\"}")
        } catch (failure: Exception) {
            // A diagnostic failure must not break Settings or disclose arbitrary exception text.
            Log.i(TAG, "{\"status\":\"diagnostic_failed\",\"error\":\"${failure.javaClass.simpleName}\"}")
        }
    }
}
