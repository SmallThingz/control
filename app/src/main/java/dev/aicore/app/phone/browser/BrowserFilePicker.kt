package dev.aicore.app.phone.browser

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient
import java.util.Locale

internal enum class BrowserFilePickerMode { OPEN, OPEN_MULTIPLE, SAVE, OPEN_FOLDER }

/** Retain this request, and any separately owned capture URI, until the callback retires. */
internal data class BrowserFilePickerRequest(
    val mode: BrowserFilePickerMode,
    val mimeTypes: List<String>,
    val permissionFlags: Int,
    val filenameHint: String?,
    val captureMimeType: String?,
) {
    val multiple get() = mode == BrowserFilePickerMode.OPEN_MULTIPLE
}

internal fun browserFilePickerRequest(
    params: WebChromeClient.FileChooserParams,
    sdkInt: Int = Build.VERSION.SDK_INT,
): BrowserFilePickerRequest? = browserFilePickerRequest(
    mode = params.mode,
    acceptTypes = params.acceptTypes.asList(),
    captureEnabled = params.isCaptureEnabled,
    filenameHint = params.filenameHint,
    permissionMode = if (sdkInt >= 37 && Build.VERSION.SDK_INT >= 37) params.permissionMode
        else WebChromeClient.FileChooserParams.PERMISSION_MODE_READ,
    sdkInt = sdkInt,
    mimeForExtension = { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) },
)

/** Pure request policy, shared by the Android adapter and focused host tests. */
internal fun browserFilePickerRequest(
    mode: Int,
    acceptTypes: List<String>,
    captureEnabled: Boolean,
    filenameHint: String?,
    permissionMode: Int,
    sdkInt: Int,
    mimeForExtension: (String) -> String?,
): BrowserFilePickerRequest? {
    val selectedMode = when (mode) {
        WebChromeClient.FileChooserParams.MODE_OPEN -> BrowserFilePickerMode.OPEN
        WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE -> BrowserFilePickerMode.OPEN_MULTIPLE
        WebChromeClient.FileChooserParams.MODE_SAVE -> BrowserFilePickerMode.SAVE
        WebChromeClient.FileChooserParams.MODE_OPEN_FOLDER ->
            BrowserFilePickerMode.OPEN_FOLDER.takeIf { sdkInt >= 37 } ?: return null
        else -> return null
    }
    val requestedWrite = sdkInt >= 37 && when (permissionMode) {
        WebChromeClient.FileChooserParams.PERMISSION_MODE_READ -> false
        WebChromeClient.FileChooserParams.PERMISSION_MODE_READ_WRITE -> true
        else -> return null
    }
    val write = selectedMode == BrowserFilePickerMode.SAVE || requestedWrite
    var types = browserUploadMimeTypes(acceptTypes, mimeForExtension)
    val hint = filenameHint?.takeIf { it.isNotBlank() }
    if (selectedMode == BrowserFilePickerMode.SAVE) {
        // CREATE_DOCUMENT requires a concrete MIME, not the upload wildcard filter.
        val hinted = hint?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }?.let(mimeForExtension)
            ?.takeIf { UPLOAD_MIME_TYPE.matches(it) && '*' !in it }
            ?.takeIf { type -> types.isEmpty() || types.any { acceptsMime(it, type) } }
        val concrete = hinted ?: types.firstOrNull { '*' !in it }
            ?: "application/octet-stream".takeIf { types.isEmpty() || "*/*" in types }
            ?: return null
        types = listOf(concrete)
    }
    val capture = if (captureEnabled && selectedMode == BrowserFilePickerMode.OPEN) {
        when {
            types.isNotEmpty() && types.all { it.startsWith("image/") } &&
                types.any { acceptsMime(it, "image/jpeg") } -> "image/jpeg"
            types.isNotEmpty() && types.all { it.startsWith("video/") } &&
                types.any { acceptsMime(it, "video/mp4") } -> "video/mp4"
            else -> null
        }
    } else null
    return BrowserFilePickerRequest(selectedMode, types,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0),
        hint, capture)
}

private fun acceptsMime(accepted: String, actual: String): Boolean =
    accepted == "*/*" || accepted == actual || accepted == "${actual.substringBefore('/')}/*"

