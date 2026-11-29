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
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal class BrowserDownloadService : Service() {
    internal class Download(
        val id: Int,
        val request: BrowserDownloadRequest,
        val failure: BrowserDownloadFailureDelivery<*, *>,
        val directory: Uri?,
    ) {
        val cancellation = BrowserDownloadCancellation()
        private var detached = false // Main thread, like the service queue.

        fun detach(): Boolean {
            detached = true
            return cancellation.cancel()
        }

        fun interruptForTimeout(): Int? = when {
            detach() -> R.string.browser_download_background_timeout
            cancellation.cancelled -> R.string.browser_download_cancelled
            else -> null // Publication owns the outcome.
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
        if (intent?.action == CANCEL_DOWNLOAD) {
            running?.takeIf { it.id == intent.getIntExtra(DOWNLOAD_ID, -1) }?.let {
                if (it.cancellation.cancel()) notifications.notify(PROGRESS_NOTIFICATION, progressNotification(it, 0, -1))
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
        try {
            val notification = progressNotification(next, 0, -1)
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
            val message = getString(R.string.browser_download_start_error)
            failed.forEach { it.failure.report(message) }
            stopSelfResult(latestStartId)
            return
        }
        worker.execute { transfer(next) }
    }

    private fun transfer(download: Download) {
        val context = applicationContext
        var destination: BrowserAndroidDownloadDestination? = null
        var updatedAt = Long.MIN_VALUE
        val failure = runCatching {
            val transfer = BrowserDownloadTransfer(
                cleartextAllowed = NetworkSecurityPolicy.getInstance()::isCleartextTrafficPermitted,
                cookiesEnabled = { CookieManager.getInstance().acceptCookie() },
                cookieFor = { CookieManager.getInstance().getCookie(it) },
            )
            transfer.copy(
                download.request, download.cancellation,
                { mime ->
                    val name = download.request.name
                    val directory = download.directory
                    val target = if (directory == null) {
                        BrowserAndroidDownloadDestination.downloads(context, name, mime)
                    } else {
                        BrowserAndroidDownloadDestination.inDirectory(context, directory, name, mime)
                    }
                    target.also { destination = it }
                },
            ) { copied, total ->
                val now = SystemClock.elapsedRealtime()
                if (updatedAt != Long.MIN_VALUE && now - updatedAt < PROGRESS_INTERVAL_MS) return@copy
                updatedAt = now
                main.post {
                    if (running === download && !download.cancellation.cancelled) {
                        notifications.notify(PROGRESS_NOTIFICATION, progressNotification(download, copied, total))
                    }
                }
            }
        }.exceptionOrNull()
        val result = when {
            failure == null -> R.string.browser_download_saved
            failure is BrowserDownloadFailure && failure.reason == BrowserDownloadFailure.Reason.CLEANUP ->
                R.string.browser_download_cleanup_error
            download.cancellation.cancelled -> R.string.browser_download_cancelled
            else -> downloadErrorMessage(failure)
        }
        val saved = result == R.string.browser_download_saved
        val name = if (saved) destination?.displayName() ?: download.request.name else download.request.name
        main.post {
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

    private fun progressNotification(download: Download, copied: Long, total: Long): Notification {
        val cancelled = download.cancellation.cancelled
        val percent = if (total > 0) (100 * copied.toDouble() / total).toInt().coerceIn(0, 100) else 0
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(if (cancelled) R.string.browser_download_cancelling else R.string.browser_download_in_progress))
            .setContentText(download.request.name)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setProgress(100, percent, total <= 0 || cancelled)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                }
                if (!cancelled) {
                    val cancel = PendingIntent.getService(this@BrowserDownloadService, download.id,
                        Intent(this@BrowserDownloadService, BrowserDownloadService::class.java).apply {
                            action = CANCEL_DOWNLOAD
                            putExtra(DOWNLOAD_ID, download.id)
                        }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    addAction(Notification.Action.Builder(null, getString(R.string.browser_download_cancel), cancel).build())
                }
            }.build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        detachDownloads().forEach { download ->
            download.interruptForTimeout()?.let { result ->
                reportResult(applicationContext, download, result, getString(result))
            }
        }
    }

    override fun onDestroy() {
        if (running != null) detachDownloads().forEach { it.detach() }
        super.onDestroy()
    }

    private fun detachDownloads(): List<Download> {
        val interrupted = listOfNotNull(running) + waiting
        if (active === running) active = null
        running = null
        waiting.clear()
        return interrupted
    }

    companion object {
        private const val CHANNEL = "browser_downloads"
        private const val PROGRESS_NOTIFICATION = 5827
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val CANCEL_DOWNLOAD = "dev.aicore.app.phone.browser.CANCEL_DOWNLOAD"
        private const val DOWNLOAD_ID = "download_id"

        // These are accessed on the main thread. URL and cookie data never enter a work database or an Intent.
        private val main = Handler(Looper.getMainLooper())
        private val worker: ExecutorService = newIdleSerialWorker()
        private val waiting = ArrayDeque<Download>()
        private var active: Download? = null
        private var nextId = 100_000
        val hasDownloads get() = active != null || waiting.isNotEmpty()

        fun enqueue(
            context: Context,
            request: BrowserDownloadRequest,
            failure: BrowserDownloadFailureDelivery<*, *>,
            directory: Uri? = null,
        ) {
            val alreadyStarted = hasDownloads
            val download = Download(nextId++, request, failure, directory)
            waiting.addLast(download)
            if (!alreadyStarted || directory != null) {
                try {
                    context.startForegroundService(Intent(context, BrowserDownloadService::class.java).apply {
                        // Pass the transient folder grant to the running service for this save.
                        if (directory != null) {
                            clipData = ClipData.newRawUri("download destination", directory)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                        }
                    })
                } catch (_: Exception) {
                    waiting.remove(download)
                    download.failure.report(context.getString(R.string.browser_download_start_error))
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
            cancelLatestBrowserDownload(waiting, active) { removed ->
                // Multiple downloads can be enqueued before the service's onCreate.
                createDownloadChannel(context)
                val result = R.string.browser_download_cancelled
                reportResult(context, removed, result, context.getString(result))
            }
        }
    }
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
    result != R.string.browser_download_saved && result != R.string.browser_download_cancelled
