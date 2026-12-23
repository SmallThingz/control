package dev.aicore.app.phone.browser

import android.webkit.PermissionRequest

internal object BrowserProtectedMedia {
    const val ALLOWED_ORIGINS = "protected_media_origins"

    fun allowedOrigin(
        visibleUrl: String?,
        requestedOrigin: String,
        resources: Array<String>,
        allowed: Set<String>,
    ): String? {
        if (resources.singleOrNull() != PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID) return null
        val visibleOrigin = visibleUrl?.let(BrowserAddress::httpsOrigin) ?: return null
        return visibleOrigin.takeIf { it in allowed && it == BrowserAddress.httpsOrigin(requestedOrigin) }
    }
}
