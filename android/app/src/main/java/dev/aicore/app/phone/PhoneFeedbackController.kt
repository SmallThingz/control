package dev.aicore.app.phone

import android.os.Build
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.geometry.Offset
import smallthingz.ui.geometry.Rect
import smallthingz.ui.input.phase.NativeWindowPointerCoordinates
import smallthingz.ui.platform.AndroidUiDispatcher
import smallthingz.ui.reverb.ReverbAppFeedbackHostView
import smallthingz.ui.reverb.ReverbAppFeedbackOverlayLayout
import smallthingz.ui.reverb.ReverbEnvironment
import smallthingz.ui.reverb.ReverbFeedbackMessage
import smallthingz.ui.reverb.ReverbTheme
import smallthingz.ui.runtime.withFrameNanos
import smallthingz.ui.text.view.NativePlainTextViewGeometry
import smallthingz.ui.text.view.NativeSourceAccessibilityNode
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.text.view.PlainTextAccessibilityWindowScope

/**
 * Transient, passive Reverb feedback in an existing full-window content FrameLayout.
 * The overlay exists only during delivery; it never occupies a screen-frame row.
 * Call bind from resume/pause, screen changes and theme preview; close on destruction.
 * All calls are on main. Authorized messages are bounded/ordered; pause/focus loss hides
 * without acknowledgement. Route changes, dismiss and close retire pending delivery.
 */
