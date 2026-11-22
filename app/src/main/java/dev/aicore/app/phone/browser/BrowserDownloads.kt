package dev.aicore.app.phone.browser

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import dev.aicore.app.R
import java.io.OutputStream

internal class BrowserDownloads(
    private val activity: Activity,
    private val status: (String) -> Unit,
) {
    private var choosing: BrowserDownloadRequest? = null
    private var disposed = false
    val isActive get() = BrowserDownloadService.hasDownloads

    init {
        BrowserDownloadService.observe(status)
    }

    @Suppress("DEPRECATION")
    fun start(request: BrowserDownloadRequest) {
        if (disposed || activity.isFinishing || activity.isDestroyed) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            BrowserDownloadService.enqueue(activity, request)
            return
        }
        if (choosing != null) return
        choosing = request
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = request.mimeType
                putExtra(Intent.EXTRA_TITLE, request.name)
            }, DOWNLOAD_PICKER)
        } catch (_: Exception) {
            choosing = null
            status(activity.getString(R.string.browser_download_picker_unavailable))
        }
    }

    fun cancel() = BrowserDownloadService.cancelLatest(activity)

    fun dispose() {
        disposed = true
        choosing = null
        BrowserDownloadService.removeObserver(status)
    }

    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != DOWNLOAD_PICKER) return false
        val request = choosing
        choosing = null
        if (request == null || disposed || activity.isFinishing || activity.isDestroyed) {
            return discardPickerResult(activity, requestCode, resultCode, data)
        }
        if (resultCode != Activity.RESULT_OK) {
            status(activity.getString(R.string.browser_download_cancelled))
            return true
        }
        val uri = documentUri(activity, data)
        if (uri == null) {
            status(activity.getString(R.string.browser_download_storage_error))
        } else {
            BrowserDownloadService.enqueue(activity, request, uri)
        }
        return true
    }

    companion object {
        private const val DOWNLOAD_PICKER = 5826

        fun discardPickerResult(context: Context, requestCode: Int, resultCode: Int, data: Intent?): Boolean {
            if (requestCode != DOWNLOAD_PICKER) return false
            if (resultCode == Activity.RESULT_OK) {
                documentUri(context, data)?.let { BrowserDownloadService.discardDocument(context, it) }
            }
            return true
        }

        private fun documentUri(context: Context, data: Intent?): Uri? =
            data?.data?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT &&
                runCatching { DocumentsContract.isDocumentUri(context, it) }.getOrDefault(false) }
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
        fun document(context: Context, uri: Uri) =
            BrowserAndroidDownloadDestination(context.contentResolver, uri, mediaStore = false)

        fun downloads(context: Context, name: String, mime: String): BrowserAndroidDownloadDestination {
            check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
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
