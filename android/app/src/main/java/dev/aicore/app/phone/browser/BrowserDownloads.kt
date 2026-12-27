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
import java.io.OutputStream
import smallthingz.ui.reverb.ReverbDownloadAction

/** Main-thread lease for the single legacy directory picker. Competing
 * requests are explicitly not sent, never queued or substituted for the
 * picker already shown. Retired owners cannot replay a late result. */
internal class BrowserLegacyDownloadPicker<T : Any> {
    private var pending: T? = null

    fun offer(request: T, onBusy: (T) -> Unit): Boolean {
        if (pending != null) {
            onBusy(request)
            return false
        }
        pending = request
        return true
    }

    fun take(): T? = pending.also { pending = null }

    fun complete(accepted: Boolean, ownerAdmits: Boolean,
        onCancelled: (T) -> Unit, onAccepted: (T) -> Unit) {
        val request = take() ?: return
        if (!ownerAdmits) return
        if (accepted) onAccepted(request) else onCancelled(request)
    }

    fun clear() { pending = null }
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

internal class BrowserDownloads(private val activity: Activity) {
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

    @Suppress("DEPRECATION")
    fun start(request: BrowserDownloadRequest, failure: BrowserDownloadFailureDelivery<*, *>) {
        if (disposed || activity.isFinishing || activity.isDestroyed) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            BrowserDownloadService.enqueue(activity, request, failure, readmitOwner = readmitOwner)
            return
        }
        if (!choosing.offer(PendingDownload(request, failure)) { rejected ->
                rejected.failure.report(activity.getString(R.string.browser_download_start_error))
            }) return
        try {
            // Choose a directory so only a document created by the download can be removed on failure.
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), DOWNLOAD_PICKER)
        } catch (_: Exception) {
            choosing.take()
            failure.report(activity.getString(R.string.browser_download_picker_unavailable))
        }
    }

    fun cancel() = BrowserDownloadService.cancelLatest(activity.applicationContext)

    fun dispatch(key: String, revision: Long, action: ReverbDownloadAction): Boolean {
        if (disposed || activity.isFinishing || activity.isDestroyed) return false
        return BrowserDownloadService.dispatch(activity, key, revision, action, readmitOwner)
    }

    fun dispose() {
        disposed = true
        BrowserDownloadService.retireReadmit(readmitOwner)
        choosing.clear()
        retirePickerFeedback()
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != DOWNLOAD_PICKER) return false
        choosing.complete(resultCode == Activity.RESULT_OK,
            !disposed && !activity.isFinishing && !activity.isDestroyed,
            onCancelled = { download ->
                deferPickerFeedback(download, activity.getString(R.string.browser_download_cancelled))
            },
            onAccepted = { download ->
                val uri = selectedDirectory(activity, data)
                if (uri == null) {
                    deferPickerFeedback(download, activity.getString(R.string.browser_download_storage_error))
                } else {
                    BrowserDownloadService.enqueue(activity, download.request, download.failure, uri, readmitOwner)
                }
            })
        return true
    }

    companion object {
        private const val DOWNLOAD_PICKER = 5826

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