internal class PhoneFeedbackController(
    private val host: FrameLayout,
    initialTheme: ReverbTheme,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
    private val cursor = PlainTextAccessibilityWindowScope(host)
    private var theme = initialTheme
    private var bottomClearanceDp = 20
    private var active = false
    private var screen: Any? = null
    private var closed = false
    private var current: Overlay? = null
    private val pending = PhoneFeedbackQueue()
    private var expiry: Job? = null
    private var generation = 0L
    private var observer: ViewTreeObserver? = null
    private val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (!focused) hide() else presentPending()
    }
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        val visible = current
        if (visible != null) {
            if (!canDisplay()) hide() else visible.refreshInsets(host)
        } else presentPending() // Visibility may return without a focus/attach/lifecycle event.
        true
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            observeWindow()
            presentPending()
        }
        override fun onViewDetachedFromWindow(view: View) {
            hide()
            releaseWindow()
        }
    }

    init {
        mainThread()
        host.addOnAttachStateChangeListener(attachment)
        if (host.isAttachedToWindow) observeWindow()
    }

    /**
     * active means resumed/admitted. Clearance is above system/IME insets, not reserved space.
     * Reference Reverb uses 104dp on Home and 20dp above Settings/panels; host maps its dock.
     */
    fun bind(theme: ReverbTheme, active: Boolean, screen: Any, bottomClearanceDp: Int = 20) {
        mainThread()
        if (closed) return
        require(bottomClearanceDp >= 0)
        if (this.screen != screen) dismiss()
        this.theme = theme
        this.bottomClearanceDp = bottomClearanceDp
        this.active = active
        this.screen = screen
        if (!canDisplay()) hide()
        else {
            current?.let {
                it.renderer.bindEnvironment(environment())
                it.requestLayout()
            }
            presentPending()
        }
    }

    fun show(message: CharSequence) = show(message, NativeFeedbackTone.INFO)

    fun show(message: CharSequence, tone: NativeFeedbackTone) {
        mainThread()
        if (closed) return
        val text = message.toString().trim()
        if (text.isEmpty()) return
        pending.add(text, tone)
        presentPending()
    }

    private fun presentPending() {
        if (current != null || !canDisplay()) return
        val event = pending.head ?: return
        val revision = generation
        val overlay = Overlay()
        current = overlay
        overlay.attachTo(host)
        overlay.renderer.setVisibilityAllowed(true)
        overlay.renderer.display(ReverbFeedbackMessage(event.text, event.tone))
        expiry = scope.launch {
            // Match the reference's visible-frame barrier before starting accessible duration.
            withFrameNanos { }
            withFrameNanos { }
            if (generation != revision || current !== overlay) return@launch
            while (generation == revision && current === overlay && canDisplay() &&
                (overlay.renderer.width == 0 || overlay.renderer.height == 0)) {
                withFrameNanos { }
            }
            if (generation != revision || current !== overlay) return@launch
            if (!canDisplay()) { hide(); return@launch }
            delay(timeoutMillis(event))
            if (generation == revision && current === overlay) {
                if (canDisplay()) {
                    pending.acknowledge(event)
                    hide()
                    presentPending()
                } else hide()
            }
        }
    }

    fun dismiss() {
        mainThread()
        pending.clear()
        hide()
    }

    /** Retire only obsolete feedback; unrelated requested outcomes keep their queue position. */
    fun dismiss(message: CharSequence) {
        mainThread()
        if (closed) return
        val previous = pending.head
        pending.remove(message.toString().trim())
        if (previous !== pending.head) hide()
        presentPending()
    }

    private fun hide() {
        generation++
        expiry?.cancel()
        expiry = null
        val old = current
        current = null // Retire before accessibility/detach callbacks can reenter.
        if (old != null) {
            try { old.renderer.close() } finally { host.removeView(old) }
        }
    }

    override fun close() {
        mainThread()
        if (closed) return
        closed = true
        active = false
        try { dismiss() } finally {
            releaseWindow()
            host.removeOnAttachStateChangeListener(attachment)
            scope.cancel()
        }
    }

    private fun environment() = ReverbEnvironment(theme.density, theme.fontResolver, theme.palette)
    private fun canDisplay() = !closed && active && host.isAttachedToWindow && host.isShown && host.hasWindowFocus()
    private fun timeoutMillis(event: PhoneFeedbackQueue.Event): Long {
        val base = event.baseTimeoutMillis
        val manager = host.context.getSystemService(AccessibilityManager::class.java)
        return if (Build.VERSION.SDK_INT >= 29 && manager != null)
            manager.getRecommendedTimeoutMillis(base.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT).toLong().coerceAtLeast(base)
        else base
    }

    private fun observeWindow() {
        releaseWindow()
        if (closed) return
        observer = host.viewTreeObserver.also {
            it.addOnWindowFocusChangeListener(focus)
            it.addOnPreDrawListener(preDraw)
        }
    }

    private fun releaseWindow() {
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnWindowFocusChangeListener(focus)
            it.removeOnPreDrawListener(preDraw)
        }
        observer = null
    }

    private fun mainThread() = check(Looper.myLooper() === Looper.getMainLooper())

    private inner class Overlay : ReverbAppFeedbackOverlayLayout(host.context) {
        private val pointer = NativeWindowPointerCoordinates { this }
        private var shieldGesture = false
        val renderer = ReverbAppFeedbackHostView(context, environment(), this, scope) { content, clips ->
            val geometry = NativePlainTextViewGeometry(this, clips,
                rootContentClip = { Rect(0f, 0f, width.toFloat(), height.toFloat()) })
            val leases = mutableListOf<AutoCloseable>()
            fun bindText(view: View) {
                if (view is ParagraphView) leases += view.bindPlainTextAccessibility(cursor, geometry,
                    sourceNode = { NativeSourceAccessibilityNode.fromView(view) },
                    exposed = { current === this && canDisplay() && view.isShown })
                if (view is ViewGroup) for (index in 0 until view.childCount) bindText(view.getChildAt(index))
            }
            bindText(content)
            AutoCloseable { leases.asReversed().forEach { it.close() } }
        }

        init {
            isFocusable = false
            isClickable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            clipChildren = false
            addView(renderer)
            refreshInsets(host)
        }

        // Shield only the canonical rounded card. The rest of the overlay passes through.
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                pointer.begin(event)
                val hit = renderer.parentPointerLayout(pointer.windowPositionInScreen)
                shieldGesture = canDisplay() && hit.placed &&
                    hit.withinLayerBounds(hit.screenToLocal(Offset(event.rawX, event.rawY)))
            }
            val handled = shieldGesture
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
                shieldGesture = false
            return handled
        }

        override val feedbackView: View get() = renderer
        override val feedbackDensity: Float get() = theme.density.density
        override val feedbackBottomClearanceDp: Int get() = bottomClearanceDp
    }
}

/** Pure bounded queue: the unacknowledged head survives pressure and stale completion. */
internal class PhoneFeedbackQueue(private val capacity: Int = 16) {
    class Event(val text: String, val tone: NativeFeedbackTone) {
        val baseTimeoutMillis: Long get() = if (tone == NativeFeedbackTone.ERROR)
            (text.length.toLong() * 50L).coerceIn(4_500L, 20_000L) else 2_800L
    }
    private val events = ArrayDeque<Event>()
    init { require(capacity > 0) }
    val head: Event? get() = events.firstOrNull()
    fun add(text: String, tone: NativeFeedbackTone = NativeFeedbackTone.INFO) {
        if (events.size == capacity) {
            if (capacity == 1) return
            events.removeAt(1)
        }
        events.addLast(Event(text, tone))
    }
    fun acknowledge(event: Event) {
        if (head === event) events.removeFirst()
    }
    fun remove(text: String) { events.removeAll { it.text == text } }
    fun clear() = events.clear()
}
