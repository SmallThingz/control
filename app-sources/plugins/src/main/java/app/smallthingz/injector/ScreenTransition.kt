package app.smallthingz.injector

import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import smallthingz.ui.components.NativePageTransition

/** Toolbar navigation keeps its existing action, but cannot dispatch through a moving page. */
internal fun android.view.View.withScreenTransitionInput(action: () -> Unit) {
    var ancestor: android.view.View? = this
    while (ancestor != null) {
        if (ancestor is NativePageTransition.InputRoot && !ancestor.admitsSurfaceInput(this)) return
        ancestor = ancestor.parent as? android.view.View
    }
    action()
}

/** Panel motion is shared with the library; model updates do not start navigation animations. */
internal fun ViewGroup.beginScreenTransition(forward: Boolean) =
    NativePageTransition.beginVertical(this, if (forward) NativePageTransition.Direction.FORWARD
        else NativePageTransition.Direction.BACK)

/** Setup advances both page bodies in one direction, with opposite enter/exit edges. */
internal fun ViewGroup.beginSetupPageTransition(forward: Boolean) =
    NativePageTransition.beginHorizontal(this, if (forward) NativePageTransition.Direction.FORWARD
        else NativePageTransition.Direction.BACK)

/** Internal detail routes use retained foreground panels, independently of legacy scene callers. */
internal fun FrameLayout.screenPanels() = NativePageTransition.Panels(this)

/**
 * Activity boundaries retain their lifecycle/data owners. A short-lived, visual-only copy of our
 * own source content bridges the two windows; the shared retained-panel owner supplies motion.
 * Nothing is persisted, and no Surface/Texture/foreign window capture API is used.
 */
internal class ActivityScreenTransition(
    private val host: FrameLayout,
    private val page: android.view.View,
    private val route: ScreenMotionRoute,
    private val source: () -> android.graphics.Bitmap?,
    private val panelProgress: ((Float) -> Unit)? = null,
) : AutoCloseable {
    private var panels = NativePageTransition.Panels(host)
    private val predictiveSettlement = if (route == ScreenMotionRoute.END_PANEL)
        NativePageTransition.PredictiveSettlement.REMAINING_PROGRESS
        else NativePageTransition.PredictiveSettlement.FULL_DURATION
    private var sourcePixels = false
    private val openDirection get() = if (route == ScreenMotionRoute.SETTINGS_REVEAL && sourcePixels)
        NativePageTransition.Direction.BACK else NativePageTransition.Direction.FORWARD
    private val closeDirection get() = if (route == ScreenMotionRoute.SETTINGS_REVEAL && sourcePixels)
        NativePageTransition.Direction.FORWARD else NativePageTransition.Direction.BACK
    private var image: android.view.View? = null
    private var bitmap: android.graphics.Bitmap? = null
    private var closed = false
    private var closing = false
    private var preview = false
    private var complete: (() -> Unit)? = null
    private var releaseInput: (() -> Unit)? = null
    private var restoreFocus = true
    private val resize = android.view.View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (oldR > oldL && oldB > oldT && (r - l != oldR - oldL || b - t != oldB - oldT)) stop()
    }
    private val attachment = object : android.view.View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: android.view.View) = Unit
        override fun onViewDetachedFromWindow(view: android.view.View) = stop()
    }
    init {
        host.addOnLayoutChangeListener(resize)
        host.addOnAttachStateChangeListener(attachment)
    }

    private val ready get() = host.isLaidOut && host.isAttachedToWindow && host.isShown &&
        host.windowVisibility == android.view.View.VISIBLE && host.width > 0 && host.height > 0

    private fun install(snapshot: android.graphics.Bitmap?): android.view.View? {
        image?.let { snapshot?.recycle(); return it }
        if (closed || !ready) {
            snapshot?.recycle()
            return null
        }
        panels.close()
        bitmap = snapshot
        sourcePixels = snapshot != null
        panels = NativePageTransition.Panels(host, when {
            route == ScreenMotionRoute.END_PANEL -> Gravity.RIGHT
            route == ScreenMotionRoute.SETTINGS_REVEAL && !sourcePixels -> Gravity.TOP
            else -> Gravity.BOTTOM
        }, renderOffset = if (panelProgress == null) null else { moving, offset ->
            if (moving === page) {
                // Native incident content owns translation and alpha; its outer root stays fixed.
                page.translationX = 0f
                panelProgress.invoke((1f - kotlin.math.abs(offset) / host.width.coerceAtLeast(1)).coerceIn(0f, 1f))
            } else moving.translationX = offset
        })
        // Capture failure is a directional live-page entrance over this window's own backdrop.
        // It does not fabricate Home or expose another window. With a valid source, Settings
        // instead reveals its stationary page by lowering the actual source pixels.
        val background = if (snapshot == null) android.view.View(host.context)
            else android.widget.ImageView(host.context).apply {
                scaleType = android.widget.ImageView.ScaleType.FIT_XY
                setImageBitmap(snapshot)
            }
        return background.apply {
            // Decorative pixels cannot expose source actions/semantics in the destination window.
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isClickable = false
            isFocusable = false
            host.addView(this, FrameLayout.LayoutParams(-1, -1))
            measure(android.view.View.MeasureSpec.makeMeasureSpec(host.width, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(host.height, android.view.View.MeasureSpec.EXACTLY))
            layout(0, 0, host.width, host.height)
            image = this
        }
    }

    private fun lockInput() {
        if (releaseInput != null) return
        val input = NativePageTransition.InputRoot.blockFrom(host)
        val accessibility = page.importantForAccessibility
        val group = page as? ViewGroup
        val focusability = group?.descendantFocusability
        val focused = page.findFocus()
        page.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        group?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        page.clearFocus()
        releaseInput = {
            page.importantForAccessibility = accessibility
            if (focusability != null) group?.descendantFocusability = focusability
            if (restoreFocus && !closed && page.visibility == android.view.View.VISIBLE && page.parent === host &&
                page.isAttachedToWindow && page.hasWindowFocus() && focused?.isShown == true &&
                focused.rootView === page.rootView) focused.requestFocus()
            input?.close()
        }
    }

    fun open(snapshot: android.graphics.Bitmap?) {
        val background = install(snapshot) ?: return
        lockInput()
        panels.show(page, background, openDirection, ::releaseImage)
    }

    fun beginBack(onFinished: () -> Unit): Boolean {
        if (closed || closing || !ready) return false
        val background = image ?: install(source()) ?: return false
        complete = onFinished
        preview = true
        lockInput()
        val accepted = panels.preview(background, page, closeDirection) {
            preview = false
            closing = true
            val done = complete
            complete = null
            done?.invoke()
        }
        if (!accepted) {
            preview = false
            complete = null
            releaseImage()
            return false
        }
        return true
    }

    fun seekBack(progress: Float) { if (preview) panels.seekPreview(progress) }

    fun cancelBack() {
        if (!preview || closed || closing) return
        preview = false
        complete = null
        // A reverse of the same pair rebases its exact presented pose, including interrupted entry.
        panels.cancelPreview(predictiveSettlement, ::releaseImage)
    }

    fun finish(onFinished: () -> Unit): Boolean {
        if (closing) return true
        if (!preview && !beginBack(onFinished)) return false
        if (!panels.isRunning) {
            preview = false
            complete = null
            releaseImage()
            return false
        }
        complete = onFinished
        closing = true
        panels.commitPreview(predictiveSettlement)
        return true
    }

    fun stopWithoutRestoringFocus() {
        restoreFocus = false
        try { stop() } finally { restoreFocus = true }
    }

    /** Leaving the foreground cannot retain a bitmap, shield, or half-presented route. */
    fun stop() {
        if (preview && !closing) { complete = null; preview = false }
        panels.cancel()
        releaseImage()
    }

    private fun releaseImage() {
        (image as? android.widget.ImageView)?.setImageDrawable(null)
        image?.let(host::removeView)
        image = null
        // Clear the ImageView/display-list reference before returning this bounded allocation.
        bitmap?.recycle()
        bitmap = null
        val restore = releaseInput
        releaseInput = null
        restore?.invoke()
    }

    override fun close() {
        if (closed) return
        closed = true
        complete = null
        panels.close()
        releaseImage()
        host.removeOnLayoutChangeListener(resize)
        host.removeOnAttachStateChangeListener(attachment)
    }
}

