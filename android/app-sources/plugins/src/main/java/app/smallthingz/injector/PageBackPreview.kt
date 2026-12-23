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
    private class Preview(val incoming: View, val outgoing: View, val placeholder: Boolean,
                          val release: (Boolean) -> Unit, val current: () -> Boolean,
                          val admitCommit: () -> Boolean, val commit: () -> Unit) {
        var committed = false
        var cancelling = false
        var restoreFocus = true
    }
    private var active: Preview? = null
    private var closed = false
    fun captureOwner(): ((Boolean) -> Boolean)? {
        val run = active?.takeUnless { it.cancelling || it.committed } ?: return null
        return { invoking ->
            when {
                active !== run -> false
                run.current() && (!invoking || run.admitCommit()) -> true
                else -> { stop(); false }
            }
        }
    }
    private val ownerInvalidation = (host.context as? InjectorActivity)?.observeBackInvalidation(::stop)
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = stop()
    }
    private val resize = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (oldR > oldL && oldB > oldT && (r - l != oldR - oldL || b - t != oldB - oldT)) stop()
    }
    init { host.addOnAttachStateChangeListener(attachment); host.addOnLayoutChangeListener(resize) }

    fun begin(incoming: View?, outgoing: View, commit: () -> Unit): Boolean =
        begin(incoming, outgoing, { true }, commit)

    fun begin(incoming: View?, outgoing: View, current: () -> Boolean, commit: () -> Unit): Boolean =
        begin(incoming, outgoing, current, { true }, commit)

    fun begin(incoming: View?, outgoing: View, current: () -> Boolean, admitCommit: () -> Boolean, commit: () -> Unit): Boolean {
        val previous = active
        if (previous?.cancelling == true) {
            if (previous.outgoing === outgoing && (incoming === previous.incoming || incoming == null && previous.placeholder) &&
                motion.reversalTarget(outgoing, NativePageTransition.Direction.BACK) === previous.incoming && current()) {
                return start(Preview(previous.incoming, outgoing, previous.placeholder, previous.release, current, admitCommit, commit))
            }
            stop()
        }
        if (closed || active != null || !host.isAttachedToWindow || !host.isLaidOut ||
            host.windowVisibility != View.VISIBLE || !host.isShown || !current()) return false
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
        val target = incoming ?: checkNotNull(placeholder)
        val accessibility = inputRoot.importantForAccessibility
        val focusability = inputRoot.descendantFocusability
        val focused = inputRoot.findFocus()
        inputRoot.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        inputRoot.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        inputRoot.clearFocus()
        return start(Preview(target, outgoing, placeholder != null, { restoreFocus ->
            placeholder?.let(host::removeView)
            pointerBlock.close()
            inputRoot.importantForAccessibility = accessibility
            inputRoot.descendantFocusability = focusability
            if (restoreFocus && !closed && inputRoot.hasWindowFocus() && focused?.isAttachedToWindow == true &&
                focused.isShown && focused.rootView === inputRoot.rootView) focused.requestFocus()
        }, current, admitCommit, commit))
    }

    private fun start(run: Preview): Boolean {
        active = run
        val accepted = try {
            motion.preview(run.incoming, run.outgoing, NativePageTransition.Direction.BACK) {
                if (active === run && run.committed) {
                    active = null
                    try {
                        if (run.current() && run.admitCommit()) run.commit() else {
                            if (run.incoming.parent === host) run.incoming.visibility = View.GONE
                            if (run.outgoing.parent === host) run.outgoing.visibility = View.VISIBLE
                        }
                    } finally { run.release(run.restoreFocus) }
                }
            }
        } catch (failure: Throwable) {
            if (active === run) { active = null; run.release(false) }
            throw failure
        }
        if (!accepted && active === run) { active = null; run.release(run.restoreFocus) }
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
                run.release(run.restoreFocus)
            }
        }
    }

    fun commit(): Boolean {
        val run = active ?: return false
        if (run.committed) return true
        if (run.cancelling) { stop(); return false }
        if (!run.current() || !run.admitCommit()) { stop(); return true }
        if (!motion.isRunning) { active = null; run.release(run.restoreFocus); return false }
        run.committed = true
        motion.commitPreview()
        return true
    }

    fun stop() {
        // An idle preview owns no motion. Ordinary navigation may still need to reverse its pair.
        val run = active ?: return
        run.restoreFocus = false
        motion.cancel() // Accepted commits deliver; uncommitted previews restore the outgoing route.
        if (active === run) {
            active = null
            run.release(false)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        ownerInvalidation?.close()
        val run = active
        active = null
        motion.cancel()
        run?.release?.invoke(false)
        host.removeOnAttachStateChangeListener(attachment)
        host.removeOnLayoutChangeListener(resize)
    }
}
