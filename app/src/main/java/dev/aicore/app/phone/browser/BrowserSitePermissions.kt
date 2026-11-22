package dev.aicore.app.phone.browser

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.webkit.PermissionRequest
import androidx.annotation.StringRes
import dev.aicore.app.R

internal enum class BrowserPermissionChoice(@StringRes val label: Int) {
    ASK(R.string.browser_ask),
    ALLOW(R.string.browser_allow),
    BLOCK(R.string.browser_block),
}

internal enum class BrowserSitePermission(
    @StringRes val label: Int,
    val webResource: String? = null,
    val androidPermissions: List<String> = emptyList(),
) {
    CAMERA(R.string.browser_camera, PermissionRequest.RESOURCE_VIDEO_CAPTURE, listOf(Manifest.permission.CAMERA)),
    MICROPHONE(R.string.browser_microphone, PermissionRequest.RESOURCE_AUDIO_CAPTURE, listOf(Manifest.permission.RECORD_AUDIO)),
    LOCATION(R.string.browser_location, androidPermissions = listOf(
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
    )),
    PROTECTED_MEDIA(R.string.browser_protected_media, PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID),
    MIDI_SYSEX(R.string.browser_midi_sysex, PermissionRequest.RESOURCE_MIDI_SYSEX);

    fun androidAllows(context: Context): Boolean = androidPermissions.isEmpty() ||
        androidPermissions.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    companion object {
        fun fromWebResources(resources: Array<String>): Set<BrowserSitePermission>? {
            if (resources.isEmpty()) return null
            val permissions = resources.mapTo(linkedSetOf()) { resource ->
                entries.firstOrNull { it.webResource == resource } ?: return null
            }
            if (permissions.size != resources.size) return null
            return permissions.takeIf { it.size == 1 || it == setOf(CAMERA, MICROPHONE) }
        }
    }
}

internal const val browserSitePermissionPrefix = "site_permission."

internal fun browserSitePermissionKey(origin: String, permission: BrowserSitePermission) =
    "$browserSitePermissionPrefix${permission.name}.$origin"

internal class BrowserSitePermissionStore(private val preferences: SharedPreferences) {
    private val legacyProtectedMedia = preferences.getStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, emptySet())
        .orEmpty().toSet()

    fun choice(origin: String, permission: BrowserSitePermission): BrowserPermissionChoice {
        val saved = preferences.getString(browserSitePermissionKey(origin, permission), null)
        return BrowserPermissionChoice.entries.firstOrNull { it.name == saved }
            ?: defaultBrowserPermissionChoice(permission, origin in legacyProtectedMedia)
    }

    fun setChoice(origin: String, permission: BrowserSitePermission, choice: BrowserPermissionChoice) {
        preferences.edit().putString(browserSitePermissionKey(origin, permission), choice.name).apply()
    }
}

internal fun defaultBrowserPermissionChoice(
    permission: BrowserSitePermission,
    legacyProtectedMediaAllowed: Boolean,
): BrowserPermissionChoice = when (permission) {
    BrowserSitePermission.PROTECTED_MEDIA ->
        if (legacyProtectedMediaAllowed) BrowserPermissionChoice.ALLOW else BrowserPermissionChoice.BLOCK
    else -> BrowserPermissionChoice.ASK
}

internal fun browserPermissionOrigin(visibleUrl: String?, requestedOrigin: String): String? {
    val visibleOrigin = visibleUrl?.let(BrowserAddress::httpsOrigin) ?: return null
    return visibleOrigin.takeIf { it == BrowserAddress.httpsOrigin(requestedOrigin) }
}
