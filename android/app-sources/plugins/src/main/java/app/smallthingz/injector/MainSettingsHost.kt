package app.smallthingz.injector

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.core.view.descendants
import smallthingz.ui.common.NativeSurfaceInputAdmission
import smallthingz.ui.components.NativePageTransition
import smallthingz.ui.injector.InjectMainSettingsMotion

/** Retained live content, independently fenced from rendering and from the moving viewport. */
internal class MainSettingsSurface(context: Context) : FrameLayout(context), NativeSurfaceInputAdmission {
    var active = false
        private set

    fun admit(value: Boolean) {
        if (active == value) return
        active = value
        importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        descendantFocusability = if (value) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        if (!value) {
            cancelPendingInputEvents()
            clearFocus()
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
    }

    override fun admitsSurfaceInput(descendant: View) = active
    override fun dispatchTouchEvent(event: MotionEvent) = if (active) super.dispatchTouchEvent(event) else true
    override fun dispatchGenericMotionEvent(event: MotionEvent) = if (active) super.dispatchGenericMotionEvent(event) else true
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        if (event.keyCode == KeyEvent.KEYCODE_BACK) super.dispatchKeyEvent(event)
        else if (active) super.dispatchKeyEvent(event) else true
    override fun requestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean =
        active && super.requestSendAccessibilityEvent(child, event)
    override fun sendAccessibilityEventUnchecked(event: AccessibilityEvent) {
        if (active) super.sendAccessibilityEventUnchecked(event)
    }
}

/** Home lowers to reveal Settings. Both roots remain live; no Activity or bitmap handoff. */
internal class MainSettingsHost(
    private val viewport: FrameLayout,
    val home: MainSettingsSurface,
    val settings: MainSettingsSurface,
    private val onAdmission: (home: Boolean, settings: Boolean) -> Unit,
) : AutoCloseable {
    private val motion = InjectMainSettingsMotion(viewport, home, settings)
    var settingsShown = false
        private set
    private var resumed = false
    private var moving = false
    private var preview = false
    private var cancelling = false
    private var committing = false
    private var previewFocus: View? = null
    private var previewAccessibilityFocus: View? = null
    private var closed = false
    private var inputLease: AutoCloseable? = null
    private var lastAdmission: Triple<Boolean, Boolean, Boolean>? = null
    private var generation = 0L
    val homeActive get() = !closed && resumed && !moving && !settingsShown
    val settingsActive get() = !closed && resumed && !moving && settingsShown
    private val resize = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (or > ol && ob > ot && (r - l != or - ol || b - t != ob - ot)) stop()
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = stop()
    }

    init {
        require(home.parent === viewport && settings.parent === viewport)
        viewport.addOnLayoutChangeListener(resize)
        viewport.addOnAttachStateChangeListener(attachment)
        settle()
    }

    fun restore(showSettings: Boolean) {
        check(!moving)
        settingsShown = showSettings
        settle()
    }

    fun setResumed(value: Boolean) {
        if (closed) return
        resumed = value
        if (!value) stop() else publishAdmission()
    }

    fun open(): Boolean {
        if (closed || !resumed || settingsShown || moving) return false
        settingsShown = true
        val expected = beginMotion()
        if (closed || !resumed || !moving || generation != expected || !settingsShown) return false
        // Shared Reverb placement lowers Home above the retained Settings layer.
        motion.showSettings(true) { complete(expected) }
        return true
    }

    fun returnHome(): Boolean {
        if (committing) return true
        if (closed || !resumed || !settingsShown) return false
        if (preview && !cancelling) return commitBack()
        if (cancelling) {
            val previous = generation
            stop()
            // Cancellation settlement can synchronously close/pause or navigate in admission.
            // Do not acquire a new input lease after that newer decision.
            if (closed || !resumed || generation != previous || !settingsShown) return false
        }
        settingsShown = false
        val expected = beginMotion()
        if (closed || !moving || generation != expected || settingsShown) return false
        motion.showSettings(false) { complete(expected) }
        return true
    }

    fun beginBack(): Boolean {
        if (closed || !resumed || !settingsShown || preview && !cancelling || committing || !viewport.hasWindowFocus()) return false
        if (!cancelling) {
            previewFocus = settings.findFocus()
            previewAccessibilityFocus = settings.descendants.firstOrNull { it.isAccessibilityFocused }
        }
        cancelling = false
        val expected = beginMotion()
        if (closed || !resumed || !moving || generation != expected || !settingsShown) return false
        preview = true
        val accepted = motion.previewBack {
            if (!closed && generation == expected) {
                settingsShown = false
                settle()
            }
        }
        if (!accepted && generation == expected) settle(restoreFocus = true)
        return accepted
    }

    fun progressBack(progress: Float) { if (preview && !cancelling) motion.seekPreview(progress) }

    fun cancelBack() {
        if (!preview || cancelling || closed) return
        cancelling = true
        val expected = generation
        motion.cancelPreview(onFinished = { if (!closed && generation == expected) settle(restoreFocus = true) })
    }

    fun commitBack(): Boolean {
        if (!preview || cancelling || closed || !motion.isRunning) return false
        preview = false
        committing = true
        motion.commitPreview()
        return true
    }

    private fun beginMotion(): Long {
        val expected = ++generation
        if (inputLease == null) inputLease = NativePageTransition.InputRoot.blockFrom(viewport)
        moving = true
        publishAdmission()
        return expected
    }

    private fun complete(expected: Long) { if (!closed && generation == expected) settle() }

    private fun settle(restoreFocus: Boolean = false) {
        val focus = previewFocus
        val accessibilityFocus = previewAccessibilityFocus
        previewFocus = null
        previewAccessibilityFocus = null
        moving = false
        preview = false
        cancelling = false
        committing = false
        motion.settle(settingsShown)
        inputLease?.close()
        inputLease = null
        val expected = generation
        publishAdmission()
        if (restoreFocus && expected == generation && settingsActive && settings.hasWindowFocus() && settings.isAttachedToWindow) {
            if (focus?.isShown == true && settings.descendants.any { it === focus }) focus.requestFocus()
            if (accessibilityFocus?.isShown == true && !accessibilityFocus.isAccessibilityFocused &&
                settings.descendants.any { it === accessibilityFocus }) {
                accessibilityFocus.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
    }

    private fun publishAdmission() {
        val next = Triple(homeActive, settingsActive, settingsShown)
        home.admit(next.first)
        settings.admit(next.second)
        if (next != lastAdmission) {
            lastAdmission = next
            onAdmission(next.first, next.second)
        }
    }

    fun stopPreview() {
        if (preview || cancelling) stop()
    }

    /** Ordinary navigation settles; uncommitted predictive Back keeps Settings. */
    fun stop() {
        val expected = generation
        // Shared settlement retires callbacks. A committed Back already owns Home even
        // if its endpoint callback has not run; an uncommitted preview still owns Settings.
        if (committing) settingsShown = false
        complete(expected)
    }

    override fun close() {
        if (closed) return
        closed = true
        ++generation
        // Destruction retires callbacks without reopening either owner's work.
        motion.close()
        inputLease?.close()
        inputLease = null
        publishAdmission()
        viewport.removeOnLayoutChangeListener(resize)
        viewport.removeOnAttachStateChangeListener(attachment)
    }
}
