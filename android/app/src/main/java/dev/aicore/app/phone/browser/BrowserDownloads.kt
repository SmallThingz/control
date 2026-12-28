package dev.aicore.app.phone.browser

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import dev.aicore.app.R
import dev.aicore.app.phone.PhoneActivity
import java.io.OutputStream
import smallthingz.ui.reverb.ReverbDownloadAction

/** Main-thread lease for the single legacy directory picker. The Activity
 * owns the OS transport; every result also carries this exact local launch. */
internal class BrowserLegacyDownloadPicker<T : Any> {
    private class Lease<T : Any>(var request: T?) {
        var cancellation: AutoCloseable? = null
    }
    private var pending: Lease<T>? = null

    fun <R> launch(request: T, onBusy: (T) -> Unit, onUnavailable: (T) -> Unit,
        transport: ((R) -> Unit) -> AutoCloseable?, onResult: (T, R) -> Unit): Boolean {
        if (pending != null) {
            onBusy(request)
            return false
        }
        val lease = Lease(request)
        pending = lease
        val cancellation = try {
            transport { result ->
                // Activity retires its transport before callback. Retire our
                // exact lease before reentrant service/UI work as well.
                take(lease, cancelTransport = false)?.let { onResult(it, result) }
            }
        } catch (failure: Exception) {
            // A synchronous result that already retired the lease is not
            // a picker-launch failure; do not swallow that result's error.
            if (pending !== lease) throw failure
            null
        }
        if (cancellation == null) {
            val rejected = take(lease, cancelTransport = true)
            if (rejected != null) onUnavailable(rejected)
            return rejected == null
        }
        // A result or disposal during launch must not attach a late handle
        // to a replacement. The Activity cancellation owns only its launch.
        if (pending === lease) lease.cancellation = cancellation else cancellation.close()
        return true
    }

    private fun take(lease: Lease<T>, cancelTransport: Boolean): T? {
        if (pending !== lease) return null
        pending = null
        val request = lease.request
        lease.request = null
        val cancellation = lease.cancellation
        lease.cancellation = null
        if (cancelTransport) cancellation?.close()
        return request
    }

    fun clear() { pending?.let { take(it, cancelTransport = true) } }
}

/** One transient picker feedback receipt, not the download request.
 * Never wakes the UI; expiry is checked on the next real lifecycle event. */
internal class BrowserDeferredPickerFeedback<T : Any>(private val now: () -> Long) {
    private data class Receipt<T>(val owner: T, val message: String, val admittedAt: Long)
    private var pending: Receipt<T>? = null

    fun offer(owner: T, message: String, current: (T) -> Boolean) {
        if (!current(owner)) return
        pending = Receipt(owner, message, now())
    }

    fun drain(visible: Boolean, current: (T) -> Boolean, report: (T, String) -> Unit) {
        val receipt = pending ?: return
        if (now() - receipt.admittedAt !in 0L..5000L || !current(receipt.owner)) {
            pending = null
            return
        }
        if (!visible) return
        pending = null // one shot, including a synchronous callback/reentry
        report(receipt.owner, receipt.message)
    }

    fun clear() { pending = null }
}

internal class BrowserDownloads(private val activity: Activity, private val onPickerResult: () -> Unit) {
    private class PendingDownload(
        val request: BrowserDownloadRequest,
        val failure: BrowserDownloadFailureDelivery<*, *>,
    )

    // A value-less token, not an Activity reference. It never crosses an
    // Intent, persisted receipt, external download chooser, or another manager.
    private val readmitOwner = BrowserDownloadReadmitOwner()
    private val choosing = BrowserLegacyDownloadPicker<PendingDownload>()
    private val pickerFeedback = BrowserDeferredPickerFeedback<BrowserDownloadFailureDelivery<*, *>>(SystemClock::elapsedRealtime)

    private fun deferPickerFeedback(download: PendingDownload, message: String) =
        pickerFeedback.offer(download.failure, message) { it.currentPickerOwner() }

    fun drainPickerFeedback(visible: Boolean) =
        pickerFeedback.drain(visible && !disposed && !activity.isFinishing && !activity.isDestroyed,
            { it.currentPickerOwner() }) { owner, message -> owner.report(message) }

    fun retirePickerFeedback() = pickerFeedback.clear()
    var disposed = false
        private set
    val isActive get() = BrowserDownloadService.hasDownloads

