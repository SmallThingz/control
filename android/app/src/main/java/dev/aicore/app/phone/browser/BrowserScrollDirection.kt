package dev.aicore.app.phone.browser

/** Consume actual document movement, leaving selection, pinch and horizontal gestures to WebView. */
internal class BrowserScrollDirection(private val slop: Int) {
    private var distance = 0
    fun reset() { distance = 0 }

    fun hidden(y: Int, previous: Int, height: Int, hidden: Boolean): Boolean {
        if (y <= 0) {
            reset()
            return false
        }
        val delta = y - previous
        if (hidden && delta > 0 || !hidden && delta < 0) reset()
        else distance += delta
        if (hidden && distance <= -slop || !hidden && distance >= slop && y >= height) {
            reset()
            return !hidden
        }
        return hidden
    }
}
