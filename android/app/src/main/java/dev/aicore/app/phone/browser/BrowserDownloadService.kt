package dev.aicore.app.phone.browser

import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.security.NetworkSecurityPolicy
import android.webkit.CookieManager
import dev.aicore.app.R
import dev.aicore.app.phone.newIdleSerialWorker
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import smallthingz.ui.reverb.ReverbDownloadAction
import smallthingz.ui.reverb.ReverbDownloadRow
import smallthingz.ui.reverb.ReverbDownloadState
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal class BrowserDownloadService : Service() {
    internal class Download(
        val id: Int,
        val request: BrowserDownloadRequest,
        val failure: BrowserDownloadFailureDelivery<*, *>,
        val directory: Uri?,
        val receipt: BrowserPartialReceipt? = null,
    ) {
        val cancellation = BrowserDownloadCancellation()
        // Worker-owned durable receipt admission, independent of when the
        // main-thread dashboard receives its pause capability update.
        private val partialAdmitted = AtomicBoolean(receipt != null)
        fun markPartialAdmitted() { partialAdmitted.set(true) }
        val notificationNonce = java.util.UUID.randomUUID().toString()
        private var detached = false // Main thread, like the service queue.

        fun detach(retainPartial: Boolean = false): Boolean {
            detached = true
            // The admission read is the retirement decision point. Explicit
            // cancel/commit already won cannot be changed into a pause.
            if (retainPartial && partialAdmitted.get()) cancellation.pause()
            return cancellation.cancel()
        }

        fun interruptForTimeout(retainPartial: Boolean = false): Int? = when {
            detach(retainPartial) -> R.string.browser_download_background_timeout
            cancellation.cancelled -> R.string.browser_download_cancelled
            else -> null // Publication owns the outcome.
        }

        /** No worker exists, so only a fresh cancelled attempt can be retired
         * without cleanup. A previously durable receipt stays owned. */
        fun failBeforeWorker(settle: (BrowserPartialResult) -> Unit, startError: () -> String) {
            val result = browserQueuedRetirementSettlement(receipt, cancellation.cancelled)
            settle(result)
            if (result.state != BrowserPartialState.CANCELLED) failure.report(startError())
        }

        fun finish(result: Int, report: () -> Unit, advance: () -> Unit) {
            // A detached worker can still finish publication or discover a failed discard.
            if (!detached || !cancellation.cancelled || result == R.string.browser_download_cleanup_error) report()
            if (!detached) advance()
        }
    }

    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var running: Download? = null
    private var latestStartId = 0
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createDownloadChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        val action = intent?.action.orEmpty()
        if (action.startsWith("$BROWSER_DOWNLOAD_CANCEL_ACTION:")) {
            val id = intent?.getIntExtra(DOWNLOAD_ID, -1) ?: -1
            val revision = intent?.getLongExtra(DOWNLOAD_REVISION, -1) ?: -1
            val attempt = running
            if (attempt != null) {
                val currentRevision = browserDownloadNotificationCancelRevision(
                    action, id, revision, attempt.id, attempt.notificationNonce,
                    snapshots.current(id.toString()),
                    ownsActiveAttempt = active === attempt && jobs[attempt.id]?.attempt === attempt &&
                        !attempt.cancellation.cancelled && !attempt.cancellation.paused,
                )
                if (currentRevision != null)
                    dispatch(applicationContext, id.toString(), currentRevision, ReverbDownloadAction.CANCEL)
            }
        }
        startNext()
        return START_NOT_STICKY
    }

    private fun startNext() {
        if (running != null) return
        val next = waiting.removeFirstOrNull()
        if (next == null) {
            if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
            stopSelfResult(latestStartId)
            return
        }
        running = next
        active = next
        // A sole queued cancellation may precede the admitted Android
        // foreground-service delivery. Promote that exact cancelled attempt,
        // retaining its non-actionable WORKING epoch until terminal cleanup.
        if (!next.cancellation.cancelled) jobs[next.id]?.let { change(this, it, ReverbDownloadState.ACTIVE,
            bytes = next.receipt?.committed ?: 0, total = next.receipt?.total,
            pause = next.receipt != null) }
        try {
            val notification = progressNotification(next, BrowserDownloadNotificationProgress.initial(next.receipt))
            if (foreground) {
                notifications.notify(PROGRESS_NOTIFICATION, notification)
            } else {
                startForeground(PROGRESS_NOTIFICATION, notification)
                foreground = true
            }
        } catch (_: Exception) {
            val failed = listOf(next) + waiting
            waiting.clear()
            running = null
            active = null
            failed.forEach { settleStartFailure(this, it) }
            stopSelfResult(latestStartId)
            return
        }
        worker.execute { transfer(next) }
    }

    private fun transfer(download: Download) {
        val context = applicationContext
        var destination: BrowserAndroidDownloadDestination? = null
        var updatedAt = Long.MIN_VALUE
        var lastCopied = download.receipt?.committed ?: 0L
        var lastTotal = download.receipt?.total ?: -1L
        var partial: BrowserPartialResult? = null
        val failure = runCatching {
            val transfer = engine()
            val target: (String) -> BrowserDownloadDestination = { mime ->
                val name = download.request.name
                val directory = download.directory
                val selected = if (directory == null) BrowserAndroidDownloadDestination.downloads(context, name, mime)
                    else BrowserAndroidDownloadDestination.inDirectory(context, directory, name, mime)
                selected.also { destination = it }
            }
            val progress: (Long, Long) -> Unit = progress@{ copied, total ->
                lastCopied = copied
                lastTotal = total
                val now = SystemClock.elapsedRealtime()
                if (updatedAt != Long.MIN_VALUE && now - updatedAt < PROGRESS_INTERVAL_MS) return@progress
                updatedAt = now
                main.post {
                    if (running === download && !download.cancellation.cancelled && !download.cancellation.paused) {
                        jobs[download.id]?.let { job ->
                            progressRow(context, job, copied, total)
                        }
                        notifications.notify(PROGRESS_NOTIFICATION, progressNotification(download, BrowserDownloadNotificationProgress(copied, total)))
                    }
                }
            }
            val receipt = download.receipt
            if (download.cancellation.cancelled) {
                // Foreground promotion is mandatory, not network transfer.
                // An already-cancelled new job never opens a connection or
                // creates a destination. A resumed job discards only its exact
                // already-owned pending receipt.
                partial = if (receipt == null) BrowserPartialResult(BrowserPartialState.CANCELLED, null)
                else transfer.discardPartial(receipt, BrowserMediaStorePartial.reopen(context, receipt),
                    BrowserPartialReceiptStore(context))
                return@runCatching
            }
            if (receipt != null) {
                val journal = BrowserPartialReceiptStore(context)
                partial = transfer.resume(download.request, receipt, download.cancellation,
                    BrowserMediaStorePartial.reopen(context, receipt), journal, progress)
            } else if (download.directory == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                partial = transfer.startPartial(download.request, download.cancellation,
                    { job, name, mime, total -> BrowserMediaStorePartial.create(context, job, name, mime, total) },
                    BrowserPartialReceiptStore(context), ordinaryTarget = target,
                    onPartialAdmitted = {
                        // The exact receipt is durably journaled by startPartial
                        // before this callback; publish admission before UI work.
                        download.markPartialAdmitted()
                        main.post {
                            if (running === download && !download.cancellation.cancelled && !download.cancellation.paused)
                                jobs[download.id]?.let { job ->
                                    val row = snapshots.current(job.id.toString())
                                    if (row?.state == ReverbDownloadState.ACTIVE)
                                        change(context, job, ReverbDownloadState.ACTIVE, row.bytes, row.total, pause = true)
                                }
                        }
                    }, progress = progress)
            } else transfer.copy(download.request, download.cancellation, target, progress)
        }.exceptionOrNull()
        val outcome = partial ?: BrowserPartialResult(
            when {
                failure == null -> BrowserPartialState.COMPLETE
                failure is BrowserPartialStorageUncertain ||
                    failure is BrowserDownloadFailure && failure.reason == BrowserDownloadFailure.Reason.CLEANUP ->
                    BrowserPartialState.STORAGE_UNCERTAIN
                download.cancellation.cancelled -> BrowserPartialState.CANCELLED
                else -> BrowserPartialState.RESTART_ONLY
            }, download.receipt)
        val result = when (outcome.state) {
            BrowserPartialState.COMPLETE -> R.string.browser_download_saved
            BrowserPartialState.CANCELLED -> R.string.browser_download_cancelled
            BrowserPartialState.STORAGE_UNCERTAIN -> R.string.browser_download_cleanup_error
            BrowserPartialState.PAUSED -> R.string.browser_download_paused
            BrowserPartialState.INTERRUPTED -> R.string.browser_download_interrupted
            BrowserPartialState.RESTART_REQUIRED, BrowserPartialState.RESTART_ONLY ->
                failure?.let(::downloadErrorMessage) ?: R.string.browser_download_restart_required
            BrowserPartialState.BUSY -> R.string.browser_download_interrupted
        }
        val saved = result == R.string.browser_download_saved
        val name = if (saved) destination?.displayName() ?: download.request.name else download.request.name
        main.post {
            jobs[download.id]?.takeIf { it.attempt === download }?.let { job ->
                settle(context, job, outcome, lastCopied, lastTotal)
            }
            download.finish(result, report = {
                val message = when (result) {
                    R.string.browser_download_http_error -> context.getString(result, (failure as? BrowserDownloadFailure)?.code ?: 0)
                    R.string.browser_download_saved -> context.getString(result, name)
                    else -> context.getString(result)
                }
                reportResult(context, download, result, message)
            }, advance = {
                running = null
                if (active === download) active = null
                startNext()
            })
        }
    }

    private fun progressNotification(download: Download, progress: BrowserDownloadNotificationProgress): Notification {
        val cancelled = download.cancellation.cancelled || download.cancellation.paused
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(if (cancelled) R.string.browser_download_cancelling else R.string.browser_download_in_progress))
            .setContentText(download.request.name)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setProgress(100, progress.percent, progress.indeterminate(cancelled))
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                }
                val row = snapshots.current(download.id.toString())
                if (!cancelled && row != null && ReverbDownloadAction.CANCEL in row.actions()) {
                    val cancel = PendingIntent.getService(this@BrowserDownloadService, download.id,
                        Intent(this@BrowserDownloadService, BrowserDownloadService::class.java).apply {
                            action = "$BROWSER_DOWNLOAD_CANCEL_ACTION:${download.id}:${row.revision}:${download.notificationNonce}"
                            putExtra(DOWNLOAD_ID, download.id)
                            putExtra(DOWNLOAD_REVISION, row.revision)
                        }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    addAction(Notification.Action.Builder(null, getString(R.string.browser_download_cancel), cancel).build())
                }
            }.build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        detachDownloads().forEach { (download, retainPartial) ->
            download.interruptForTimeout(retainPartial)?.let { result ->
                reportResult(applicationContext, download, result, getString(result))
            }
        }
    }

    override fun onDestroy() {
        if (running != null) detachDownloads().forEach { (download, retainPartial) -> download.detach(retainPartial) }
        super.onDestroy()
    }

    private fun detachDownloads(): List<Pair<Download, Boolean>> {
        val current = running
        val queued = waiting.toList()
        // Only the actual current worker has a durable admission to retain.
        // Queued jobs are separately settled with their existing receipts.
        val interrupted = listOfNotNull(current?.let { it to true }) + queued.map { it to false }
        if (active === current) active = null
        running = null
        waiting.clear()
        queued.forEach { download ->
            jobs[download.id]?.takeIf { it.attempt === download }?.let { job ->
                // This unstarted attempt never wrote a new destination.
                // Read cancellation before detach() below requests service
                // retirement, so only a prior user cancellation settles as
                // Cancelled. Existing partial ownership remains exact.
                settle(applicationContext, job, browserQueuedRetirementSettlement(
                    job.receipt, download.cancellation.cancelled))
            }
        }
        return interrupted
    }

    companion object {
        private const val CHANNEL = "browser_downloads"
        private const val PROGRESS_NOTIFICATION = 5827
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val DOWNLOAD_ID = "download_id"
        private const val DOWNLOAD_REVISION = "download_revision"
        private const val MAX_WAITING_DOWNLOADS = 16

        // These are accessed on the main thread. URL and cookie data never enter a work database or an Intent.
        private val main = Handler(Looper.getMainLooper())
        private val worker: ExecutorService = newIdleSerialWorker()
        private val waiting = ArrayDeque<Download>()
        private var active: Download? = null
        private var nextId = 100_000
        val hasDownloads get() = active != null || waiting.isNotEmpty()
        val snapshots by lazy { BrowserDownloadSnapshotStore.onMainThread() }
        private class Job(val id: Int, val name: String, var request: BrowserDownloadRequest?,
            var failure: BrowserDownloadFailureDelivery<*, *>?, val directory: Uri?,
            var receipt: BrowserPartialReceipt? = null, var attempt: Download? = null,
            var restartOnly: Boolean = false)
        private val jobs = linkedMapOf<Int, Job>()
        private val recovery = BrowserDownloadRecoveryGate()

        private fun engine() = BrowserDownloadTransfer(
            cleartextAllowed = NetworkSecurityPolicy.getInstance()::isCleartextTrafficPermitted,
            cookiesEnabled = { CookieManager.getInstance().acceptCookie() },
            cookieFor = { CookieManager.getInstance().getCookie(it) },
        )

        private fun status(context: Context, state: ReverbDownloadState): String = context.getString(when (state) {
            ReverbDownloadState.QUEUED -> R.string.browser_download_queued
            ReverbDownloadState.ACTIVE -> R.string.browser_download_in_progress
            ReverbDownloadState.WORKING -> R.string.browser_download_working
            ReverbDownloadState.PAUSED -> R.string.browser_download_paused
            ReverbDownloadState.INTERRUPTED -> R.string.browser_download_interrupted
            ReverbDownloadState.RESTART_REQUIRED -> R.string.browser_download_restart_required
            ReverbDownloadState.WAITING_LINK -> R.string.browser_download_waiting_link
            ReverbDownloadState.COMPLETE -> R.string.browser_download_complete
            ReverbDownloadState.CANCELLED -> R.string.browser_download_cancelled
            ReverbDownloadState.FAILED -> R.string.browser_download_io_error
            ReverbDownloadState.STORAGE_UNCERTAIN -> R.string.browser_download_cleanup_error
        })

        private fun progressText(context: Context, bytes: Long, total: Long?): String {
            val done = android.text.format.Formatter.formatShortFileSize(context, bytes)
            return if (total == null) done else context.getString(R.string.browser_download_bytes,
                done, android.text.format.Formatter.formatShortFileSize(context, total))
        }

        private fun change(context: Context, job: Job, state: ReverbDownloadState,
            bytes: Long = 0, total: Long? = null, pause: Boolean = false,
            resume: Boolean = false, open: Boolean = false): Boolean {
            val previous = snapshots.current(job.id.toString())
            val next = ReverbDownloadRow(job.id.toString(), (previous?.revision ?: -1) + 1,
                job.name, bytes, total, state, status(context, state), progressText(context, bytes, total),
                pauseEligible = pause, resumeEligible = resume, openEligible = open)
            return snapshots.update(next)
        }

        private fun progressRow(context: Context, job: Job, bytes: Long, size: Long) {
            val row = snapshots.current(job.id.toString()) ?: return
            if (row.state != ReverbDownloadState.ACTIVE) return
            val total = size.takeIf { it >= bytes && it >= 0 } ?: row.total
            if (total != null && total < bytes) return
            snapshots.update(row.copy(bytes = bytes, total = total, progressText = progressText(context, bytes, total)))
        }

        private fun settle(context: Context, job: Job, result: BrowserPartialResult,
            completedBytes: Long = 0, completedTotal: Long = -1) {
            job.attempt = null
            job.receipt = result.receipt
            // A previously invisible receipt can be retired only by another
            // confirmed absent observation. A reappearing row is review-only,
            // even if it currently matches the old pending name and owner.
            job.restartOnly = result.receipt != null && (job.restartOnly || result.absentOnly)
            val prior = snapshots.current(job.id.toString())
            val state = when (result.state) {
                BrowserPartialState.COMPLETE -> ReverbDownloadState.COMPLETE
                BrowserPartialState.CANCELLED -> ReverbDownloadState.CANCELLED
                BrowserPartialState.PAUSED -> ReverbDownloadState.PAUSED
                BrowserPartialState.INTERRUPTED, BrowserPartialState.BUSY -> ReverbDownloadState.INTERRUPTED
                BrowserPartialState.RESTART_REQUIRED, BrowserPartialState.RESTART_ONLY ->
                    if (job.request != null) ReverbDownloadState.RESTART_REQUIRED else ReverbDownloadState.WAITING_LINK
                BrowserPartialState.STORAGE_UNCERTAIN -> ReverbDownloadState.STORAGE_UNCERTAIN
            }
            val visibleState = if (job.directory != null && state in setOf(ReverbDownloadState.INTERRUPTED,
                    ReverbDownloadState.RESTART_REQUIRED)) ReverbDownloadState.FAILED else state
            if (visibleState in setOf(ReverbDownloadState.COMPLETE, ReverbDownloadState.CANCELLED,
                    ReverbDownloadState.STORAGE_UNCERTAIN, ReverbDownloadState.FAILED)) {
                job.request = null
                job.failure = null
            }
            val count = result.receipt?.committed ?: if (state == ReverbDownloadState.COMPLETE)
                maxOf(completedBytes, prior?.bytes ?: 0) else 0
            val total = result.receipt?.total ?: if (state == ReverbDownloadState.COMPLETE)
                completedTotal.takeIf { it >= count } ?: count else prior?.total
            change(context, job, visibleState, count, total,
                resume = result.receipt != null && job.request != null &&
                    state in setOf(ReverbDownloadState.PAUSED, ReverbDownloadState.INTERRUPTED),
                open = state == ReverbDownloadState.COMPLETE && job.directory == null)
        }

        private fun nextJobId(recovered: Boolean = false): Int? {
            val limit = if (recovered) MAX_DASHBOARD_JOBS
                else recovery.normalJobLimit(MAX_DASHBOARD_JOBS, BROWSER_PARTIAL_COUNT_LIMIT)
            if (jobs.size >= limit || nextId == Int.MAX_VALUE) return null
            return nextId++
        }

        // Initial enumeration and an explicit review of its own failure are
        // read-only. No polling, transfer, or auto-retry after an error.
        fun recover(context: Context) {
            val attempt = recovery.beginInitial() ?: return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                recovery.complete(attempt)
                return
            }
            scanRecovery(context, attempt)
        }

        private fun scanRecovery(context: Context, attempt: BrowserDownloadRecoveryGate.Attempt,
            retry: Job? = null, claim: ReverbDownloadRow? = null) {
            check(attempt.retryId == retry?.id && ((retry == null) == (claim == null)))
            val app = context.applicationContext
            worker.execute {
                val receipts = runCatching { BrowserPartialReceiptStore(app).all() }
                val verified = receipts.getOrNull()?.map { receipt ->
                    receipt to runCatching { BrowserMediaStorePartial.reopen(app, receipt).presence(receipt) }
                        .getOrDefault(BrowserPartialPresence.UNCERTAIN)
                }
                main.post {
                    if (!recovery.isCurrent(attempt)) return@post
                    // The retry is bound to the exact one-shot Working row
                    // and original recovery job, not a later same-ID display.
                    if (retry != null && (jobs[retry.id] !== retry ||
                            snapshots.current(retry.id.toString()) !== claim)) {
                        recovery.fail(attempt, retry.id)
                        return@post
                    }
                    if (verified == null) {
                        val failed = retry ?: nextJobId(recovered = true)?.let { id ->
                            Job(id, app.getString(R.string.browser_download_recovery_label), null, null, null)
                                .also { jobs[id] = it }
                        }
                        // Retain the recovery capacity reserve and reuse the
                        // same sentinel on failure. Only REVIEW can retry it.
                        recovery.fail(attempt, failed?.id)
                        if (failed != null) change(app, failed, ReverbDownloadState.STORAGE_UNCERTAIN)
                        return@post
                    }
                    if (retry != null && claim != null) {
                        // Exact current row was checked above on this thread;
                        // retire the sentinel before publishing real receipts.
                        jobs.remove(retry.id)
                        snapshots.finishRemoval(claim)
                    }
                    verified.forEach { (receipt, presence) ->
                        if (jobs.values.any { it.receipt?.job == receipt.job || it.attempt?.receipt?.job == receipt.job })
                            return@forEach
                        // An active new transfer has not yet returned its receipt;
                        // serialization means its completion callback precedes this one.
                        val id = nextJobId(recovered = true) ?: return@forEach
                        val job = Job(id, receipt.name, null, null, null, receipt,
                            restartOnly = presence == BrowserPartialPresence.NOT_VISIBLE)
                        jobs[id] = job
                        change(app, job, if (presence != BrowserPartialPresence.UNCERTAIN) ReverbDownloadState.WAITING_LINK
                            else ReverbDownloadState.STORAGE_UNCERTAIN, receipt.committed, receipt.total)
                    }
                    // Keep reserve through synchronous row publication and
                    // release it only after the verified receipts are present.
                    recovery.complete(attempt)
                }
            }
        }

        private const val MAX_DASHBOARD_JOBS = 64

        fun enqueue(
            context: Context,
            request: BrowserDownloadRequest,
            failure: BrowserDownloadFailureDelivery<*, *>,
            directory: Uri? = null,
            readmitOwner: BrowserDownloadReadmitOwner? = null,
        ) {
            recover(context)
            if (waiting.size >= MAX_WAITING_DOWNLOADS) {
                failure.report(context.getString(R.string.browser_download_start_error))
                return
            }
            var selected: Job? = null
            val readmit = snapshots.takeReadmit(readmitOwner) { row ->
                val job = row.id.toIntOrNull()?.let(jobs::get) ?: return@takeReadmit null
                val receipt = job.receipt ?: return@takeReadmit null
                if (job.attempt != null) return@takeReadmit null
                selected = job
                directory == null && receipt.admits(request)
            }
            when (readmit) {
                BrowserDownloadReadmit.Mismatch -> {
                    failure.report(context.getString(R.string.browser_download_link_mismatch))
                    return
                }
                is BrowserDownloadReadmit.Admitted -> {
                    // The main-thread, non-reentrant receipt predicate above
                    // captured this exact job; no unrelated link can consume it.
                    val job = checkNotNull(selected)
                    job.request = request
                    job.failure = failure
                    if (job.restartOnly)
                        change(context, job, ReverbDownloadState.RESTART_REQUIRED, readmit.row.bytes, readmit.row.total)
                    else queue(context, job)
                    return
                }
                BrowserDownloadReadmit.None -> Unit
            }
            val id = nextJobId() ?: run {
                failure.report(context.getString(R.string.browser_download_dashboard_full))
                return
            }
            val job = Job(id, request.name, request, failure, directory)
            jobs[id] = job
            queue(context, job)
        }

        private fun settleStartFailure(context: Context, download: Download) {
            val job = jobs[download.id]?.takeIf { it.attempt === download } ?: return
            download.failBeforeWorker({ settle(context, job, it) }) {
                context.getString(R.string.browser_download_start_error)
            }
        }

        private fun queue(context: Context, job: Job) {
            val request = job.request ?: return
            val failure = job.failure ?: return
            val alreadyStarted = hasDownloads
            val download = Download(job.id, request, failure, job.directory, job.receipt)
            job.attempt = download
            val receipt = job.receipt
            waiting.addLast(download)
            change(context, job, ReverbDownloadState.QUEUED, receipt?.committed ?: 0, receipt?.total)
            if (!alreadyStarted || job.directory != null) {
                try {
                    context.startForegroundService(Intent(context, BrowserDownloadService::class.java).apply {
                        val directory = job.directory
                        if (directory != null) {
                            clipData = ClipData.newRawUri("download destination", directory)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                        }
                    })
                } catch (_: Exception) {
                    waiting.remove(download)
                    settleStartFailure(context, download)
                }
            }
        }

        fun retireReadmit(owner: BrowserDownloadReadmitOwner) = snapshots.retireReadmitOwner(owner)

        fun dispatch(context: Context, key: String, revision: Long, action: ReverbDownloadAction,
            readmitOwner: BrowserDownloadReadmitOwner? = null, onStorageGuidance: () -> Unit = {}): Boolean {
            val job = key.toIntOrNull()?.let(jobs::get) ?: return false
            val old = snapshots.admitAction(key, revision, action) ?: return false
            fun claimAction(): ReverbDownloadRow? = snapshots.consumeAction(key, revision, action,
                status(context, ReverbDownloadState.WORKING))?.takeIf { jobs[job.id] === job }
            if (action == ReverbDownloadAction.OPEN) {
                // This opens the system Downloads collection, not an arbitrary URI.
                claimAction() ?: return false
                val opened = runCatching { context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
                change(context, job, ReverbDownloadState.COMPLETE, old.bytes, old.total, open = true)
                return opened
            }
            if (action == ReverbDownloadAction.REVIEW) {
                val claim = claimAction() ?: return false
                return recovery.review(job.id, retry = { scanRecovery(context, it, job, claim) }, guidance = {
                    val changed = change(context, job, ReverbDownloadState.STORAGE_UNCERTAIN, old.bytes, old.total)
                    val row = snapshots.current(key)
                    if (changed && jobs[job.id] === job && row != null && row.revision == claim.revision + 1 &&
                        row.state == ReverbDownloadState.STORAGE_UNCERTAIN) onStorageGuidance()
                    changed
                })
            }
            if (action == ReverbDownloadAction.READMIT_LINK) {
                if (readmitOwner == null || readmitOwner.retired || job.receipt == null || job.attempt != null) return false
                val claim = claimAction() ?: return false
                if (!change(context, job, ReverbDownloadState.WAITING_LINK, old.bytes, old.total)) return false
                val current = snapshots.current(key)?.takeIf {
                    it.revision == claim.revision + 1 && it.state == ReverbDownloadState.WAITING_LINK
                } ?: return false
                return jobs[job.id] === job && snapshots.armReadmit(readmitOwner, current)
            }
            if (action in setOf(ReverbDownloadAction.RESUME, ReverbDownloadAction.RETRY,
                    ReverbDownloadAction.RESTART) && (job.request == null || job.failure == null || waiting.size >= MAX_WAITING_DOWNLOADS))
                return false
            val claim = claimAction() ?: return false
            when (action) {
                ReverbDownloadAction.REMOVE -> {
                    if (job.receipt != null || job.attempt != null) {
                        change(context, job, ReverbDownloadState.STORAGE_UNCERTAIN, old.bytes, old.total)
                        return false
                    }
                    jobs.remove(job.id)
                    return snapshots.finishRemoval(claim)
                }
                ReverbDownloadAction.CANCEL, ReverbDownloadAction.PAUSE -> {
                    val attempt = job.attempt
                    if (attempt == null) {
                        change(context, job, ReverbDownloadState.STORAGE_UNCERTAIN, old.bytes, old.total)
                        return false
                    }
                    when (cancelQueuedBrowserAttempt(waiting, active, attempt)) {
                        BrowserQueuedCancel.REMOVED -> {
                            if (job.receipt != null) discard(context, job, restart = false)
                            else settle(context, job, BrowserPartialResult(BrowserPartialState.CANCELLED, null))
                        }
                        BrowserQueuedCancel.RETAINED_FOR_FOREGROUND -> Unit
                        BrowserQueuedCancel.NOT_QUEUED -> {
                            if (action == ReverbDownloadAction.PAUSE) attempt.cancellation.pause()
                            else attempt.cancellation.cancel()
                        }
                    }
                    // A publication already committing owns the eventual outcome.
                }
                ReverbDownloadAction.RESUME, ReverbDownloadAction.RETRY -> queue(context, job)
                ReverbDownloadAction.RESTART, ReverbDownloadAction.DISCARD -> {
                    if (job.receipt != null) discard(context, job, action == ReverbDownloadAction.RESTART)
                    else if (action == ReverbDownloadAction.RESTART) queue(context, job)
                    else settle(context, job, BrowserPartialResult(BrowserPartialState.CANCELLED, null))
                }
                else -> return false
            }
            return true
        }

        private fun discard(context: Context, job: Job, restart: Boolean) {
            val app = context.applicationContext
            val receipt = job.receipt ?: return
            job.attempt = null
            val epoch = snapshots.current(job.id.toString())?.revision ?: return
            val absentOnly = job.restartOnly
            worker.execute {
                val outcome = runCatching { engine().discardPartial(receipt,
                    BrowserMediaStorePartial.reopen(app, receipt), BrowserPartialReceiptStore(app), absentOnly) }
                    .getOrElse { BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, receipt) }
                main.post {
                    if (jobs[job.id] !== job || snapshots.current(job.id.toString())?.revision != epoch) return@post
                    val settlement = browserDiscardRestartSettlement(outcome, restart,
                        requestAvailable = job.request != null && job.failure != null,
                        queueHasCapacity = waiting.size < MAX_WAITING_DOWNLOADS)
                    if (settlement == null) {
                        job.receipt = null
                        job.restartOnly = false
                        queue(app, job)
                    } else settle(app, job, settlement)
                }
            }
        }

        private fun createDownloadChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(NotificationChannel(
                CHANNEL, context.getString(R.string.browser_download_channel), NotificationManager.IMPORTANCE_LOW,
            ))
        }

        private fun reportResult(context: Context, download: Download, result: Int, message: String) {
            if (browserDownloadResultNeedsPageFeedback(result)) download.failure.report(message)
            val saved = result == R.string.browser_download_saved
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(if (saved) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_warning)
                .setContentTitle(message)
                .setContentText(download.request.name.takeUnless { saved })
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
            if (saved && download.directory == null) {
                val openDownloads = PendingIntent.getActivity(context, 0, Intent(DownloadManager.ACTION_VIEW_DOWNLOADS),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                notification.setContentIntent(openDownloads)
            }
            context.getSystemService(NotificationManager::class.java)?.notify(download.id, notification.build())
        }

        fun cancelLatest(context: Context) {
            val attempt = waiting.lastOrNull { !it.cancellation.cancelled } ?: active ?: return
            val row = snapshots.current(attempt.id.toString()) ?: return
            dispatch(context, row.id, row.revision, ReverbDownloadAction.CANCEL)
        }

    }
}

