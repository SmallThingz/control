package dev.aicore.app.phone.crossapp

import android.content.Context
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSurface
import smallthingz.ui.components.NativeSurfaceStyle

/** The separate review window owns keyboard input while showing only its panel bounds. */
internal class CrossAppReviewPanel(private val context: Context) : AutoCloseable {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private var buttons = emptyList<NativeMaterialButtonView>()

    fun show(selection: CrossAppSelection, disclosure: String, allow: () -> Unit, deny: () -> Unit, stop: () -> Unit): Boolean {
        close()
        val manager = windows ?: return false
        val style = PhoneStyle(context)
        val palette = style.componentPalette
        val padding = style.dp(12)
        val metrics = context.resources.displayMetrics
        val width = minOf(style.dp(420), metrics.widthPixels - padding * 2)
        if (width <= 0) return false
        val allowButton = style.button("Allow once", primary = true, action = allow).apply { filterTouchesWhenObscured = true }
        val denyButton = style.button("Deny", action = deny)
        val stopButton = style.button("Stop session", action = stop)
        val actions = listOf(allowButton, denyButton, stopButton)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(style.text(context.getString(R.string.app_name), heading = true))
            addView(style.text("${selection.label}\n${selection.packageName}", secondary = true))
            addView(style.text(disclosure).apply { setPadding(0, padding, 0, padding) })
            addView(allowButton, LinearLayout.LayoutParams(-1, -2))
            addView(style.actionPair(denyButton, stopButton), LinearLayout.LayoutParams(-1, -2))
        }
        val panel = object : NativeSurface(context, NativeSurfaceStyle(palette.raised, outlineColor = palette.outline, elevationDp = 8f)) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) deny()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isFocusableInTouchMode = true
            ViewCompat.setAccessibilityPaneTitle(this, windowTitle)
            addView(ReviewScroll(context, (metrics.heightPixels - padding * 2).coerceAtLeast(1)).apply { addView(content) },
                FrameLayout.LayoutParams(-1, -2))
        }
        val params = WindowManager.LayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = padding
            title = windowTitle
        }
        return runCatching { manager.addView(panel, params) }.isSuccess.also { shown ->
            if (shown) { view = panel; buttons = actions; panel.requestFocus() }
            else actions.forEach { it.close() }
        }
    }

    override fun close() {
        val panel = view ?: return
        view = null
        runCatching { windows?.removeViewImmediate(panel) }
        val former = buttons
        buttons = emptyList()
        former.forEach { it.close() }
    }

    private class ReviewScroll(context: Context, private val limit: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val size = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) limit
                else minOf(limit, MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST))
        }
    }

    companion object { const val windowTitle = "control approval" }
}
