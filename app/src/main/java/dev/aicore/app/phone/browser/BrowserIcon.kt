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

internal enum class BrowserSymbol { BACK, FORWARD, REFRESH, TABS, MENU, CLOSE, ADD, SEARCH, LOCK, HISTORY, SITE_SETTINGS, WEB, SHIELD }

internal class BrowserIcon(
    private val symbol: BrowserSymbol,
    private val size: Int,
    tabCount: Int? = null,
) : Drawable() {
    private val tabLabel = tabCount?.let { if (it > 99) "99+" else it.toString() }
    private val counter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = if (tabLabel.orEmpty().length > 2) 6.8f else 8f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }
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

    private val shield = Path().apply {
        moveTo(12f, 3.5f)
        lineTo(19.5f, 6.5f)
        lineTo(19.5f, 11.5f)
        quadTo(19.5f, 17f, 12f, 21f)
        quadTo(4.5f, 17f, 4.5f, 11.5f)
        lineTo(4.5f, 6.5f)
        close()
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
                tabLabel?.let {
                    counter.color = stroke.color
                    counter.colorFilter = stroke.colorFilter
                    canvas.drawText(it, 10.5f, 16.3f, counter)
                }
            }
            BrowserSymbol.MENU -> {
                canvas.drawCircle(12f, 5f, 0.8f, stroke)
                canvas.drawCircle(12f, 12f, 0.8f, stroke)
                canvas.drawCircle(12f, 19f, 0.8f, stroke)
            }
            BrowserSymbol.ADD -> {
                canvas.drawLine(5f, 12f, 19f, 12f, stroke)
                canvas.drawLine(12f, 5f, 12f, 19f, stroke)
            }
            BrowserSymbol.SEARCH -> {
                canvas.drawCircle(10.5f, 10.5f, 5.5f, stroke)
                canvas.drawLine(14.5f, 14.5f, 20f, 20f, stroke)
            }
            BrowserSymbol.LOCK -> {
                canvas.drawRoundRect(6f, 10f, 18f, 20f, 2f, 2f, stroke)
                canvas.drawArc(8.5f, 4f, 15.5f, 11f, 180f, 180f, false, stroke)
                canvas.drawLine(8.5f, 7.5f, 8.5f, 10f, stroke)
                canvas.drawLine(15.5f, 7.5f, 15.5f, 10f, stroke)
                canvas.drawLine(12f, 14f, 12f, 16f, stroke)
            }
            BrowserSymbol.HISTORY -> {
                canvas.drawArc(4f, 4f, 20f, 20f, -182f, 305f, false, stroke)
                canvas.drawLine(4f, 7f, 4f, 12f, stroke)
                canvas.drawLine(4f, 12f, 9f, 12f, stroke)
                canvas.drawLine(12f, 8f, 12f, 12f, stroke)
                canvas.drawLine(12f, 12f, 15f, 14f, stroke)
            }
            BrowserSymbol.SITE_SETTINGS -> {
                for (y in listOf(6f, 12f, 18f)) canvas.drawLine(4f, y, 20f, y, stroke)
                canvas.drawLine(9f, 4f, 9f, 8f, stroke)
                canvas.drawLine(15f, 10f, 15f, 14f, stroke)
                canvas.drawLine(10f, 16f, 10f, 20f, stroke)
            }
            BrowserSymbol.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, stroke)
                canvas.drawLine(18f, 6f, 6f, 18f, stroke)
            }
            BrowserSymbol.WEB -> {
                canvas.drawCircle(12f, 12f, 8.5f, stroke)
                canvas.drawOval(8.5f, 3.5f, 15.5f, 20.5f, stroke)
                canvas.drawLine(3.5f, 12f, 20.5f, 12f, stroke)
            }
            BrowserSymbol.SHIELD -> {
                canvas.drawPath(shield, stroke)
                canvas.drawLine(9f, 12f, 11f, 14f, stroke)
                canvas.drawLine(11f, 14f, 15f, 10f, stroke)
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