internal enum class BrowserQueuedCancel { NOT_QUEUED, RETAINED_FOR_FOREGROUND, REMOVED }

/** A sole waiting attempt may own an already-admitted startForegroundService
 * delivery. Keep its cancelled identity until onStartCommand promotes it.
 * No stale queue action can use that cancelled attempt for transfer.
 */
internal fun cancelQueuedBrowserAttempt(
    waiting: ArrayDeque<BrowserDownloadService.Download>,
    active: BrowserDownloadService.Download?,
    attempt: BrowserDownloadService.Download,
): BrowserQueuedCancel {
    if (waiting.none { it === attempt }) return BrowserQueuedCancel.NOT_QUEUED
    attempt.cancellation.cancel()
    if (active == null && waiting.size == 1) return BrowserQueuedCancel.RETAINED_FOR_FOREGROUND
    check(waiting.remove(attempt))
    return BrowserQueuedCancel.REMOVED
}

internal fun cancelLatestBrowserDownload(
    waiting: ArrayDeque<BrowserDownloadService.Download>,
    active: BrowserDownloadService.Download?,
    reportRemoved: (BrowserDownloadService.Download) -> Unit,
) {
    val queued = waiting.lastOrNull { !it.cancellation.cancelled }
    if (queued != null && (active != null || waiting.size > 1)) {
        waiting.remove(queued)
        queued.cancellation.cancel()
        reportRemoved(queued)
    } else {
        (queued ?: active)?.cancellation?.cancel()
    }
}

