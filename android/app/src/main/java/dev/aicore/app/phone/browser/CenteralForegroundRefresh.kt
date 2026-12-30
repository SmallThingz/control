package dev.aicore.app.phone.browser

/** One foreground-only delayed refresh. The ticket can be checked by the
 * serial worker before starting a queued operation; a paused/replaced owner
 * cannot dispatch a new refresh from a stale callback. */
internal class CenteralForegroundRefresh(
    private val post: (Runnable, Long)->Unit,
    private val remove: (Runnable)->Unit,
    private val intervalMs: Long = 5 * 60 * 1000L,
) {
    @Volatile private var active=false
    @Volatile private var epoch=0L
    private var eligible: ()->Boolean = { false }
    private var refresh: ()->Unit = {}
    private var pending: Runnable?=null

    fun resume(eligible: ()->Boolean, refresh: ()->Unit) {
        if(!active){epoch++;active=true}
        this.eligible=eligible
        this.refresh=refresh
        reconcile()
    }

    fun pause() {
        if(active){active=false;epoch++}
        cancelPending()
        eligible={false};refresh={}
    }

    fun ticket(): Long? = epoch.takeIf { active && eligible() }
    fun current(ticket: Long): Boolean = active && epoch==ticket

    enum class Completion { IGNORE, HANDOFF, UNAVAILABLE, ACCEPT, ACCEPT_AND_REFRESH }

    /** The original failed worker preflight is not an authorization or a
     * retry event. Only a real different eligible foreground owner gets an
     * immediate handoff. A successful first-seed may request its own follow-up. */
    fun completion(original: Long, observed: Boolean, firstSeedFollowUp: Boolean): Completion {
        if (!current(original)) return if (ticket()?.let { it != original } == true)
            Completion.HANDOFF else Completion.IGNORE
        if (!observed) return Completion.UNAVAILABLE
        return if (firstSeedFollowUp) Completion.ACCEPT_AND_REFRESH else Completion.ACCEPT
    }

    private fun cancelPending() {
        val retired=pending
        pending=null
        if(retired!=null)remove(retired)
    }

    /** Main-thread lifecycle/setting change. No accumulating alarms, no
     * background scheduling, and no additional timer while a refresh runs. */
    fun reconcile() {
        if(!active || !eligible()){cancelPending();return}
        if(pending!=null)return
        val owner=epoch
        val task=object:Runnable {
            override fun run() {
                if(pending!==this)return
                pending=null
                if(!current(owner)||!eligible())return
                try { refresh() } finally { reconcile() }
            }
        }
        pending=task
        post(task,intervalMs)
    }
}