    fun start(request: BrowserDownloadRequest, failure: BrowserDownloadFailureDelivery<*, *>) {
        if (disposed || activity.isFinishing || activity.isDestroyed) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            BrowserDownloadService.enqueue(activity, request, failure, readmitOwner = readmitOwner)
            return
        }
        choosing.launch<Pair<Int, Intent?>>(PendingDownload(request, failure),
            onBusy = { rejected ->
                rejected.failure.report(activity.getString(R.string.browser_download_start_error))
            },
            onUnavailable = { rejected ->
                rejected.failure.report(activity.getString(R.string.browser_download_picker_unavailable))
            },
            transport = { deliver ->
                // Share the Activity's exact owner transport with web file
                // uploads. A retired browser cannot receive a replacement's
                // request code, and an existing picker is never preempted.
                (activity as? PhoneActivity)?.launchBrowserFilePicker(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) { result, data ->
                    deliver(result to data)
                }
            },
            onResult = { download, (result, data) ->
                if (!disposed && !activity.isFinishing && !activity.isDestroyed) {
                    if (result != Activity.RESULT_OK) {
                        deferPickerFeedback(download, activity.getString(R.string.browser_download_cancelled))
                    } else {
                        val uri = selectedDirectory(activity, data)
                        if (uri == null) {
                            deferPickerFeedback(download, activity.getString(R.string.browser_download_storage_error))
                        } else {
                            BrowserDownloadService.enqueue(activity, download.request, download.failure, uri, readmitOwner)
                        }
                    }
                    onPickerResult()
                }
            })
    }

    fun cancel() = BrowserDownloadService.cancelLatest(activity.applicationContext)

    fun dispatch(key: String, revision: Long, action: ReverbDownloadAction,
        onStorageGuidance: () -> Unit = {}): Boolean {
        if (disposed || activity.isFinishing || activity.isDestroyed) return false
        return BrowserDownloadService.dispatch(activity, key, revision, action, readmitOwner, onStorageGuidance)
    }

    fun dispose() {
        disposed = true
        BrowserDownloadService.retireReadmit(readmitOwner)
        choosing.clear()
        retirePickerFeedback()
    }

    companion object {
        private fun selectedDirectory(context: Context, data: Intent?): Uri? {
            val uri = data?.data ?: return null
            val mode = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val required = mode or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            if (data.flags and required != required || uri.scheme != ContentResolver.SCHEME_CONTENT) return null
            val authority = uri.authority ?: return null
            val provider = context.packageManager.resolveContentProvider(authority, 0) ?: return null
            if (provider.applicationInfo.uid == Process.myUid()) return null
            return runCatching {
                if (!DocumentsContract.isTreeUri(uri)) return null
                val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
                uri.takeIf {
                    context.checkUriPermission(root, Process.myPid(), Process.myUid(), mode) == PackageManager.PERMISSION_GRANTED
                }
            }.getOrNull()
        }
    }
}

internal class BrowserAndroidDownloadDestination private constructor(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val mediaStore: Boolean,
) : BrowserDownloadDestination {
    private var removed = false

    override fun open(): OutputStream = try {
        resolver.openOutputStream(uri, "wt") ?: throw storageDownloadFailure()
    } catch (_: Exception) {
        throw storageDownloadFailure()
    }

    override fun publish() {
        if (!mediaStore) return
        val published = runCatching {
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        }.getOrDefault(0)
        if (published != 1) throw storageDownloadFailure()
    }

    fun displayName(): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.let { name -> browserDownloadName(null, name) } else null
        }
    }.getOrNull()

    override fun discard(): Boolean {
        if (!removed) {
            removed = runCatching {
                if (mediaStore) resolver.delete(uri, null, null) != 0
                else DocumentsContract.deleteDocument(resolver, uri)
            }.getOrDefault(false)
        }
        return removed
    }

    companion object {
        fun inDirectory(context: Context, tree: Uri, name: String, mime: String): BrowserAndroidDownloadDestination {
            val resolver = context.contentResolver
            val uri = runCatching {
                val directory = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                DocumentsContract.createDocument(resolver, directory, mime, name)
            }.getOrNull() ?: throw storageDownloadFailure()
            return BrowserAndroidDownloadDestination(resolver, uri, mediaStore = false)
        }

        fun downloads(context: Context, name: String, mime: String): BrowserAndroidDownloadDestination {
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                throw storageDownloadFailure()
            }
            val resolver = context.contentResolver
            val uri = runCatching {
                resolver.insert(collection, ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                })
            }.getOrNull() ?: throw storageDownloadFailure()
            return BrowserAndroidDownloadDestination(resolver, uri, mediaStore = true)
        }
    }
}

private fun storageDownloadFailure() = BrowserDownloadFailure(BrowserDownloadFailure.Reason.STORAGE)
