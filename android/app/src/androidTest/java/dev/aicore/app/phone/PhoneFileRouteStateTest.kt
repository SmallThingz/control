package dev.aicore.app.phone

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test

class PhoneFileRouteStateTest {
    @Test fun pollAndHelperUseCurrentPlatformState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val routes = PhoneFileRoutes.observe(context, setOf("android"), rootVerified = true)
        val volume = context.getSystemService(StorageManager::class.java)?.storageVolumes?.firstOrNull { it.isPrimary }
        val mounted = volume?.state in listOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)
        val granted = if (!mounted) false
        else if (Build.VERSION.SDK_INT >= 30) volume?.directory?.let(Environment::isExternalStorageManager) == true
        else (Build.VERSION.SDK_INT < 29 || Environment.isExternalStorageLegacy()) &&
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE).all {
                context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
            }
        assertEquals(granted, routes.json().getBoolean("all_files"))
        assertFalse(routes.verifiedRoot)
        assertNull(routes.termuxUid)
        val route = PhoneFileRoute("control", context.filesDir.absolutePath)
        assertTrue(routes.permits(route, route.root + "/sample", true, "android", Os.getuid()))
        val frame = route.helperJson()
        assertEquals(Os.getgid(), frame.getInt("owner_gid"))
        assertEquals(Os.getuid(), frame.getInt("owner_uid"))
    }

    @Test fun missingStorageServiceIsUnavailableButScopedControlRoutesRemainIndependent() {
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.STORAGE_SERVICE) null else super.getSystemService(name)
        }
        assertNull(SharedFilesAccess.cardState(context))
        try {
            PhoneFileRoutes.observe(context, setOf("android"), rootVerified = false)
            fail("Missing storage service must not publish definite full route facts")
        } catch (_: IllegalStateException) { }
        val routes = PhoneFileRoutes.observeForScope(context, setOf("android"), rootVerified = false, scope = "control")
        assertNull(routes.mountedPrimary)
        assertFalse(routes.allFiles)
        val route = PhoneFileRoute("control", context.filesDir.absolutePath)
        assertTrue(routes.permits(route, route.root + "/sample", true, "android", Os.getuid()))
    }
}
