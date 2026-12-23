package app.smallthingz.injector

/** A destination offset takes precedence until its newest layout has applied it. */
internal class PluginDetailScroll {
    data class Restore(val revision: Long, val offset: Int, val contentReady: Boolean)

    private var revision = 0L
    private var requested: Int? = null

    fun request(offset: Int) {
        requested = offset
        revision++
    }

    fun savedOffset(current: Int, restored: Int): Int = requested ?: maxOf(current, restored)

    fun capture(current: Int, restored: Int, contentReady: Boolean = true): Restore {
        val offset = savedOffset(current, restored)
        // A loading/error placeholder cannot consume the destination's saved position.
        if (!contentReady) requested = offset
        return Restore(++revision, offset, contentReady)
    }

    fun restore(position: Restore, apply: (Int) -> Unit) {
        if (position.revision != revision || !position.contentReady) return
        requested = null
        apply(position.offset)
    }
}