internal fun browserFilePickerIntent(
    request: BrowserFilePickerRequest,
    ownedCaptureOutput: Uri? = null,
): Intent? {
    if (request.captureMimeType != null) {
        if (request.mode != BrowserFilePickerMode.OPEN || ownedCaptureOutput?.scheme != ContentResolver.SCHEME_CONTENT ||
            ownedCaptureOutput.authority.isNullOrBlank()) return null
        val action = when (request.captureMimeType) {
            "image/jpeg" -> MediaStore.ACTION_IMAGE_CAPTURE
            "video/mp4" -> MediaStore.ACTION_VIDEO_CAPTURE
            else -> return null
        }
        return Intent(action).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, ownedCaptureOutput)
            clipData = ClipData.newRawUri("capture", ownedCaptureOutput)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }
    if (ownedCaptureOutput != null) return null
    if (request.mode == BrowserFilePickerMode.OPEN_FOLDER) {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(request.permissionFlags)
    }
    val types = request.mimeTypes
    val categories = types.map { it.substringBefore('/') }.distinct()
    val save = request.mode == BrowserFilePickerMode.SAVE
    if (save && (types.size != 1 || '*' in types.single())) return null
    return Intent(if (save) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        addFlags(request.permissionFlags)
        type = when {
            types.size == 1 -> types.single()
            categories.size == 1 -> "${categories.single()}/*"
            else -> "*/*"
        }
        if (!save && types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        if (request.multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        if (save && request.filenameHint != null) putExtra(Intent.EXTRA_TITLE, request.filenameHint)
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

/** Caller invokes only for RESULT_OK, with the exact retained request/output. */
internal fun browserSelectedDocuments(
    context: Context,
    data: Intent?,
    request: BrowserFilePickerRequest,
    ownedCaptureOutput: Uri? = null,
): Array<Uri>? {
    val clip = data?.clipData
    if (clip != null && clip.itemCount !in 1..MAX_UPLOAD_FILES) return null
    val clips = clip?.let { (0 until it.itemCount).map { index -> it.getItemAt(index).uri } }
    return browserSelectedFilePickerUris(
        request, data?.data, clips, data?.flags ?: 0, ownedCaptureOutput,
        documentAllowed = { uri, flags, folder -> isBrowserPickerDocument(context, uri, flags, folder) },
        ownedCaptureAllowed = { uri ->
            uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank() && runCatching {
                context.packageManager.resolveContentProvider(requireNotNull(uri.authority), 0)
                    ?.applicationInfo?.uid == Process.myUid()
            }.getOrDefault(false)
        },
    )?.toTypedArray()
}

/** Same selection/identity policy for real Uri objects and non-Android unit fixtures. */
internal fun <U : Any> browserSelectedFilePickerUris(
    request: BrowserFilePickerRequest,
    dataUri: U?,
    clipUris: List<U?>?,
    grantedFlags: Int,
    ownedCaptureOutput: U?,
    documentAllowed: (U, Int, Boolean) -> Boolean,
    ownedCaptureAllowed: (U) -> Boolean,
): List<U>? {
    if (request.captureMimeType != null) {
        if (request.mode != BrowserFilePickerMode.OPEN ||
            request.captureMimeType !in setOf("image/jpeg", "video/mp4") ||
            ownedCaptureOutput == null || !ownedCaptureAllowed(ownedCaptureOutput)) return null
        if (dataUri != null && dataUri != ownedCaptureOutput) return null
        if (clipUris != null && (clipUris.size != 1 || clipUris.single() != ownedCaptureOutput)) return null
        // Camera activities commonly return no data URI when EXTRA_OUTPUT was supplied.
        return listOf(ownedCaptureOutput)
    }
    if (ownedCaptureOutput != null || grantedFlags and request.permissionFlags != request.permissionFlags) return null
    val uris = if (clipUris == null) listOfNotNull(dataUri) else {
        if (clipUris.size !in 1..MAX_UPLOAD_FILES || !request.multiple && clipUris.size != 1) return null
        clipUris.map { it ?: return null }
    }
    if (uris.isEmpty()) return null
    val folder = request.mode == BrowserFilePickerMode.OPEN_FOLDER
    if (uris.any { !documentAllowed(it, request.permissionFlags, folder) }) return null
    return uris.distinct()
}

private fun isBrowserPickerDocument(context: Context, uri: Uri, flags: Int, folder: Boolean): Boolean {
    val authority = uri.authority ?: return false
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
    return runCatching {
        val provider = context.packageManager.resolveContentProvider(authority, 0) ?: return false
        provider.applicationInfo.uid != Process.myUid() &&
            (if (folder) DocumentsContract.isTreeUri(uri) &&
                uri == DocumentsContract.buildTreeDocumentUri(authority, DocumentsContract.getTreeDocumentId(uri))
                else DocumentsContract.isDocumentUri(context, uri) && !DocumentsContract.isTreeUri(uri)) &&
            context.checkUriPermission(uri, Process.myPid(), Process.myUid(), flags) == PackageManager.PERMISSION_GRANTED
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
