package dev.aicore.app.phone.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/** Separate provider identity; only browser-captures/ is exposed by its path metadata. */
class BrowserCaptureFileProvider : FileProvider()

/** A single caller-created output, never an arbitrary URI returned by a camera activity. */
internal class BrowserCaptureOutput private constructor(
    private val context: Context,
    private val file: File,
    val uri: Uri,
) {
    private var retired = false

    fun revokeCameraAccess(): Boolean = try {
        context.revokeUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        true
    } catch (_: SecurityException) {
        false
    }

    fun hasContent(): Boolean = !retired && runCatching { file.isFile && file.length() > 0L }.getOrDefault(false)

    fun close() {
        if (retired) return
        retired = true
        try {
            revokeCameraAccess()
        } finally {
            // Retire this exact private output even when a camera grant was already gone.
            runCatching { file.delete() }
        }
    }

    companion object {
        fun create(context: Context, mimeType: String): BrowserCaptureOutput {
            val suffix = when (mimeType) {
                "image/jpeg" -> ".jpg"
                "video/mp4" -> ".mp4"
                else -> throw IllegalArgumentException("Unsupported browser capture type")
            }
            val app = context.applicationContext
            val directory = File(app.cacheDir, "browser-captures")
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Capture cache unavailable")
            val file = File.createTempFile("capture-", suffix, directory)
            return try {
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.browser.capture", file)
                BrowserCaptureOutput(app, file, uri)
            } catch (error: RuntimeException) {
                file.delete()
                throw error
            }
        }
    }
}