private fun downloadErrorMessage(failure: Throwable): Int = when (failure) {
    is BrowserDownloadCancelled -> R.string.browser_download_cancelled
    is SocketTimeoutException -> R.string.browser_download_network_timeout
    is UnknownHostException -> R.string.browser_download_unreachable
    is SSLException -> R.string.browser_download_tls_error
    is BrowserDownloadFailure -> when (failure.reason) {
        BrowserDownloadFailure.Reason.CLEAR_TEXT -> R.string.browser_download_cleartext_error
        BrowserDownloadFailure.Reason.REDIRECT -> R.string.browser_download_redirect_error
        BrowserDownloadFailure.Reason.HTTP -> R.string.browser_download_http_error
        BrowserDownloadFailure.Reason.INCOMPLETE -> R.string.browser_download_incomplete
        BrowserDownloadFailure.Reason.CONTENT -> R.string.browser_download_unexpected_response
        BrowserDownloadFailure.Reason.STORAGE -> R.string.browser_download_storage_error
        BrowserDownloadFailure.Reason.CLEANUP -> R.string.browser_download_cleanup_error
    }
    else -> R.string.browser_download_io_error
}

internal fun browserDownloadResultNeedsPageFeedback(result: Int): Boolean =
    result != R.string.browser_download_saved && result != R.string.browser_download_cancelled &&
        result != R.string.browser_download_paused
