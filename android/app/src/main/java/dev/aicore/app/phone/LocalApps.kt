package dev.aicore.app.phone

import android.content.Context
import android.content.Intent
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

internal object LocalApps {
    internal const val DISABLED_MARKER = ".local-apps-disabled"
    const val ACTION_CHANGED = "dev.aicore.app.phone.LOCAL_APPS_CHANGED"
    const val EXTRA_ENABLED = "enabled"
    private fun marker(context: Context) = context.filesDir.toPath().resolve(DISABLED_MARKER)

    fun isEnabled(context: Context): Boolean = try {
        Files.readAttributes(marker(context), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        false
    } catch (_: NoSuchFileException) {
        true
    } catch (_: IOException) {
        false
    }

    @Synchronized
    @Throws(IOException::class)
    fun setEnabled(context: Context, enabled: Boolean) {
        val path = marker(context)
        val changed = if (enabled) {
            Files.deleteIfExists(path)
        } else {
            try {
                Files.createFile(path)
                true
            } catch (_: FileAlreadyExistsException) {
                false
            }
        }
        try {
            // Also sync a retry after a previous directory sync failed.
            syncTransferDirectory(context.filesDir)
        } finally {
            // The change is already visible to running viewers even if the sync fails.
            if (changed) context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName)
                .putExtra(EXTRA_ENABLED, enabled))
        }
    }
}
