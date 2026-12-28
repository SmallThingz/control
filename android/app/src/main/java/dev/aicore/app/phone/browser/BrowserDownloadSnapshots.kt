package dev.aicore.app.phone.browser

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.IdentityHashMap
import smallthingz.ui.reverb.ReverbBrowserPanelDownloads
import smallthingz.ui.reverb.ReverbDownloadAction
import smallthingz.ui.reverb.ReverbDownloadRow
import smallthingz.ui.reverb.ReverbDownloadState

/** Main-thread lifetime token with no Activity, document or URL reference. */
internal class BrowserDownloadReadmitOwner {
    var retired = false
        private set
    fun retire() { retired = true }
}

/** One explicit recovered-download link selection, consumed only by its
 * originating live browser manager. No URL or Activity is retained here. */
internal sealed interface BrowserDownloadReadmit {
    data object None : BrowserDownloadReadmit
    data object Mismatch : BrowserDownloadReadmit
    data class Admitted(val row: ReverbDownloadRow) : BrowserDownloadReadmit
}

/** Main-thread store for the own service; progress events are already sampled
 * by the worker. There is no historical polling, background observer or URL
 * in the dashboard snapshot. */
internal class BrowserDownloadSnapshotStore(
    private val checkThread: () -> Unit,
    private val now: () -> Long,
    private val postDelayed: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
) {
    private val rows = linkedMapOf<String, ReverbDownloadRow>()
    private data class ReadmitClaim(val id: String, val revision: Long)
    // Main-thread only, like rows. A manager owns at most one claim and a
    // row can belong to at most one manager. Identity avoids proxy equality.
    private val readmissions = IdentityHashMap<BrowserDownloadReadmitOwner, ReadmitClaim>()

    private fun retireReadmitRow(id: String, currentRevision: Long? = null) {
        val claims = readmissions.values.iterator()
        while (claims.hasNext()) {
            val claim = claims.next()
            if (claim.id == id && claim.revision != currentRevision) claims.remove()
        }
    }

    fun armReadmit(owner: BrowserDownloadReadmitOwner, row: ReverbDownloadRow): Boolean {
        checkThread()
        if (owner.retired || rows[row.id] !== row || row.state != ReverbDownloadState.WAITING_LINK) return false
        retireReadmitRow(row.id)
        readmissions[owner] = ReadmitClaim(row.id, row.revision)
        return true
    }

    /** null = host ownership is stale, false = explicit same-owner wrong
     * link, true = exact receipt admission. A foreign/absent owner cannot
     * consume this claim or invoke the host predicate. */
    fun takeReadmit(owner: BrowserDownloadReadmitOwner?, admits: (ReverbDownloadRow) -> Boolean?): BrowserDownloadReadmit {
        checkThread()
        if (owner == null || owner.retired) return BrowserDownloadReadmit.None
        val claim = readmissions.remove(owner) ?: return BrowserDownloadReadmit.None
        val row = rows[claim.id]?.takeIf {
            it.revision == claim.revision && it.state == ReverbDownloadState.WAITING_LINK
        } ?: return BrowserDownloadReadmit.None
        val admitted = admits(row)
        if (owner.retired || rows[row.id] !== row) return BrowserDownloadReadmit.None
        return when (admitted) {
            true -> BrowserDownloadReadmit.Admitted(row)
            false -> BrowserDownloadReadmit.Mismatch
            null -> BrowserDownloadReadmit.None
        }
    }

    fun retireReadmitOwner(owner: BrowserDownloadReadmitOwner) {
        checkThread()
        owner.retire()
        readmissions.remove(owner)
    }

    private val observers = linkedMapOf<Long, (List<ReverbDownloadRow>) -> Unit>()
    private var nextObserver = 0L
    private var lastDelivery = Long.MIN_VALUE
    private var pending = false
    private var deliveryEpoch = 0L
    private val deliver = Runnable {
        checkThread()
        pending = false
        deliverCurrent()
    }

    private fun deliverCurrent() {
        if (observers.isEmpty()) return
        lastDelivery = now()
        val epoch = ++deliveryEpoch
        val snapshot = rows.values.toList()
        // A listener can detach itself or another listener synchronously.
        for ((id, listener) in observers.toList()) {
            if (deliveryEpoch != epoch) break
            if (observers[id] === listener) listener(snapshot)
        }
    }

    private fun publish(immediate: Boolean) {
        if (observers.isEmpty()) return
        val elapsed = if (lastDelivery == Long.MIN_VALUE) Long.MAX_VALUE
            else (now() - lastDelivery).coerceAtLeast(0)
        if (immediate || elapsed >= INTERVAL_MS) {
            if (pending) { remove(deliver); pending = false }
            deliverCurrent()
        } else if (!pending) {
            pending = true
            postDelayed(deliver, INTERVAL_MS - elapsed)
        }
    }

    fun update(next: ReverbDownloadRow): Boolean {
        checkThread()
        val prior = rows[next.id]
        if (prior == null && rows.size >= MAX_ROWS) return false
        if (prior == next) return true
        if (prior != null) {
            if (next.revision < prior.revision) return false
            // State/action changes must advance the host operation epoch.
            // Progress-only events must not regress or change known totals.
            if (next.revision == prior.revision &&
                (next.state != prior.state || next.pauseEligible != prior.pauseEligible ||
                    next.resumeEligible != prior.resumeEligible || next.openEligible != prior.openEligible ||
                    next.name != prior.name || next.bytes < prior.bytes ||
                    (prior.total != null && next.total != prior.total))) return false
        }
        rows[next.id] = next
        val structural = prior == null || next.revision != prior.revision
        if (structural) retireReadmitRow(next.id, next.revision.takeIf { next.state == ReverbDownloadState.WAITING_LINK })
        publish(structural)
        return true
    }

    /** Remove presentation only. The manager must independently prove or
     * discard its exact owned storage receipt before removing a job. */
    fun removeRow(id: String, revision: Long): Boolean {
        checkThread()
        val row = rows[id] ?: return false
        if (row.revision != revision || ReverbDownloadAction.REMOVE !in row.actions()) return false
        rows.remove(id)
        retireReadmitRow(id)
        publish(true)
        return true
    }

    fun admitAction(id: String, revision: Long, action: ReverbDownloadAction): ReverbDownloadRow? {
        checkThread()
        return rows[id]?.takeIf { it.revision == revision && action in it.actions() }
    }

    // Consume the exact revision before calling any external effect. The
    // busy row has no capabilities, including under synchronous observers.
    fun consumeAction(id: String, revision: Long, action: ReverbDownloadAction,
        status: String): ReverbDownloadRow? {
        val old = admitAction(id, revision, action) ?: return null
        if (revision == Long.MAX_VALUE) return null
        val next = old.copy(revision = revision + 1, state = ReverbDownloadState.WORKING,
            statusText = status, pauseEligible = false, resumeEligible = false, openEligible = false)
        if (!update(next)) return null
        // update() synchronously delivers to observers. A newer or replaced
        // row observed during that delivery has retired this exact claim;
        // the caller must not perform the old external effect afterward.
        return next.takeIf { rows[id] === it }
    }

    fun finishRemoval(claim: ReverbDownloadRow): Boolean {
        checkThread()
        if (claim.state != ReverbDownloadState.WORKING || rows[claim.id] !== claim) return false
        rows.remove(claim.id)
        retireReadmitRow(claim.id)
        publish(true)
        return true
    }

    fun current(id: String): ReverbDownloadRow? { checkThread(); return rows[id] }

    fun observe(listener: (List<ReverbDownloadRow>) -> Unit): AutoCloseable {
        checkThread()
        val id = ++nextObserver
        observers[id] = listener
        try { listener(rows.values.toList()) }
        catch (failure: Throwable) { observers.remove(id); throw failure }
        return AutoCloseable {
            checkThread()
            observers.remove(id)
            if (observers.isEmpty() && pending) { remove(deliver); pending = false }
        }
    }

    companion object {
        private const val MAX_ROWS = 64
        private const val INTERVAL_MS = 500L

        fun onMainThread(): BrowserDownloadSnapshotStore {
            val handler = Handler(Looper.getMainLooper())
            return BrowserDownloadSnapshotStore(
                checkThread = { check(Looper.myLooper() == Looper.getMainLooper()) },
                now = SystemClock::elapsedRealtime,
                postDelayed = { job, delay -> handler.postDelayed(job, delay) },
                remove = { job -> handler.removeCallbacks(job) },
            )
        }
    }
}

