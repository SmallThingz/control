package dev.aicore.app.phone.browser

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.Window
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Hosts the WebView renderer's custom view inside the existing browser window. */
internal class BrowserFullscreen(
    private val container: FrameLayout,
    private val onPresentationChanged: () -> Unit,
) {
    private val layer = FrameLayout(container.context).apply {
        setBackgroundColor(Color.BLACK)
        isClickable = true
        isFocusableInTouchMode = true
    }
    private var restorePresentation: (() -> Unit)? = null
    private val session = BrowserFullscreenSession<WebView> {
        layer.removeAllViews()
        container.removeView(layer)
        val restore = restorePresentation
        restorePresentation = null
        restore?.invoke()
        onPresentationChanged()
    }

    val isShowing: Boolean get() = session.isShowing

    fun show(web: WebView, view: View, callback: WebChromeClient.CustomViewCallback, admitted: Boolean) {
        val window = (container.context as? Activity)?.window
        val exit = {
            try {
                callback.onCustomViewHidden()
            } catch (_: RuntimeException) {
                // The renderer may already have been torn down.
            }
        }
        if (window == null) {
            exit()
            return
        }
        if (!session.show(web, admitted && view.parent == null, exit)) return

        val accessibility = web.importantForAccessibility
        var restoreBars: (() -> Unit)? = null
        restorePresentation = {
            web.importantForAccessibility = accessibility
            restoreBars?.invoke()
        }
        try {
            layer.addView(view, FrameLayout.LayoutParams(-1, -1))
            web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            container.addView(layer, FrameLayout.LayoutParams(-1, -1))
            if (!session.isShowing) return
            restoreBars = hideBars(window)
            onPresentationChanged()
            if (!view.requestFocus()) layer.requestFocus()
        } catch (_: IllegalStateException) {
            dismiss(web)
        }
    }

    fun navigationStarted(web: WebView, sameDocument: Boolean) = session.navigationStarted(web, sameDocument)

    fun dismiss(web: WebView? = null, requestExit: Boolean = true): Boolean = session.dismiss(web, requestExit)

    private fun hideBars(window: Window): () -> Unit {
        val decor = window.decorView
        val controller = WindowCompat.getInsetsController(window, decor)
        val insets = ViewCompat.getRootWindowInsets(decor)
        val status = WindowInsetsCompat.Type.statusBars()
        val navigation = WindowInsetsCompat.Type.navigationBars()
        val bars = status or navigation
        val visibleStatus = if (insets?.isVisible(status) != false) status else 0
        val visibleNavigation = if (insets?.isVisible(navigation) != false) navigation else 0
        val visible = visibleStatus or visibleNavigation
        val previouslyHidden = bars and visible.inv()
        val previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
        return {
            controller.systemBarsBehavior = previousBehavior
            if (visible != 0) controller.show(visible)
            if (previouslyHidden != 0) controller.hide(previouslyHidden)
        }
    }
}
