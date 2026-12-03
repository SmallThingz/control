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
) : OnBackPressedCallback(true) {
    private var previewingScreen = false
    private var previewingInternal = false

    override fun handleOnBackStarted(backEvent: BackEventCompat) {
        if (previewingScreen) cancel()
        if (previewingInternal) cancelInternal()
        previewingScreen = exitsScreen()
        previewingInternal = !previewingScreen
        if (previewingScreen) begin() else beginInternal()
    }

    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
        if (previewingScreen) progress(backEvent.progress)
        if (previewingInternal) progressInternal(backEvent.progress)
    }

    override fun handleOnBackCancelled() {
        if (previewingScreen) cancel()
        if (previewingInternal) cancelInternal()
        previewingScreen = false
        previewingInternal = false
    }

    override fun handleOnBackPressed() {
        // A model/editor route may have changed while the gesture was in flight.
        if (previewingScreen && !exitsScreen()) cancel()
        if (previewingInternal && exitsScreen()) cancelInternal()
        previewingScreen = false
        previewingInternal = false
        commit()
    }
}