/** Main-thread recovery admission. Only the exact visible recovery-failure
 * job can start another read-only scan. Ordinary dashboard opens or enqueues
 * cannot retry it or release the capacity reserved for still-unknown receipts. */
internal class BrowserDownloadRecoveryGate {
    class Attempt internal constructor(val retryId: Int?)
    private var attempted = false
    private var active: Attempt? = null
    private var failedId: Int? = null
    var completed = false
        private set

    fun beginInitial(): Attempt? {
        if (attempted) return null
        attempted = true
        return Attempt(null).also { active = it }
    }

    fun canRetry(id: Int): Boolean = !completed && active == null && failedId == id

    fun beginRetry(id: Int): Attempt? = if (!canRetry(id)) null
        else Attempt(id).also { active = it }

    /** A recovery sentinel review starts a rescan, never storage guidance.
     * An ordinary uncertain row remains review-only. */
    fun review(id: Int, retry: (Attempt) -> Unit, guidance: () -> Boolean): Boolean {
        val attempt = beginRetry(id) ?: return guidance()
        retry(attempt)
        return true
    }

    fun isCurrent(attempt: Attempt): Boolean = active === attempt

    fun fail(attempt: Attempt, id: Int?): Boolean {
        if (!isCurrent(attempt) || (attempt.retryId != null && attempt.retryId != id)) return false
        active = null
        failedId = id
        return true
    }