/** One pending handoff, plus weak source identities that survive an Activity's recreation. */
internal object ScreenMotionSources {
    const val SOURCE = "app.smallthingz.injector.motion.SOURCE"
    const val HANDOFF = "app.smallthingz.injector.motion.HANDOFF"
    const val ID_STATE = "app.smallthingz.injector.motion.ID"
    // At most 2 MiB per ARGB_8888 image. Scale before allocating, not after full-frame capture.
    const val MAX_PIXELS = 512 * 1024
    private val sources = mutableMapOf<String, java.lang.ref.WeakReference<InjectorActivity>>()
    private data class Pending(val key: String, val source: String, val bitmap: android.graphics.Bitmap?)
    private var pending: Pending? = null

    fun register(id: String, activity: InjectorActivity) {
        sources.entries.removeAll { it.value.get() == null }
        sources[id] = java.lang.ref.WeakReference(activity)
    }
    fun unregister(id: String, activity: InjectorActivity) {
        if (sources[id]?.get() === activity) {
            clearPending(id)
            sources.remove(id)
        }
    }
    fun find(id: String?): InjectorActivity? = id?.let { sources[it]?.get() }
    fun stage(id: String, snapshot: android.graphics.Bitmap?): String {
        pending?.bitmap?.recycle()
        return java.util.UUID.randomUUID().toString().also { pending = Pending(it, id, snapshot) }
    }
    fun take(key: String?): android.graphics.Bitmap? {
        val handoff = pending?.takeIf { it.key == key } ?: return null
        pending = null
        return handoff.bitmap
    }
    fun clearPending(id: String, owner: InjectorActivity? = null) {
        if (owner != null && sources[id]?.get() !== owner) return
        if (pending?.source == id) { pending?.bitmap?.recycle(); pending = null }
    }

    fun capture(view: android.view.View): android.graphics.Bitmap? {
        if (!view.isLaidOut || view.width <= 0 || view.height <= 0) return null
        val size = screenSnapshotSize(view.width, view.height, MAX_PIXELS) ?: return null
        var bitmap: android.graphics.Bitmap? = null
        return try {
            android.graphics.Bitmap.createBitmap(size.first, size.second, android.graphics.Bitmap.Config.ARGB_8888)
                .also {
                    bitmap = it
                    val canvas = android.graphics.Canvas(it)
                    canvas.scale(size.first.toFloat() / view.width, size.second.toFloat() / view.height)
                    view.draw(canvas)
                }
        } catch (_: RuntimeException) { bitmap?.recycle(); null }
          catch (_: OutOfMemoryError) { bitmap?.recycle(); null }
    }
}
