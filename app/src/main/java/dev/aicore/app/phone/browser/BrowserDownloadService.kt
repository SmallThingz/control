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
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors
import javax.net.ssl.SSLException

internal class BrowserDownloadService : Service() {
    private class Download(val id: Int, val request: BrowserDownloadRequest, val document: Uri?) {
        val cancellation = BrowserDownloadCancellation()
    }

    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var running: Download? = null
    private var latestStartId = 0
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(NotificationChannel(
            CHANNEL, getString(R.string.browser_download_channel), NotificationManager.IMPORTANCE_LOW,
        ))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == CANCEL_DOWNLOAD) {
            running?.takeIf { it.id == intent.getIntExtra(DOWNLOAD_ID, -1) }?.let {
                if (cancel(this, it)) notifications.notify(PROGRESS_NOTIFICATION, progressNotification(it, 0, -1))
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
            // Every queued request started while the browser was visible. Release them if Android denies this service.
            val abandoned = listOf(next) + waiting.toList()
            waiting.clear()
            running = null
            active = null
            abandoned.forEach { it.document?.let { uri -> discardDocument(this, uri) } }
            report(this, R.string.browser_download_start_error)
            stopSelfResult(latestStartId)
            return
        }
        worker.execute { transfer(next) }
    }

    private fun transfer(download: Download) {
        val context = applicationContext
        val prepared = download.document?.let { BrowserAndroidDownloadDestination.document(context, it) }
        var destination = prepared
        var updatedAt = Long.MIN_VALUE
        val failure = runCatching {
            val transfer = BrowserDownloadTransfer(
                cleartextAllowed = NetworkSecurityPolicy.getInstance()::isCleartextTrafficPermitted,
                cookieFor = { CookieManager.getInstance().getCookie(it) },
            )
            transfer.copy(
                download.request, download.cancellation,
                { mime ->
                    prepared ?: BrowserAndroidDownloadDestination.downloads(context, download.request.name, mime)
                        .also { destination = it }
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
            prepared != null && !prepared.discard() -> R.string.browser_download_cleanup_error
            failure is BrowserDownloadFailure && failure.reason == BrowserDownloadFailure.Reason.CLEANUP ->
                R.string.browser_download_cleanup_error
            download.cancellation.cancelled -> R.string.browser_download_cancelled
            else -> downloadErrorMessage(failure)
        }
        val saved = result == R.string.browser_download_saved
        val name = if (saved) destination?.displayName() ?: download.request.name else download.request.name
        main.post {
            if (running !== download) return@post
            running = null
            if (active === download) active = null
            val message = report(context, result, name, (failure as? BrowserDownloadFailure)?.code ?: 0)
            notifyResult(download, message, saved)
            startNext()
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

    private fun notifyResult(download: Download, message: String, saved: Boolean) {
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (saved) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_warning)
            .setContentTitle(message)
            .setContentText(download.request.name.takeUnless { saved })
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
        if (saved && download.document == null) {
            val openDownloads = PendingIntent.getActivity(this, 0, Intent(DownloadManager.ACTION_VIEW_DOWNLOADS),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            notification.setContentIntent(openDownloads)
        }
        notifications.notify(download.id, notification.build())
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        interruptDownloads()
        foreground = false
        val message = report(this, R.string.browser_download_background_timeout)
        notifications.notify(RESULT_NOTIFICATION, Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(message)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build())
        stopSelf()
    }

    override fun onDestroy() {
        if (running != null) interruptDownloads()
        super.onDestroy()
    }

    private fun interruptDownloads() {
        val interrupted = running
        running = null
        interrupted?.cancellation?.cancel()
        if (active === interrupted) active = null
        waiting.forEach { it.document?.let { uri -> discardDocument(this, uri) } }
        waiting.clear()
    }

    companion object {
        private const val CHANNEL = "browser_downloads"
        private const val PROGRESS_NOTIFICATION = 5827
        private const val RESULT_NOTIFICATION = 5828
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val CANCEL_DOWNLOAD = "dev.aicore.app.phone.browser.CANCEL_DOWNLOAD"
        private const val DOWNLOAD_ID = "download_id"

        // These are accessed on the main thread. URL and cookie data never enter a work database or an Intent.
        private val main = Handler(Looper.getMainLooper())
        private val worker = Executors.newSingleThreadExecutor()
        private val waiting = ArrayDeque<Download>()
        private var active: Download? = null
        private val observers = mutableSetOf<(String) -> Unit>()
        private var nextId = 100_000
        val hasDownloads get() = active != null || waiting.isNotEmpty()

        fun observe(observer: (String) -> Unit) { observers.add(observer) }
        fun removeObserver(observer: (String) -> Unit) { observers.remove(observer) }

        fun enqueue(context: Context, request: BrowserDownloadRequest, document: Uri? = null) {
            val alreadyStarted = hasDownloads
            val download = Download(nextId++, request, document)
            waiting.addLast(download)
            if (!alreadyStarted || document != null) {
                try {
                    context.startForegroundService(Intent(context, BrowserDownloadService::class.java).apply {
                        // Keep the user's transient document grant available for the legacy save.
                        if (document != null) {
                            clipData = ClipData.newRawUri("download destination", document)
                            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        }
                    })
                } catch (_: Exception) {
                    waiting.remove(download)
                    document?.let { discardDocument(context, it) }
                    report(context, R.string.browser_download_start_error)
                    return
                }
            }
            report(context, if (alreadyStarted) R.string.browser_download_queued else R.string.browser_download_in_progress)
        }

        fun cancelLatest(context: Context) {
            val queued = waiting.lastOrNull { !it.cancellation.cancelled }
            if (queued != null && (active != null || waiting.size > 1)) {
                waiting.remove(queued)
                queued.document?.let { discardDocument(context, it) }
                report(context, R.string.browser_download_cancelled)
            } else {
                val download = queued ?: active ?: return
                cancel(context, download)
            }
        }

        fun discardDocument(context: Context, uri: Uri) {
            val app = context.applicationContext
            worker.execute {
                if (!BrowserAndroidDownloadDestination.document(app, uri).discard()) {
                    main.post { report(app, R.string.browser_download_cleanup_error) }
                }
            }
        }

        private fun cancel(context: Context, download: Download): Boolean {
            if (!download.cancellation.cancel()) return false
            report(context, R.string.browser_download_cancelling)
            return true
        }

        private fun report(context: Context, text: Int, name: String = "", code: Int = 0): String {
            val message = when (text) {
                R.string.browser_download_http_error -> context.getString(text, code)
                R.string.browser_download_saved -> context.getString(text, name)
                else -> context.getString(text)
            }
            observers.toList().forEach { it(message) }
            return message
        }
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