    fun complete(attempt: Attempt): Boolean {
        if (!isCurrent(attempt)) return false
        active = null
        failedId = null
        completed = true
        return true
    }

    fun normalJobLimit(max: Int, reserve: Int): Int = if (completed) max else max - reserve
}

/** A delayed/reentrant storage guidance result must still belong to the
 * visible panel. Retired owners never present a toast. */
internal fun showBrowserDownloadReviewGuidance(ownerAdmits: () -> Boolean, display: () -> Unit) {
    if (ownerAdmits()) display()
}

/** Retire subscription before the shared panel; service and storage remain
 * outside the UI. Every click revalidates current job epoch and capability. */
internal class BrowserDownloadPanelBinding(
    private val panel: ReverbBrowserPanelDownloads,
    private val store: BrowserDownloadSnapshotStore,
    private val ownerAdmits: () -> Boolean,
    onBack: () -> Unit,
    dispatch: (ReverbDownloadRow, ReverbDownloadAction) -> Unit,
) : AutoCloseable {
    private var closed = false
    private var subscription: AutoCloseable? = null
    init {
        setObserved(true)
        panel.onBack = { if (!closed && ownerAdmits()) onBack() }
        panel.onDownloadAction = { id, epoch, action ->
            if (!closed && ownerAdmits()) store.admitAction(id, epoch, action)?.let { dispatch(it, action) }
        }
    }
    fun setObserved(visible: Boolean) {
        if (closed) return
        if (!visible) {
            subscription?.close()
            subscription = null
        } else if (subscription == null) {
            subscription = store.observe { if (!closed) panel.bindRows(it) }
        }
    }
    override fun close() {
        if (closed) return
        setObserved(false)
        closed = true
        panel.close()
    }
}
