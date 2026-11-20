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

internal enum class BrowserSymbol { BACK, SHIELD, SHIELD_ON, TABS, MENU, CLOSE }

internal class BrowserIcon(private val symbol: BrowserSymbol, private val size: Int) : Drawable() {
    private var tints: ColorStateList? = null
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val shield = Path().apply {
        moveTo(12f, 3f)
        lineTo(19f, 6f)
        lineTo(19f, 12f)
        cubicTo(19f, 16f, 16f, 19f, 12f, 21f)
        cubicTo(8f, 19f, 5f, 16f, 5f, 12f)
        lineTo(5f, 6f)
        close()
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
            BrowserSymbol.BACK -> {
                if (layoutDirection == View.LAYOUT_DIRECTION_RTL) canvas.scale(-1f, 1f, 12f, 12f)
                canvas.drawLine(4f, 12f, 20f, 12f, stroke)
                canvas.drawLine(4f, 12f, 11f, 5f, stroke)
                canvas.drawLine(4f, 12f, 11f, 19f, stroke)
            }
            BrowserSymbol.SHIELD, BrowserSymbol.SHIELD_ON -> {
                canvas.drawPath(shield, stroke)
                if (symbol == BrowserSymbol.SHIELD_ON) {
                    canvas.drawLine(8.5f, 12f, 11f, 14.5f, stroke)
                    canvas.drawLine(11f, 14.5f, 15.5f, 10f, stroke)
                } else {
                    canvas.drawLine(9f, 12f, 15f, 12f, stroke)
                }
            }
            BrowserSymbol.TABS -> {
                canvas.drawRoundRect(4f, 7f, 17f, 20f, 2f, 2f, stroke)
                canvas.drawPath(tabBehind, stroke)
            }
            BrowserSymbol.MENU -> {
                canvas.drawCircle(5f, 12f, 0.8f, stroke)
                canvas.drawCircle(12f, 12f, 0.8f, stroke)
                canvas.drawCircle(19f, 12f, 0.8f, stroke)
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
