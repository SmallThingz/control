package app.smallthingz.injector

/** Coalesce passive UI observations, never user actions or permission requests. Main thread only. */
internal class CoalescedUiRefresh(
    private val post: (Runnable) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val refresh: () -> Unit,
) {
    private var pending: Runnable? = null

    fun request() {
        if (pending != null) return
        val next = object : Runnable {
            override fun run() {
                if (pending !== this) return
                pending = null
                refresh()
            }
        }
        pending = next
        post(next)
    }

    fun cancel() {
        val old = pending
        pending = null
        old?.let(remove)
    }
}
