package dev.aicore.app.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment

internal object SharedFilesAccess {
    val legacyPermissions = listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    fun legacyAvailable() = Build.VERSION.SDK_INT < 29 ||
        (Build.VERSION.SDK_INT == 29 && Environment.isExternalStorageLegacy())

    fun missingLegacy(context: Context) = legacyPermissions.filter {
        context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }

    fun cardState(context: Context): Boolean? = state(Build.VERSION.SDK_INT,
        manager = { Environment.isExternalStorageManager() }, legacy = ::legacyAvailable,
        storageGrants = { missingLegacy(context).isEmpty() })

    fun state(sdk: Int, manager: () -> Boolean, legacy: () -> Boolean, storageGrants: () -> Boolean): Boolean? =
        when {
            sdk >= 30 -> manager()
            sdk == 29 && !legacy() -> null
            else -> storageGrants()
        }

    fun granted(context: Context): Boolean = cardState(context) == true
}
