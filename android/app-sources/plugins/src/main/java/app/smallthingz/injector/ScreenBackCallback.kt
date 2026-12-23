package app.smallthingz.injector

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback

/** A local page handler forwards root previews without bypassing its existing commit work. */
internal class ScreenBackCallback(
    private val exitsScreen: () -> Boolean,
    private val begin: () -> Unit,
    private val progress: (Float) -> Unit,
    private val cancel: () -> Unit,
    private val commit: () -> Unit,
    private val beginInternal: () -> Unit = {},
    private val progressInternal: (Float) -> Unit = {},
    private val cancelInternal: () -> Unit = {},
    private val canStart: () -> Boolean = { true },
    private val captureInternalOwner: () -> ((Boolean) -> Boolean)? = { null },
    private val onPlatformDispatch: (ScreenBackCallback) -> Unit = {},
) : OnBackPressedCallback(true) {
    private enum class Gesture { IDLE, SCREEN, INTERNAL, RETIRED }
    private var gesture = Gesture.IDLE
    private var internalOwner: ((Boolean) -> Boolean)? = null

    /** The host settles its own presentation when focus, lifecycle, or viewport ownership changes. */
    fun retireGesture() {
        internalOwner = null
        if (gesture != Gesture.IDLE) gesture = Gesture.RETIRED
    }

    fun inputCancelled() {
        if (gesture == Gesture.RETIRED) gesture = Gesture.IDLE
    }

    override fun handleOnBackStarted(backEvent: BackEventCompat) {
        handleOnBackCancelled()
        onPlatformDispatch(this)
        gesture = when {
            !canStart() -> Gesture.RETIRED
            exitsScreen() -> Gesture.SCREEN
            else -> Gesture.INTERNAL
        }
        when (gesture) {
            Gesture.SCREEN -> begin()
            Gesture.INTERNAL -> {
                beginInternal()
                if (gesture == Gesture.INTERNAL) internalOwner = captureInternalOwner()
            }
            else -> Unit
        }
    }

    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
        when (gesture) {
            Gesture.SCREEN -> progress(backEvent.progress)
            Gesture.INTERNAL -> if (internalOwner?.invoke(false) != false) progressInternal(backEvent.progress) else retireGesture()
            else -> Unit
        }
    }

    override fun handleOnBackCancelled() {
        val previous = gesture
        val owner = internalOwner
        gesture = Gesture.IDLE
        internalOwner = null
        when (previous) {
            Gesture.SCREEN -> cancel()
            Gesture.INTERNAL -> if (owner?.invoke(false) != false) cancelInternal()
            else -> Unit
        }
    }

    override fun handleOnBackPressed() {
        onPlatformDispatch(this)
        val previous = gesture
        gesture = Gesture.IDLE
        val owner = internalOwner
        internalOwner = null
        if (previous == Gesture.RETIRED) return
        if (previous == Gesture.INTERNAL && owner?.invoke(true) == false) return
        // A live editor can change the meaning of Back while the same gesture is in flight.
        if (previous == Gesture.SCREEN && !exitsScreen()) cancel()
        if (previous == Gesture.INTERNAL && exitsScreen()) cancelInternal()
        commit()
    }
}
