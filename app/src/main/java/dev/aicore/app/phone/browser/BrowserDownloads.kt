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
            // Choose a directory so only a document created by the download can be removed on failure.
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), DOWNLOAD_PICKER)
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
        if (request == null || disposed || activity.isFinishing || activity.isDestroyed) return true
        if (resultCode != Activity.RESULT_OK) {
            status(activity.getString(R.string.browser_download_cancelled))
            return true
        }
        val uri = selectedDirectory(activity, data)
        if (uri == null) {
            status(activity.getString(R.string.browser_download_storage_error))
        } else {
            BrowserDownloadService.enqueue(activity, request, uri)
        }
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
