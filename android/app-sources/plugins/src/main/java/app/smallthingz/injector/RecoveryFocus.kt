package app.smallthingz.injector

import android.view.ViewTreeObserver

/** Main-thread watch for eligibility changes during one resume. */
internal class RecoveryFocus(private val usable: () -> Boolean, private val dispatch: () -> Unit) :
    ViewTreeObserver.OnWindowFocusChangeListener, ViewTreeObserver.OnPreDrawListener {
    private var resumed = true
    private var eligible = false
    private var pending = false
    private var running = false

    fun sample() {
        if (!resumed) return
        val current = usable()
        if (eligible == current) return
        eligible = current
        pending = current
        dispatchPending()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) = sample()

    override fun onPreDraw(): Boolean {
        sample()
        return true
    }

    fun finished() {
        running = false
        dispatchPending()
    }

    fun pause() {
        resumed = false
        pending = false
    }

    private fun dispatchPending() {
        if (!pending || running) return
        pending = false
        running = true
        dispatch()
    }
}
