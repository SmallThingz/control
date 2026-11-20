package dev.aicore.app.phone.browser

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View

internal enum class BrowserSymbol { BACK, FORWARD, REFRESH, TABS, MENU, CLOSE }

internal class BrowserIcon(private val symbol: BrowserSymbol, private val size: Int) : Drawable() {
    private var tints: ColorStateList? = null
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val tabBehind = Path().apply {
        moveTo(8f, 4f)
        lineTo(18f, 4f)
        quadTo(20f, 4f, 20f, 6f)
        lineTo(20f, 16f)
    }

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        when (symbol) {
            BrowserSymbol.BACK, BrowserSymbol.FORWARD -> {
                if ((symbol == BrowserSymbol.FORWARD) != (layoutDirection == View.LAYOUT_DIRECTION_RTL)) canvas.scale(-1f, 1f, 12f, 12f)
                canvas.drawLine(4f, 12f, 20f, 12f, stroke)
                canvas.drawLine(4f, 12f, 11f, 5f, stroke)
                canvas.drawLine(4f, 12f, 11f, 19f, stroke)
            }
            BrowserSymbol.REFRESH -> {
                canvas.drawArc(4f, 4f, 20f, 20f, -42f, -292f, false, stroke)
                canvas.drawLine(20f, 4f, 20f, 11f, stroke)
                canvas.drawLine(20f, 11f, 13f, 11f, stroke)
            }
            BrowserSymbol.TABS -> {
                canvas.drawRoundRect(4f, 7f, 17f, 20f, 2f, 2f, stroke)
                canvas.drawPath(tabBehind, stroke)
            }
            BrowserSymbol.MENU -> {
                for (y in listOf(5f, 12f, 19f)) canvas.drawCircle(12f, y, 0.8f, stroke)
            }
            BrowserSymbol.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, stroke)
                canvas.drawLine(18f, 6f, 6f, 18f, stroke)
            }
        }
        canvas.restore()
    }

    override fun onLayoutDirectionChanged(layoutDirection: Int): Boolean = true
    override fun isStateful(): Boolean = tints?.isStateful == true
    override fun setTintList(tint: ColorStateList?) { tints = tint; onStateChange(state) }
    override fun onStateChange(state: IntArray): Boolean {
        val color = tints?.getColorForState(state, Color.WHITE) ?: Color.WHITE
        if (stroke.color == color) return false
        stroke.color = color
        invalidateSelf()
        return true
    }
    override fun getIntrinsicWidth(): Int = size
    override fun getIntrinsicHeight(): Int = size
    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { stroke.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Drawable opacity is always translucent")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
