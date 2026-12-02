package dev.aicore.app.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test

class PhoneFileRouteStateTest {
    @Test fun pollAndHelperUseCurrentPlatformState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val routes = PhoneFileRoutes.observe(context, setOf("android"), rootVerified = true)
        val granted = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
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
}
