package dev.aicore.app.phone.browser

import android.webkit.PermissionRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserProtectedMediaTest {
    private val origin = "https://stream.example"
    private val protectedMedia = arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)

    @Test fun allowsOnlyAnExplicitHttpsGrantForTheVisibleOrigin() {
        assertEquals(origin, BrowserProtectedMedia.allowedOrigin("$origin/episode", "$origin:443/", protectedMedia, setOf(origin)))
        assertNull(BrowserProtectedMedia.allowedOrigin("$origin/episode", origin, protectedMedia, emptySet()))
        assertNull(BrowserProtectedMedia.allowedOrigin(null, origin, protectedMedia, setOf(origin)))
        assertNull(BrowserProtectedMedia.allowedOrigin("$origin/episode", "http://stream.example", protectedMedia, setOf(origin)))
        assertNull(BrowserProtectedMedia.allowedOrigin("$origin/episode", "$origin:8443", protectedMedia, setOf(origin)))
        assertNull(BrowserProtectedMedia.allowedOrigin("$origin/episode", "https://embed.stream.example", protectedMedia, setOf(origin)))
    }

    @Test fun deniesCaptureMixedAndUnknownResourceRequests() {
        for (resources in listOf(emptyArray(), arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE),
            arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE), protectedMedia + PermissionRequest.RESOURCE_VIDEO_CAPTURE,
            protectedMedia + "future.type")) {
            assertNull(BrowserProtectedMedia.allowedOrigin(origin, origin, resources, setOf(origin)))
        }
    }
}
