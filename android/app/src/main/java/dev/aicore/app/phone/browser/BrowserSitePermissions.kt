package dev.aicore.app.phone.browser

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.LocationManager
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

    fun androidRecovery(context: Context): BrowserPermissionRecovery? =
        browserPermissionRecovery(
            appAllowed = androidAllows(context),
            deviceLocationEnabled = if (this == LOCATION)
                context.getSystemService(LocationManager::class.java)?.isLocationEnabled else null,
        )

    fun acceptsAndroidResult(requested: Array<String>, granted: Set<String>): Boolean =
        androidPermissions.none { it in requested } || androidPermissions.any { it in requested && it in granted }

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

internal enum class BrowserPermissionRecovery(@StringRes val reason: Int, @StringRes val action: Int) {
    APP_PERMISSION(R.string.browser_android_permission_required, R.string.browser_open_app_permissions),
    DEVICE_LOCATION(R.string.browser_device_location_off, R.string.browser_open_location_settings),
}

internal fun browserPermissionRecovery(appAllowed: Boolean, deviceLocationEnabled: Boolean?) = when {
    deviceLocationEnabled == false -> BrowserPermissionRecovery.DEVICE_LOCATION
    !appAllowed -> BrowserPermissionRecovery.APP_PERMISSION
    else -> null
}

internal class BrowserDocumentPermissionDenials {
    private val permissions = mutableSetOf<BrowserSitePermission>()

    fun block(requested: Set<BrowserSitePermission>) { permissions.addAll(requested) }
    fun applySiteChoice(requested: Set<BrowserSitePermission>, choice: BrowserPermissionChoice) {
        if (choice != BrowserPermissionChoice.BLOCK) permissions.removeAll(requested)
    }
    fun clear() { permissions.clear() }

    fun blocks(requested: Set<BrowserSitePermission>) = requested.any { it in permissions }
}

internal const val browserSitePermissionPrefix = "site_permission."
internal const val maxBrowserSitePermissions = 1024

internal fun validBrowserPermissionOrigin(origin: String) =
    origin.length <= 512 && BrowserAddress.httpsOrigin(origin) == origin

internal fun browserSitePermissionKey(origin: String, permission: BrowserSitePermission) =
    "$browserSitePermissionPrefix${permission.name}.$origin"

internal class BrowserSitePermissionStore(private val preferences: SharedPreferences) {
    private var legacyProtectedMedia = preferences.getStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, emptySet())
        .orEmpty().toSet()

    fun choice(origin: String, permission: BrowserSitePermission): BrowserPermissionChoice {
        val saved = preferences.getString(browserSitePermissionKey(origin, permission), null)
        return BrowserPermissionChoice.entries.firstOrNull { it.name == saved }
            ?: defaultBrowserPermissionChoice(permission, origin in legacyProtectedMedia)
    }

    fun setChoices(
        origin: String, permissions: Set<BrowserSitePermission>, choice: BrowserPermissionChoice,
    ): BrowserPermissionChoice? {
        val change = planBrowserSitePermissionChange(preferences.all.keys, origin, permissions, choice,
            origin in legacyProtectedMedia) ?: return null
        val edit = preferences.edit()
        for ((key, value) in change.overrides) {
            if (value == null) edit.remove(key) else edit.putString(key, value)
        }
        if (change.revokeLegacyProtectedMedia) {
            legacyProtectedMedia = legacyProtectedMedia - origin
            edit.putStringSet(BrowserProtectedMedia.ALLOWED_ORIGINS, legacyProtectedMedia)
        }
        edit.apply()
        return change.appliedChoice
    }
}

internal data class BrowserSitePermissionChange(
    val overrides: Map<String, String?>,
    val revokeLegacyProtectedMedia: Boolean,
    val appliedChoice: BrowserPermissionChoice,
)

internal fun planBrowserSitePermissionChange(
    existingKeys: Set<String>,
    origin: String,
    permissions: Set<BrowserSitePermission>,
    choice: BrowserPermissionChoice,
    legacyProtectedMediaAllowed: Boolean,
): BrowserSitePermissionChange? {
    if (!validBrowserPermissionOrigin(origin)) return null
    val revokeLegacy = legacyProtectedMediaAllowed && BrowserSitePermission.PROTECTED_MEDIA in permissions &&
        choice != BrowserPermissionChoice.ALLOW
    val existingCount = existingKeys.count { it.startsWith(browserSitePermissionPrefix) }
    val limit = maxOf(existingCount, maxBrowserSitePermissions)
    fun plan(applied: BrowserPermissionChoice): BrowserSitePermissionChange? {
        val changes = permissions.associate { permission ->
            val default = defaultBrowserPermissionChoice(permission, legacyProtectedMediaAllowed && !revokeLegacy)
            browserSitePermissionKey(origin, permission) to applied.name.takeIf { applied != default }
        }
        val retainedCount = existingKeys.count { it.startsWith(browserSitePermissionPrefix) && it !in changes }
        return BrowserSitePermissionChange(changes, revokeLegacy, applied)
            .takeIf { retainedCount + changes.values.count { it != null } <= limit }
    }
    return plan(choice) ?: if (revokeLegacy && choice == BrowserPermissionChoice.BLOCK) {
        // At capacity still revoke the inherited grant. Ask needs no extra saved entry;
        // the caller reports the fallback instead of claiming Block was persisted.
        plan(BrowserPermissionChoice.ASK)
    } else {
        null
    }
}

internal fun defaultBrowserPermissionChoice(
    permission: BrowserSitePermission,
    legacyProtectedMediaAllowed: Boolean,
): BrowserPermissionChoice = when (permission) {
    BrowserSitePermission.PROTECTED_MEDIA ->
        if (legacyProtectedMediaAllowed) BrowserPermissionChoice.ALLOW else BrowserPermissionChoice.ASK
    else -> BrowserPermissionChoice.ASK
}

internal fun browserPermissionOrigin(visibleUrl: String?, requestedOrigin: String): String? {
    val visibleOrigin = visibleUrl?.let(BrowserAddress::httpsOrigin) ?: return null
    return visibleOrigin.takeIf { it == BrowserAddress.httpsOrigin(requestedOrigin) }
}
