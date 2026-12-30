package dev.aicore.app.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

internal object SharedFilesAccess {
    val legacyPermissions = listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    fun legacyAvailable() = Build.VERSION.SDK_INT < 29 ||
        (Build.VERSION.SDK_INT == 29 && Environment.isExternalStorageLegacy())

    fun missingLegacy(context: Context) = legacyPermissions.filter {
        context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }

    fun mountedPrimary(context: Context): File? = try {
        observeMountedPrimary(context)
    } catch (_: RuntimeException) { null }

    /** Route authority must distinguish failed platform observations from an absent volume. */
    fun observeMountedPrimary(context: Context): File? {
        val storage = checkNotNull(context.getSystemService(StorageManager::class.java)) { "Storage service unavailable" }
        val volume = storage.storageVolumes.firstOrNull { it.isPrimary }
        return when {
            volume == null -> null
            volume.state != Environment.MEDIA_MOUNTED && volume.state != Environment.MEDIA_MOUNTED_READ_ONLY -> null
            Build.VERSION.SDK_INT >= 30 -> checkNotNull(volume.directory) { "Mounted primary directory unavailable" }
            else -> Environment.getExternalStorageDirectory()
        }
    }

    fun cardState(context: Context) = cardState(context, mountedPrimary(context))

    fun cardState(context: Context, primary: File?): Boolean? {
        return try { observeCardState(context, primary) } catch (_: RuntimeException) { null }
    }

    fun observeCardState(context: Context, primary: File?): Boolean? {
        if (primary == null) return null
        // Keep actual permission denial distinct from an exception during the observation.
        return state(Build.VERSION.SDK_INT,
            manager = { Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager(primary) },
            legacy = ::legacyAvailable, storageGrants = { missingLegacy(context).isEmpty() })
    }

    fun state(sdk: Int, manager: () -> Boolean, legacy: () -> Boolean, storageGrants: () -> Boolean): Boolean? =
        when {
            sdk >= 30 -> manager()
            sdk == 29 && !legacy() -> null
            else -> storageGrants()
        }

    fun granted(context: Context): Boolean = cardState(context) == true
}
