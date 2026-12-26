package dev.aicore.app.phone.browser

/**
 * The notice is anchored to the outer content host, which does not consume the browser's
 * bottom safe inset. The measured overview clearance already includes it. In the normal
 * browser, only the visible part of a bottom toolbar obstructs the notice; its signed
 * margin moves that part out of the viewport during scroll-hide animation.
 */
internal fun browserTabUndoBottomObstruction(
    safeBottom: Int,
    overviewClearance: Int?,
    toolbarAtBottom: Boolean,
    toolbarVisible: Boolean,
    toolbarHeight: Int,
    toolbarBottomMargin: Int,
): Int {
    val inset = safeBottom.coerceAtLeast(0)
    if (overviewClearance != null) return maxOf(inset, overviewClearance)
    if (!toolbarAtBottom || !toolbarVisible) return inset
    val height = toolbarHeight.coerceAtLeast(0)
    val visibleHeight = height + toolbarBottomMargin.coerceIn(-height, 0)
    return (inset.toLong() + visibleHeight).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
