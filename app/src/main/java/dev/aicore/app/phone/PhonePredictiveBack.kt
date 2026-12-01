package dev.aicore.app.phone

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import androidx.annotation.RequiresApi
import dev.aicore.app.phone.browser.PhoneBrowserView
import smallthingz.ui.reverb.ReverbControlScreenFrame
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** Seeks the pinned NativeScreenTransition entry backwards. A registration owns at most one commit. */
@RequiresApi(34)
internal class PhonePredictiveBack(
    private val resolveTarget: () -> Pair<View, Any>?,
    private val cancelEntry: (View) -> Unit,
    private val releaseTarget: (View) -> Unit,
    private val invokeBack: () -> Unit,
    private val renew: () -> Unit,
) : OnBackAnimationCallback {
    private val curve = DecelerateInterpolator()
    private val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit

        override fun onViewDetachedFromWindow(view: View) {
            if (!retired && captured?.first === view) {
                invalidate()
                renew()
            }
        }
    }
    private var captured: Pair<View, Any>? = null
    private var moving: View? = null
    private var returning: ValueAnimator? = null
    private var startTime = 1f
    private var entryTime = 1f
    private var started = false
    private var cancelled = false
    private var retired = false

    override fun onBackStarted(backEvent: BackEvent) {
        if (retired || started) return
        val target = resolveTarget()
        val view = target?.first
        // A new swipe may interrupt entry or a previous cancellation at its current presented pose.
        val alpha = view?.alpha?.coerceIn(0f, 1f) ?: 1f
        captured?.first?.removeOnAttachStateChangeListener(detach)
        releaseMotion()
        captured = target
        view?.addOnAttachStateChangeListener(detach)
        started = true
        cancelled = false
        if (view == null || !canAnimate(view)) return
        cancelEntry(view)
        moving = view
        startTime = 1f - sqrt(1f - alpha)
        seek(startTime * (1f - backEvent.progress.coerceIn(0f, 1f)))
    }

    override fun onBackProgressed(backEvent: BackEvent) {
        if (retired || !started || cancelled || !matchesTarget()) return
        val view = moving ?: return
        if (!canAnimate(view)) releaseMotion()
        else seek(startTime * (1f - backEvent.progress.coerceIn(0f, 1f)))
    }

    override fun onBackCancelled() {
        if (retired || !started || cancelled || !matchesTarget()) return
        cancelled = true
        started = false
        val view = moving
        if (view == null || !canAnimate(view) || entryTime >= 1f) {
            releaseMotion()
            renew()
            return
        }
        val motion = ValueAnimator.ofFloat(entryTime, 1f)
        returning = motion
        motion.duration = ((1f - entryTime) * ENTRY_MS).roundToLong().coerceAtLeast(1L)
        motion.interpolator = LinearInterpolator()
        motion.addUpdateListener {
            if (returning === motion && matchesTarget()) seek(it.animatedValue as Float)
        }
        motion.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (returning !== motion) return
                returning = null
                releaseMotion()
                renew()
            }
        })
        motion.start()
    }

    override fun onBackInvoked() {
        if (retired || cancelled || (started && !matchesTarget())) return
        invalidate()
        invokeBack()
    }

    /** Call before another route or window takes this surface, including during cancel settlement. */
    fun invalidate() {
        retired = true
        started = false
        captured?.first?.removeOnAttachStateChangeListener(detach)
        captured = null
        releaseMotion()
    }

    fun recheckTarget() {
        if (!retired && (started || returning != null)) matchesTarget()
    }

    private fun matchesTarget(): Boolean {
        if (captured == resolveTarget() && captured?.first?.isAttachedToWindow != false) return true
        invalidate()
        renew()
        return false
    }

    private fun seek(time: Float) {
        val view = moving ?: return
        entryTime = time
        val alpha = curve.getInterpolation(time)
        view.alpha = alpha
        view.translationY = (1f - alpha) * ENTRY_DP * view.resources.displayMetrics.density
    }

    private fun releaseMotion() {
        val animator = returning
        returning = null
        animator?.cancel()
        moving?.let(releaseTarget)
        moving = null
    }

    private fun canAnimate(view: View) = view.isAttachedToWindow && view.isShown && view.hasWindowFocus() &&
        view.windowVisibility == View.VISIBLE && ValueAnimator.areAnimatorsEnabled()

    private companion object {
        // NativeScreenTransition at native-ui 93f28a01 keeps these entry parameters private.
        const val ENTRY_MS = 180f
        const val ENTRY_DP = 8f
    }
}

/** A replacement may already be drawing its entry on the captured view. */
internal fun releaseBackPreview(target: View, frame: ReverbControlScreenFrame, browser: PhoneBrowserView?) {
    if (target === frame.content) {
        // The frame's cancel also settles onboarding. Both owners must be idle.
        if (!frame.isTransitionRunning) frame.cancelTransition()
    } else if (target === browser) {
        browser.settleBackPreviewIfIdle()
    }
}
