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


// Use elapsed realtime, not a new delay after recreation. This is a
// process-memory-only notice deadline; a dismissed/expired notice has none.
internal fun browserTabUndoDeadline(now: Long, timeoutMillis: Long): Long? =
    if (now < 0 || timeoutMillis <= 0 || timeoutMillis > Long.MAX_VALUE - now) null else now + timeoutMillis

internal fun browserTabUndoRemaining(deadline: Long?, now: Long): Long? =
    deadline?.takeIf { now >= 0 && it > now }?.let { it - now }
