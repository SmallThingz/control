package dev.aicore.app.phone.browser

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import java.util.Locale

internal fun browserFilePickerIntent(params: WebChromeClient.FileChooserParams): Intent? {
    val multiple = when (params.mode) {
        WebChromeClient.FileChooserParams.MODE_OPEN -> false
        WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE -> true
        else -> return null
    }
    val types = browserUploadMimeTypes(params.acceptTypes.asList()) {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
    }
    val categories = types.map { it.substringBefore('/') }.distinct()
    return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        type = when {
            types.size == 1 -> types.single()
            categories.size == 1 -> "${categories.single()}/*"
            else -> "*/*"
        }
        if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }
}

internal fun browserUploadMimeTypes(accept: List<String>, mimeForExtension: (String) -> String?): List<String> {
    val types = accept.asSequence().flatMap { it.split(',').asSequence() }
        .map { it.trim().lowercase(Locale.ROOT) }
        .mapNotNull { if (it.startsWith('.')) mimeForExtension(it.drop(1)) else it }
        .filter { UPLOAD_MIME_TYPE.matches(it) }
        .distinct()
        .take(MAX_UPLOAD_MIME_TYPES)
        .toList()
    return if ("*/*" in types) listOf("*/*") else types
}

internal fun browserSelectedDocuments(context: Context, data: Intent?, multiple: Boolean): Array<Uri>? {
    if (data == null || data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
    val clip = data.clipData
    val uris = if (clip == null) {
        listOfNotNull(data.data)
    } else {
        if (clip.itemCount !in 1..MAX_UPLOAD_FILES || !multiple && clip.itemCount != 1) return null
        (0 until clip.itemCount).map { clip.getItemAt(it).uri ?: return null }
    }
    if (uris.isEmpty()) return null
    if (uris.any { uri -> !isBrowserUploadDocument(context, uri) }) return null
    return uris.distinct().toTypedArray()
}

private fun isBrowserUploadDocument(context: Context, uri: Uri): Boolean {
    val authority = uri.authority ?: return false
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
    return runCatching {
        val provider = context.packageManager.resolveContentProvider(authority, 0)
        provider?.applicationInfo?.uid != Process.myUid() &&
            DocumentsContract.isDocumentUri(context, uri) &&
            !DocumentsContract.isTreeUri(uri) &&
            context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
}

private const val MAX_UPLOAD_MIME_TYPES = 64
private const val MAX_UPLOAD_FILES = 100
private val UPLOAD_MIME_TYPE = Regex("(?:[a-z0-9][a-z0-9!#$&^_.+-]*/(?:[a-z0-9][a-z0-9!#$&^_.+-]*|\\*)|\\*/\\*)")

/** Owns the pending picker until a result or document change retires it. */
internal class PendingBrowserFilePicker<W : Any, R : Any>(
    private val ownerOf: (R) -> W,
    private val reportCancellation: (R) -> Unit,
) {
    var current: R? = null

    fun isCurrent(request: R): Boolean = current === request

    fun cancel() {
        val request = current ?: return
        current = null
        reportCancellation(request)
    }

    fun onNavigationStarted(web: W, sameDocument: Boolean) {
        val request = current ?: return
        if (!sameDocument && ownerOf(request) === web) cancel()
    }
}
