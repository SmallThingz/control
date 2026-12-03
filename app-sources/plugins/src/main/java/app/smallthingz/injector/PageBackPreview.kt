package app.smallthingz.injector

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import smallthingz.ui.components.NativePageTransition

/** Presentation-only Back: route fields and their existing work change once, after commit settles. */
internal class PageBackPreview(
    private val host: FrameLayout,
    private val motion: NativePageTransition.Panels,
    private val inputRoot: ViewGroup,
) : AutoCloseable {
    private class Preview(val incoming: View, val outgoing: View, val cleanup: () -> Unit,
                          val commit: () -> Unit, val restoreInput: () -> Unit) {
        var committed = false
        var cancelling = false
    }
    private var active: Preview? = null
    private var closed = false
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = stop()
    }
    private val resize = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (oldR > oldL && oldB > oldT && (r - l != oldR - oldL || b - t != oldB - oldT)) stop()
    }
    init { host.addOnAttachStateChangeListener(attachment); host.addOnLayoutChangeListener(resize) }

    fun begin(incoming: View?, outgoing: View, commit: () -> Unit): Boolean {
        if (active?.cancelling == true) stop()
        if (closed || active != null || !host.isAttachedToWindow || !host.isLaidOut ||
            host.windowVisibility != View.VISIBLE || !host.isShown) return false
        // The root owner covers siblings (notably the toolbar) beyond this page viewport.
        // Without an owner, leave Back to the ordinary route; do not offer a partly fenced preview.
        val pointerBlock = NativePageTransition.InputRoot.blockFrom(inputRoot) ?: return false
        // After process restore the old viewport may not exist. Its own blank backdrop is honest;
        // never rebuild an editor or issue a file/permission read just to preview a cancelled Back.
        val placeholder = if (incoming == null) View(host.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            host.addView(this, FrameLayout.LayoutParams(-1, -1))
            measure(View.MeasureSpec.makeMeasureSpec(host.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(host.height, View.MeasureSpec.EXACTLY))
            layout(0, 0, host.width, host.height)
        } else null
        val previous = incoming ?: checkNotNull(placeholder)
        val accessibility = inputRoot.importantForAccessibility
        val focusability = inputRoot.descendantFocusability
        val focused = inputRoot.findFocus()
        inputRoot.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        inputRoot.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        inputRoot.clearFocus()
        val run = Preview(previous, outgoing, { placeholder?.let(host::removeView) }, commit, {
            pointerBlock.close()
            inputRoot.importantForAccessibility = accessibility
            inputRoot.descendantFocusability = focusability
            if (!closed && focused?.isShown == true) focused.requestFocus()
        })
        active = run
        val accepted = try {
            motion.preview(previous, outgoing, NativePageTransition.Direction.BACK) {
                if (active === run && run.committed) {
                    active = null
                    try { run.commit() } finally { run.cleanup(); run.restoreInput() }
                }
            }
        } catch (failure: Throwable) {
            active = null
            try { run.cleanup() } finally { run.restoreInput() }
            throw failure
        }
        if (!accepted) { active = null; run.cleanup(); run.restoreInput() }
        return accepted
    }

    fun progress(value: Float) {
        if (active?.let { !it.committed && !it.cancelling } == true) motion.seekPreview(value)
    }

    fun cancel() {
        val run = active ?: return
        if (run.committed || run.cancelling) return // Late cancellation cannot retire an accepted mutation.
        run.cancelling = true
        motion.show(run.outgoing, run.incoming, NativePageTransition.Direction.FORWARD) {
            if (active === run) {
                active = null
                run.cleanup(); run.restoreInput()
            }
        }
    }

    fun commit(): Boolean {
        val run = active ?: return false
        if (run.committed) return true
        if (run.cancelling) { stop(); return false }
        if (!motion.isRunning) { active = null; run.cleanup(); run.restoreInput(); return false }
        run.committed = true
        motion.commitPreview()
        return true
    }

    fun stop() {
        // An idle preview owns no motion. Ordinary navigation may still need to reverse its pair.
        val run = active ?: return
        motion.cancel() // Accepted commits deliver; uncommitted previews restore the outgoing route.
        if (active === run) {
            active = null
            run.cleanup(); run.restoreInput()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        val run = active
        active = null
        motion.cancel()
        run?.cleanup?.invoke(); run?.restoreInput?.invoke()
        host.removeOnAttachStateChangeListener(attachment)
        host.removeOnLayoutChangeListener(resize)
    }
}
