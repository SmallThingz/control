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
import smallthingz.ui.reverb.onboarding.ReverbOnboardingScreenHost
import kotlin.math.roundToLong
import kotlin.math.sqrt

/** A Back decision has an owner even when its route guard leaves the presentation stationary. */
internal data class PhoneBackTarget(val owner: View, val key: Any, val preview: View? = owner)

/** Seeks the pinned NativeScreenTransition entry backwards. A registration owns at most one commit. */
@RequiresApi(34)
internal class PhonePredictiveBack @JvmOverloads constructor(
    private val resolveTarget: () -> PhoneBackTarget?,
    private val cancelEntry: (View) -> Unit,
    private val releaseTarget: (View) -> Unit,
    private val invokeBack: () -> Unit,
    private val renew: () -> Unit,
    private val isCurrent: (PhonePredictiveBack) -> Boolean = { true },
    private val blockInput: (View) -> AutoCloseable? = { null },
    private val captureCommitValidator: (PhoneBackTarget) -> (() -> Boolean)? = { null },
) : OnBackAnimationCallback {
    private val curve = DecelerateInterpolator()
    private val detach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit

        override fun onViewDetachedFromWindow(view: View) {
            if (captured?.let { it.owner === view || it.preview === view } == true) {
                retireAndRenew()
            }
        }
    }
    private var captured: PhoneBackTarget? = null
    private var commitValidator: (() -> Boolean)? = null
    private var moving: View? = null
    private var inputBlock: AutoCloseable? = null
    private var returning: ValueAnimator? = null
    private var startTime = 1f
    private var entryTime = 1f
    private var started = false
    private var cancelled = false
    private var retired = false

    override fun onBackStarted(backEvent: BackEvent) {
        if (retired || started || !isCurrent(this)) return
        if (returning != null && !matchesTarget()) return
        val target = resolveTarget()
        watchTarget(target)
        started = true
        cancelled = false
        if (!matchesTarget()) return
        commitValidator = target?.let(captureCommitValidator)
        val view = target?.preview
        if (view == null || !canAnimate(view)) {
            releaseMotion()
            return
        }
        // Rebase from the current pose, including when this swipe interrupts a cancel return.
        val alpha = view.alpha.coerceIn(0f, 1f)
        stopReturning()
        if (moving !== view) {
            cancelEntry(view)
            if (!started || !matchesTarget()) return
            moving = view
            val block = blockInput(view)
            if (!started || !matchesTarget() || moving !== view) {
                block?.close()
                return
            }
            inputBlock = block
            if (!canAnimate(view)) {
                releaseMotion()
                return
            }
        }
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
        commitValidator = null
        val view = moving
        if (view == null || !canAnimate(view) || entryTime >= 1f) {
            retireAndRenew()
            return
        }
        val motion = ValueAnimator.ofFloat(entryTime, 1f)
        returning = motion
        motion.duration = ((1f - entryTime) * ENTRY_MS).roundToLong().coerceAtLeast(1L)
        motion.interpolator = LinearInterpolator()
        motion.addUpdateListener {
            if (returning !== motion || !matchesTarget()) return@addUpdateListener
            if (canAnimate(view)) seek(it.animatedValue as Float) else retireAndRenew()
        }
        motion.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (returning !== motion) return
                retireAndRenew()
            }
        })
        motion.start()
    }

    override fun onBackInvoked() {
        if (retired || cancelled) return
        if (!isCurrent(this)) {
            invalidate()
            return
        }
        val target = if (started) captured else resolveTarget()
        val validateCommit = commitValidator
        // Releasing presentation can synchronously run view callbacks. Check ownership afterwards.
        invalidate()
        if (!isCurrent(this)) return
        if (target != null && isResolved(target) && validateCommit?.invoke() != false) invokeBack()
        else renew()
    }

    /** Call before another route or window takes this surface, including during cancel settlement. */
    fun invalidate() {
        retired = true
        started = false
        watchTarget(null)
        commitValidator = null
        releaseMotion()
    }

    fun recheckTarget() {
        if (retired || (!started && returning == null) || !matchesTarget()) return
        val view = moving ?: return
        if (!canAnimate(view)) {
            if (returning != null) retireAndRenew() else releaseMotion()
        }
    }

    private fun matchesTarget(): Boolean {
        if (!retired && isCurrent(this) && captured?.let(::isResolved) == true) return true
        retireAndRenew()
        return false
    }

    private fun isResolved(target: PhoneBackTarget): Boolean = target.owner.isAttachedToWindow &&
        target.preview?.isAttachedToWindow != false && target == resolveTarget()

    private fun retireAndRenew() {
        if (retired) return
        invalidate()
        if (isCurrent(this)) renew()
    }

    private fun watchTarget(target: PhoneBackTarget?) {
        if (target == captured) return
        captured?.let {
            it.owner.removeOnAttachStateChangeListener(detach)
            if (it.preview !== it.owner) it.preview?.removeOnAttachStateChangeListener(detach)
        }
        captured = target
        target?.let {
            it.owner.addOnAttachStateChangeListener(detach)
            if (it.preview !== it.owner) it.preview?.addOnAttachStateChangeListener(detach)
        }
    }

    private fun seek(time: Float) {
        val view = moving ?: return
        entryTime = time
        val alpha = curve.getInterpolation(time)
        view.alpha = alpha
        view.translationY = (1f - alpha) * ENTRY_DP * view.resources.displayMetrics.density
    }

    private fun stopReturning() {
        val animator = returning
        returning = null
        animator?.cancel()
    }

    private fun releaseMotion() {
        stopReturning()
        val view = moving
        val block = inputBlock
        moving = null
        inputBlock = null
        try { view?.let(releaseTarget) } finally { block?.close() }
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
    } else {
        val host = onboardingHostFor(target)
        if (host != null && !host.isTransitionRunning) host.cancelTransition()
    }
}

internal fun onboardingHostFor(page: View): ReverbOnboardingScreenHost? =
    (page.parent as? ReverbOnboardingScreenHost)?.takeIf { it.pageArea === page }
